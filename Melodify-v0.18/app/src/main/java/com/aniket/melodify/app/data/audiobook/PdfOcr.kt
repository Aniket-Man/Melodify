package com.aniket.melodify.app.data.audiobook

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File
import java.security.MessageDigest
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
        if (isInstalled(language)) return@withLock
        folder.mkdirs()
        if (folder.usableSpace < pack.bytes + 80L * 1024 * 1024) {
            throw BookException("Free up device storage before downloading this scan pack.")
        }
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
                        if (total > pack.bytes) throw BookException("The scan pack has an unexpected size.")
                        digest.update(buffer, 0, count)
                        sink.write(buffer, 0, count)
                    }
                }
                val hash = digest.digest().joinToString("") { "%02x".format(it) }
                if (temp.length() != pack.bytes || hash != pack.sha || !temp.renameTo(model(pack))) {
                    throw BookException("The scan pack couldn’t be verified or saved. Try again.")
                }
            }
        } finally {
            temp.delete()
        }
    }

    fun isInstalled(language: String): Boolean =
        scanPack(language)?.let { model(it).isFile && model(it).length() == it.bytes } == true

    suspend fun remove(language: String) = installLock.withLock {
        val existing = model(pack(language))
        if (existing.isFile && !existing.delete()) throw BookException("The scan pack couldn’t be removed.")
    }

    fun recognize(
        uri: Uri, index: Int, language: String, cancelled: () -> Boolean,
    ): Pair<String, List<Pair<String, List<ReadRect>>>> =
        recognizePage(uri, index, language, includeRegions = true, cancelled = cancelled)

    fun regions(uri: Uri, index: Int, language: String, paragraphs: List<String>): List<List<ReadRect>> {
        if (paragraphs.isEmpty()) return emptyList()
        return try {
            val (_, lines) = recognizePage(uri, index, language, includeRegions = true)
            verifiedParagraphRegions(paragraphs, lines)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: java.io.IOException) {
            emptyList()
        } catch (_: RuntimeException) {
            emptyList()
        }
    }

    private fun recognizePage(
        uri: Uri, index: Int, language: String, includeRegions: Boolean, cancelled: () -> Boolean = { false },
    ): Pair<String, List<Pair<String, List<ReadRect>>>> {
        val pack = pack(language)
        if (!isInstalled(language)) throw BookException("This page needs scanning. Edit book details and select Set up PDF scanning for its original language.")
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
                    lateinit var tess: TessBaseAPI
                    tess = TessBaseAPI { if (cancelled()) tess.stop() }
                    try {
                        if (!tess.init(root.path, pack.code)) throw BookException("The scan pack couldn’t open.")
                        tess.setImage(bitmap)
                        if (cancelled()) throw kotlinx.coroutines.CancellationException()
                        val text = tess.getUTF8Text().orEmpty().trim()
                        if (cancelled()) throw kotlinx.coroutines.CancellationException()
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
        val result = mutableListOf<Pair<String, List<ReadRect>>>()
        try {
            iterator.begin()
            var count = 0
            do {
                if (++count > 1500) return emptyList()
                val lineText = iterator.getUTF8Text(line).orEmpty().trim()
                if (lineText.isEmpty()) continue
                val box = iterator.getBoundingRect(line)
                val bounds = if (box == null || iterator.confidence(line) < 65f) emptyList()
                    else {
                        val rect = ReadRect(box.left.toFloat() / width, box.top.toFloat() / height,
                            box.right.toFloat() / width, box.bottom.toFloat() / height)
                        if (rect.isUsable()) listOf(rect.clipped()) else emptyList()
                    }
                // Keep the text of uncertain lines for ordering, but never trust their geometry.
                result += lineText to bounds
            } while (iterator.next(line))
        } finally {
            iterator.delete()
        }
        return result
    }

    private fun model(pack: OcrPack) = File(folder, "${pack.code}.traineddata")
    private fun pack(language: String): OcrPack = scanPack(language)
        ?: throw BookException("Melodify has no scan pack for this language. Select the PDF’s original language.")
}
