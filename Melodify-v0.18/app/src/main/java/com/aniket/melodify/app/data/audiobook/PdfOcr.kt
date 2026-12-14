package com.aniket.melodify.app.data.audiobook

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Request

internal class PdfOcr(private val context: Context) {
    private val root = File(context.noBackupFilesDir, "audiobooks/ocr")
    private val folder = File(root, "tessdata")
    private val installLock = Mutex()

    suspend fun install(language: String) = installLock.withLock {
        val pack = pack(language)
        if (model(pack).isFile) return@withLock
        folder.mkdirs()
        val temp = File.createTempFile("ocr-", ".part", folder)
        try {
            val url = "https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/4.1.0/${pack.code}.traineddata"
            bookLookupHttp.newCall(Request.Builder().url(url).build()).awaitBookResponse().use { response ->
                if (!response.isSuccessful) throw BookException("The scan pack couldn’t download. Try again online.")
                val source = (response.body ?: throw BookException("The scan pack was empty.")).byteStream()
                val digest = MessageDigest.getInstance("SHA-256")
                temp.outputStream().use { sink ->
                    var total = 0
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = source.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > 8 * 1024 * 1024) throw BookException("The scan pack is too large.")
                        digest.update(buffer, 0, count)
                        sink.write(buffer, 0, count)
                    }
                }
                val hash = digest.digest().joinToString("") { "%02x".format(it) }
                if (hash != pack.sha || !temp.renameTo(model(pack))) {
                    throw BookException("The scan pack couldn’t be verified or saved. Try again.")
                }
            }
        } finally {
            temp.delete()
        }
    }

    fun isInstalled(language: String): Boolean = model(pack(language)).isFile

    suspend fun remove(language: String) = installLock.withLock {
        val existing = model(pack(language))
        if (existing.isFile && !existing.delete()) throw BookException("The scan pack couldn’t be removed.")
    }

    fun recognize(uri: Uri, index: Int, language: String): String =
        recognizePage(uri, index, language, includeRegions = false).first

    fun regions(uri: Uri, index: Int, language: String, paragraphs: List<String>): List<List<ReadRect>> {
        if (paragraphs.isEmpty()) return emptyList()
        return try {
            val (recognized, groups) = recognizePage(uri, index, language, includeRegions = true)
            if (BookText.paragraphs(recognized) != paragraphs) emptyList()
            else verifiedParagraphRegions(paragraphs, groups)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: java.io.IOException) {
            emptyList()
        } catch (_: RuntimeException) {
            emptyList()
        }
    }

    private fun recognizePage(
        uri: Uri, index: Int, language: String, includeRegions: Boolean,
    ): Pair<String, List<Pair<String, List<ReadRect>>>> {
        val pack = pack(language)
        if (!model(pack).isFile) throw BookException("This page needs scanning. Edit book details and select Set up PDF scanning for its original language.")
        val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
            ?: throw BookException("Melodify can’t access this PDF. Choose Find PDF again.")
        // PdfRenderer takes ownership on success only.
        val renderer = try { PdfRenderer(descriptor) } catch (error: Exception) {
            descriptor.close()
            throw error
        }
        renderer.use {
            it.openPage(index).use { page ->
                val scale = minOf(4f, 2200f / maxOf(page.width, page.height))
                val bitmap = Bitmap.createBitmap(
                    (page.width * scale).toInt().coerceAtLeast(1),
                    (page.height * scale).toInt().coerceAtLeast(1),
                    Bitmap.Config.ARGB_8888,
                )
                try {
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    val tess = TessBaseAPI()
                    try {
                        if (!tess.init(root.path, pack.code)) throw BookException("The scan pack couldn’t open.")
                        tess.setImage(bitmap)
                        val text = tess.getUTF8Text().orEmpty().trim()
                        if (tess.meanConfidence() < 40 || !BookText.isReadable(text)) {
                            throw BookException("Page ${index + 1} is blank or couldn’t be read clearly. Try another page.")
                        }
                        return text to if (includeRegions) regionsFor(tess, bitmap.width, bitmap.height) else emptyList()
                    } finally {
                        tess.recycle()
                    }
                } catch (_: LinkageError) {
                    throw BookException("On-device scanning is unavailable on this device.")
                } finally {
                    bitmap.recycle()
                }
            }
        }
    }

    private fun regionsFor(tess: TessBaseAPI, width: Int, height: Int): List<Pair<String, List<ReadRect>>> {
        val iterator = tess.resultIterator ?: return emptyList()
        val line = TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE
        val paragraph = TessBaseAPI.PageIteratorLevel.RIL_PARA
        val result = mutableListOf<Pair<String, List<ReadRect>>>()
        val text = StringBuilder()
        val rects = mutableListOf<ReadRect>()
        fun finish() {
            if (text.isNotBlank()) result += text.toString() to rects.toList()
            text.clear()
            rects.clear()
        }
        try {
            iterator.begin()
            var count = 0
            do {
                if (++count > 1500) return emptyList()
                val lineText = iterator.getUTF8Text(line).orEmpty().trim()
                if (lineText.isEmpty()) continue
                if (iterator.isAtBeginningOf(paragraph)) finish()
                if (iterator.confidence(line) < 65f) return emptyList()
                val box = iterator.getBoundingRect(line) ?: return emptyList()
                val rect = ReadRect(box.left.toFloat() / width, box.top.toFloat() / height,
                    box.right.toFloat() / width, box.bottom.toFloat() / height)
                if (!rect.isUsable()) return emptyList()
                rects += rect.clipped()
                text.append(lineText).append(' ')
            } while (iterator.next(line))
            finish()
        } finally {
            iterator.delete()
        }
        return result
    }

    private data class Pack(val code: String, val sha: String)
    private fun model(pack: Pack) = File(folder, "${pack.code}.traineddata")
    private fun pack(language: String) = when (Locale.forLanguageTag(language).language) {
        "en" -> Pack("eng", "7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2")
        "hi" -> Pack("hin", "4c73ffc59d497c186b19d1e90f5d721d678ea6b2e277b719bee4e2af12271825")
        "bn" -> Pack("ben", "31163084c279aaebd376216f0c3d5c17ad4b5fee8db49dae79c20000b5de5964")
        else -> throw BookException("On-device scanning supports English, Hindi, and Bengali. Select the PDF’s original language.")
    }
}
