package com.aniket.melodify.app.data.audiobook

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.provider.OpenableColumns
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class PdfReadPage(val bitmap: Bitmap, val regions: List<List<ReadRect>>)

internal class PdfBooks(private val context: Context) {
    private val ocr = PdfOcr(context)
    private val resolver: ContentResolver get() = context.contentResolver

    suspend fun inspect(uri: Uri, suggestedId: String? = null): Pair<Audiobook, String> {
        val id = suggestedId ?: UUID.randomUUID().toString()
        val fingerprint = fingerprint(uri)
        return withDocument(uri) { pdf ->
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
                ?.replace(Regex("\\.pdf$", RegexOption.IGNORE_CASE), "").orEmpty()
            val title = pdf.documentInformation.title.cleanMetadata().ifBlank { name.ifBlank { "Untitled book" } }
            val author = pdf.documentInformation.author.cleanMetadata()
            val isbn = pdf.documentInformation.getCustomMetadataValue("ISBN").orEmpty().take(24)
            val first = text(pdf, 0)
            var previewPage = 0
            var preview = first.takeIf(BookText::isReadable).orEmpty()
            for (index in 1 until minOf(4, pdf.numberOfPages)) {
                if (preview.isNotEmpty()) break
                val candidate = text(pdf, index)
                if (BookText.isReadable(candidate)) {
                    preview = candidate
                    previewPage = index
                }
            }
            Audiobook(
                id = id,
                title = title,
                author = author,
                language = BookText.originalLanguage(preview, pdf.documentCatalog.language),
                document = uri.toString(),
                fingerprint = fingerprint,
                pages = pdf.numberOfPages,
                firstReadablePage = previewPage,
                isbn = isbn,
                headings = outline(pdf),
                cover = if (suggestedId == null && first.length < 220) renderCover(uri, id) else null,
            ) to BookText.paragraphs(preview).joinToString("\n\n").take(700)
        }
    }

    suspend fun installOcr(language: String) = ocr.install(language)
    fun hasOcr(language: String) = ocr.isInstalled(language)
    suspend fun removeOcr(language: String) = ocr.remove(language)

    fun page(book: Audiobook, index: Int): List<String> =
        withDocument(Uri.parse(requireNotNull(book.document))) { pdf ->
            if (index !in 0 until pdf.numberOfPages) throw BookException("That page is unavailable.")
            val selectable = text(pdf, index)
            val readable = if (BookText.isReadable(selectable)) selectable
                else ocr.recognize(Uri.parse(book.document), index, book.language)
            if (readable.length > MAX_PAGE_TEXT) throw BookException("This PDF page contains too much text to prepare.")
            BookText.paragraphs(readable)
        }

    fun readAlongPage(book: Audiobook, index: Int, source: List<String>): PdfReadPage {
        val uri = Uri.parse(requireNotNull(book.document))
        return withDocument(uri) { pdf ->
            if (index !in 0 until pdf.numberOfPages) throw BookException("That page is unavailable.")
            val regions = when {
                source.isEmpty() -> emptyList()
                BookText.isReadable(text(pdf, index)) -> selectableRegions(pdf, index, source)
                else -> ocr.regions(uri, index, book.language, source)
            }
            val descriptor = resolver.openFileDescriptor(uri, "r")
                ?: throw BookException("Melodify can’t access this PDF. Choose Find PDF again.")
            val renderer = try { PdfRenderer(descriptor) } catch (error: Exception) {
                descriptor.close()
                throw error
            }
            renderer.use {
                it.openPage(index).use { page ->
                    val scale = minOf(2.75f, 1800f / maxOf(page.width, page.height))
                    val bitmap = Bitmap.createBitmap(
                        (page.width * scale).toInt().coerceAtLeast(1),
                        (page.height * scale).toInt().coerceAtLeast(1),
                        Bitmap.Config.ARGB_8888,
                    )
                    try {
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        PdfReadPage(bitmap, regions)
                    } catch (error: Exception) {
                        bitmap.recycle()
                        throw error
                    }
                }
            }
        }
    }

    private fun selectableRegions(pdf: PDDocument, index: Int, source: List<String>): List<List<ReadRect>> {
        val page = pdf.getPage(index)
        val crop = page.cropBox
        // Only draw when the extraction and Android renderer can share this coordinate space.
        if (page.rotation != 0 || crop.width <= 0f || crop.height <= 0f ||
            crop.lowerLeftX != 0f || crop.lowerLeftY != 0f || page.userUnit != 1f) return emptyList()
        val groups = mutableListOf<Pair<String, List<ReadRect>>>()
        val words = StringBuilder()
        val line = mutableListOf<ReadRect>()
        val lines = mutableListOf<ReadRect>()
        var unreliable = false
        fun finishLine() {
            line.reduceOrNull(ReadRect::union)?.let(lines::add)
            line.clear()
        }
        fun finishParagraph() {
            finishLine()
            if (words.isNotBlank()) groups += words.toString() to lines.toList()
            words.clear()
            lines.clear()
        }
        val stripper = object : PDFTextStripper() {
            override fun writeString(text: String, textPositions: List<TextPosition>) {
                words.append(text)
                for (position in textPositions) {
                    if (position.dir != 0f) unreliable = true
                    val x = position.x
                    val y = position.y
                    val box = ReadRect(
                        x / crop.width, (y - position.height - 1f) / crop.height,
                        (x + position.width) / crop.width, (y + 2f) / crop.height,
                    )
                    if (box.isUsable()) line += box.clipped() else if (!position.unicode.isNullOrBlank()) unreliable = true
                }
            }

            override fun writeWordSeparator() { words.append(' ') }
            override fun writeLineSeparator() { words.append(' '); finishLine() }
            override fun writeParagraphStart() = finishParagraph()
            override fun writeParagraphEnd() = finishParagraph()
        }
        stripper.startPage = index + 1
        stripper.endPage = index + 1
        stripper.getText(pdf)
        finishParagraph()
        if (unreliable) return emptyList()
        return verifiedParagraphRegions(source, groups)
    }

    private fun text(pdf: PDDocument, index: Int): String = PDFTextStripper().apply {
        startPage = index + 1
        endPage = index + 1
        // Preserve the document order. Sorting across a multi-column page can interleave its columns.
        paragraphEnd = "\n\n"
    }.getText(pdf).trim().also {
        if (it.length > MAX_PAGE_TEXT) throw BookException("This PDF page contains too much text to prepare.")
    }

    private fun outline(pdf: PDDocument): List<BookHeading> {
        val result = mutableListOf<BookHeading>()
        var remaining = 500
        fun visit(first: PDOutlineItem?, depth: Int) {
            var node = first
            while (node != null && remaining > 0 && depth < 8) {
                remaining--
                val item = node
                val page = runCatching { item.findDestinationPage(pdf) }.getOrNull()
                if (page != null && !item.title.isNullOrBlank()) {
                    val i = pdf.pages.indexOf(page)
                    if (i in 0 until pdf.numberOfPages) result += BookHeading(i, item.title.take(160))
                }
                visit(item.firstChild, depth + 1)
                node = item.nextSibling
            }
        }
        visit(pdf.documentCatalog.documentOutline?.firstChild, 0)
        return result.distinctBy { it.page }.sortedBy { it.page }
    }

    private fun renderCover(uri: Uri, id: String): String? = runCatching {
        resolver.openFileDescriptor(uri, "r")?.use { descriptor ->
            PdfRenderer(descriptor).use { renderer ->
                renderer.openPage(0).use { page ->
                    val scale = minOf(1f, 480f / maxOf(page.width, page.height))
                    val bitmap = Bitmap.createBitmap(
                        (page.width * scale).toInt().coerceAtLeast(1),
                        (page.height * scale).toInt().coerceAtLeast(1),
                        Bitmap.Config.ARGB_8888,
                    )
                    try {
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        // White title pages and blank scans get the same designed fallback.
                        val samples = (1..15).sumOf { y ->
                            (1..15).count { x ->
                                val pixel = bitmap.getPixel(x * (bitmap.width - 1) / 16, y * (bitmap.height - 1) / 16)
                                minOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel)) < 220
                            }
                        }
                        if (samples < 26) null else saveCover(bitmap, id)
                    } finally {
                        bitmap.recycle()
                    }
                }
            }
        }
    }.getOrNull()

    fun saveCover(bitmap: Bitmap, id: String): String {
        val dir = File(context.noBackupFilesDir, "audiobooks/covers").apply { mkdirs() }
        val file = File(dir, "${id}.jpg")
        val temp = File.createTempFile("cover-", ".jpg", dir)
        try {
            val wrote = temp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 87, it) }
            if (!wrote || !temp.renameTo(file)) throw BookException("The cover couldn’t be saved.")
        } finally {
            temp.delete()
        }
        return Uri.fromFile(file).toString()
    }

    private suspend fun fingerprint(uri: Uri): String = access {
        val digest = MessageDigest.getInstance("SHA-256")
        stream(uri).use { source ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = source.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }

    private inline fun <T> withDocument(uri: Uri, block: (PDDocument) -> T): T = access {
        PDFBoxResourceLoader.init(context)
        stream(uri).use { source ->
            PDDocument.load(source, MemoryUsageSetting.setupMainMemoryOnly(MAX_PDF_BYTES)).use { pdf ->
                if (pdf.isEncrypted || !pdf.currentAccessPermission.canExtractContent()) {
                    throw BookException("This PDF is protected. Choose an unrestricted copy you can access.")
                }
                if (pdf.numberOfPages !in 1..MAX_PAGES) {
                    throw BookException("Choose a PDF with 1–${MAX_PAGES} pages.")
                }
                block(pdf)
            }
        }
    }

    private inline fun <T> access(block: () -> T): T = try {
        block()
    } catch (error: CancellationException) {
        throw error
    } catch (error: BookException) {
        throw error
    } catch (_: InvalidPasswordException) {
        throw BookException("This PDF is protected. Choose an unrestricted copy you can access.")
    } catch (_: SecurityException) {
        throw BookException("Melodify can’t access this PDF. Choose Find PDF again.")
    } catch (_: java.io.FileNotFoundException) {
        throw BookException("Melodify can’t access this PDF. Choose Find PDF again.")
    } catch (_: IOException) {
        throw BookException("This PDF is damaged or unsupported. Choose another file.")
    } catch (_: RuntimeException) {
        throw BookException("This PDF is damaged or unsupported. Choose another file.")
    }

    private fun stream(uri: Uri): FilterInputStream {
        val input = resolver.openInputStream(uri) ?: throw java.io.FileNotFoundException()
        return object : FilterInputStream(input) {
            private var count = 0L
            private fun account(bytes: Int): Int {
                if (bytes > 0) count += bytes
                if (count > MAX_PDF_BYTES) throw BookException("Choose a PDF smaller than 32 MB.")
                return bytes
            }
            override fun read(): Int = super.read().also { if (it >= 0) account(1) }
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int =
                account(super.read(bytes, offset, length))
        }
    }

    private fun String?.cleanMetadata(): String = this?.trim().orEmpty()
        .takeUnless { it.lowercase() in setOf("untitled", "unknown", "author", "none", "microsoft word") }
        .orEmpty().take(180)

    private companion object {
        const val MAX_PDF_BYTES = 32L * 1024 * 1024
        const val MAX_PAGE_TEXT = 28_000
        const val MAX_PAGES = 1_500
    }
}
