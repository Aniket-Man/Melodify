package com.aniket.melodify.app.data.audiobook

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible

internal data class PdfCopyProgress(val bytes: Long, val total: Long?)
internal data class PdfInput(val uri: Uri, val name: String?, val fingerprint: String? = null)

internal class PdfImport(context: Context) {
    private val resolver = context.contentResolver
    private val documents = File(context.noBackupFilesDir, "audiobooks/documents")
    private val pending = File(documents, "pending")

    suspend fun open(uri: Uri, progress: (PdfCopyProgress) -> Unit): PdfInput {
        if (uri.scheme != "content") throw BookException("Choose a PDF with the system file picker.")
        try {
            val metadata = runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                    if (!it.moveToFirst()) null else it.getString(0) to it.getLong(1).takeIf { size -> size > 0 }
                }
            }.getOrNull()
            val seekable = try {
                resolver.openFileDescriptor(uri, "r")?.use {
                    Os.lseek(it.fileDescriptor, 0, OsConstants.SEEK_CUR)
                    true
                } == true
            } catch (_: android.system.ErrnoException) {
                false
            } catch (_: FileNotFoundException) {
                false
            }
            if (seekable) {
                try {
                    resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    return PdfInput(uri, metadata?.first)
                } catch (_: SecurityException) {
                    // The provider can still allow a one-time stream even when it cannot store a grant.
                }
            }
            pending.mkdirs()
            val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(2)
            pending.listFiles().orEmpty().filter { it.isFile && it.lastModified() < cutoff }.forEach(File::delete)
            val source = resolver.openInputStream(uri) ?: throw BookException("The file provider couldn’t open the PDF. Choose it again.")
            var partial: File? = null
            try {
                source.use { input ->
                    val file = File.createTempFile("import-", ".part", pending).also { partial = it }
                    val fingerprint = file.outputStream().use { output ->
                        copyPdf(input, output, metadata?.second, { pending.usableSpace }, progress)
                    }
                    currentCoroutineContext().ensureActive()
                    val ready = File(pending, file.nameWithoutExtension + ".pdf")
                    if (!file.renameTo(ready)) throw BookException("The private PDF copy couldn’t be saved.")
                    return PdfInput(Uri.fromFile(ready), metadata?.first ?: "Imported PDF", fingerprint)
                }
            } finally { partial?.delete() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: BookException) {
            throw failure
        } catch (_: SecurityException) {
            throw BookException("The file provider denied access. Choose the PDF again.")
        } catch (_: IOException) {
            if (pending.isDirectory && pending.usableSpace < PDF_COPY_RESERVE) {
                throw BookException("Free up device storage before copying the PDF.")
            }
            throw BookException("The file provider couldn’t finish reading the PDF. Check that the file is available and try again.")
        }
    }

    fun pendingFile(uri: Uri): File? = owned(uri, pending)
    fun retainedFile(uri: Uri): File? = owned(uri, documents)

    fun promote(file: File): File {
        val retained = File(documents, file.name)
        if (!file.renameTo(retained)) throw BookException("The private PDF copy couldn’t be kept.")
        return retained
    }

    private fun owned(uri: Uri, directory: File): File? {
        if (uri.scheme != "file") return null
        val path = uri.path ?: return null
        val file = File(path).canonicalFile
        return file.takeIf { it.parentFile == directory.canonicalFile && it.name.startsWith("import-") && it.extension == "pdf" }
    }
}

private const val PDF_COPY_RESERVE = 80L * 1024 * 1024

internal suspend fun copyPdf(
    input: InputStream, output: OutputStream, expected: Long?,
    freeBytes: () -> Long, progress: (PdfCopyProgress) -> Unit,
): String {
    if (freeBytes() - PDF_COPY_RESERVE < (expected ?: 1L)) throw BookException("Free up device storage before copying the PDF.")
    val buffer = ByteArray(64 * 1024)
    val digest = MessageDigest.getInstance("SHA-256")
    var total = 0L
    var notified = 0L
    progress(PdfCopyProgress(0L, expected))
    while (true) {
        currentCoroutineContext().ensureActive()
        val read = runInterruptible { input.read(buffer) }
        if (read < 0) break
        if (freeBytes() - PDF_COPY_RESERVE < read) throw BookException("The PDF copy stopped because storage ran low.")
        output.write(buffer, 0, read)
        digest.update(buffer, 0, read)
        total += read
        if (total - notified >= 512 * 1024) {
            notified = total
            progress(PdfCopyProgress(total, expected))
        }
    }
    if (total == 0L || expected != null && total < expected) throw BookException("The provider returned an incomplete PDF. Finish downloading it and try again.")
    progress(PdfCopyProgress(total, expected))
    return digest.digest().joinToString("") { "%02x".format(it) }
}
