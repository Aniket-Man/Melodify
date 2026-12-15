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
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

@kotlinx.serialization.Serializable
internal data class PdfSourcePage(val text: List<String>, val regions: List<List<ReadRect>>? = null)

internal data class PdfReadPage(val bitmap: Bitmap, val regions: List<List<ReadRect>>, val glyphs: List<List<ReadGlyph>> = emptyList())

internal class PdfBooks(private val context: Context) {
    private val ocr = PdfOcr(context)
    private val resolver: ContentResolver get() = context.contentResolver

    suspend fun inspect(
        uri: Uri, suggestedId: String? = null, displayName: String? = null, knownFingerprint: String? = null,
    ): Pair<Audiobook, String> {
        val id = suggestedId ?: UUID.randomUUID().toString()
        val fingerprint = knownFingerprint ?: fingerprint(uri)
        return withDocument(uri) { pdf ->
            val name = (displayName ?: resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null })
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

    fun page(book: Audiobook, index: Int): List<String> = extractPage(book, index).text

    fun extractPage(book: Audiobook, index: Int, cancelled: () -> Boolean = { false }): PdfSourcePage {
        val uri = Uri.parse(requireNotNull(book.document))
        val selectable = withDocument(uri) { pdf ->
            if (index !in 0 until pdf.numberOfPages) throw BookException("That page is unavailable.")
            text(pdf, index)
        }
        if (cancelled()) throw CancellationException()
        if (BookText.isReadable(selectable)) return PdfSourcePage(BookText.paragraphs(selectable))
        return access {
            val (recognized, lines) = ocr.recognize(uri, index, book.language, cancelled)
            if (recognized.length > MAX_PAGE_TEXT) throw BookException("This PDF page contains too much text to prepare.")
            val paragraphs = BookText.paragraphs(recognized)
            PdfSourcePage(paragraphs, verifiedParagraphRegions(paragraphs, lines))
        }
    }

    fun readAlongPage(
        book: Audiobook, index: Int, source: List<String>, verified: List<List<ReadRect>>? = null,
    ): PdfReadPage {
        val uri = Uri.parse(requireNotNull(book.document))
        return withDocument(uri) { pdf ->
            if (index !in 0 until pdf.numberOfPages) throw BookException("That page is unavailable.")
            var glyphs: List<List<ReadGlyph>> = emptyList()
            val regions = when {
                source.isEmpty() -> emptyList()
                BookText.isReadable(text(pdf, index)) ->
                    selectableRegions(pdf, index, source) { glyphs = it }.ifEmpty { verified.orEmpty() }
                else -> verified ?: ocr.regions(uri, index, book.language, source)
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
                        PdfReadPage(bitmap, regions, glyphs)
                    } catch (error: Exception) {
                        bitmap.recycle()
                        throw error
                    }
                }
            }
        }
    }

    private fun selectableRegions(
        pdf: PDDocument, index: Int, source: List<String>, details: ((List<List<ReadGlyph>>) -> Unit)? = null,
    ): List<List<ReadRect>> {
        val page = pdf.getPage(index)
        val crop = page.cropBox
        // Only draw when the extraction and Android renderer can share this coordinate space.
        if (page.rotation != 0 || crop.width <= 0f || crop.height <= 0f ||
            crop.lowerLeftX != 0f || crop.lowerLeftY != 0f || page.userUnit != 1f) return emptyList()
        val groups = mutableListOf<Pair<String, List<ReadRect>>>()
        val words = StringBuilder()
        val glyphGroups = mutableListOf<List<ReadGlyph>>()
        val glyphs = mutableListOf<ReadGlyph>()
        val line = mutableListOf<ReadRect>()
        val lines = mutableListOf<ReadRect>()
        var unreliable = false
        fun finishLine() {
            line.reduceOrNull(ReadRect::union)?.let(lines::add)
            line.clear()
        }
        fun finishParagraph() {
            finishLine()
            if (words.isNotBlank()) {
                groups += words.toString() to lines.toList()
                glyphGroups += glyphs.toList()
            }
            glyphs.clear()
            words.clear()
            lines.clear()
        }
        val stripper = object : PDFTextStripper() {
            override fun writeString(text: String, textPositions: List<TextPosition>) {
                var offset = words.length
                val exact = details != null && textPositions.joinToString("") { it.unicode.orEmpty() } == text
                words.append(text)
                for (position in textPositions) {
                    val chars = position.unicode.orEmpty()
                    val begin = offset
                    offset += chars.length
                    if (position.dir != 0f) unreliable = true
                    val x = position.x
                    val y = position.y
                    val box = ReadRect(
                        x / crop.width, (y - position.height - 1f) / crop.height,
                        (x + position.width) / crop.width, (y + 2f) / crop.height,
                    )
                    if (box.isUsable()) {
                        line += box.clipped()
                        if (exact && chars.isNotBlank()) glyphs += ReadGlyph(begin, offset, box.clipped())
                    } else if (chars.isNotBlank()) unreliable = true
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
        if (details != null && groups.size == source.size) details(groups.mapIndexed { i, group ->
            // Do not reuse offsets if normalization, OCR, or PDF ordering changed the text.
            if (group.first == source[i]) glyphGroups[i] else emptyList()
        })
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
        val disk = File(context.cacheDir, "audiobook-pdf-scratch").apply { mkdirs() }
        val budget = disk.usableSpace - PDF_FREE_SPACE_RESERVE
        if (!disk.isDirectory || budget <= PDF_PARSE_MEMORY) {
            throw BookException("Free up some device storage before opening this PDF.")
        }
        val memory = MemoryUsageSetting.setupMixed(PDF_PARSE_MEMORY, budget).setTempDir(disk)
        stream(uri).use { source ->
            PDDocument.load(source, memory).use { pdf ->
                if (!pdf.currentAccessPermission.canExtractContent()) {
                    throw BookException("This PDF is protected and its permissions restrict text extraction.")
                }
                if (pdf.isEncrypted) throw BookException("This PDF is protected by encryption. Choose an unencrypted copy you can access.")
                if (pdf.numberOfPages < 1) throw BookException("This PDF has no readable pages.")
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
        throw BookException("This PDF is password-protected. Choose an unencrypted copy you can access.")
    } catch (_: SecurityException) {
        throw BookException("Melodify can’t access this PDF. Choose Find PDF again.")
    } catch (_: java.io.FileNotFoundException) {
        throw BookException("Melodify can’t access this PDF. Choose Find PDF again.")
    } catch (error: IOException) {
        val noSpace = generateSequence(error as Throwable) { it.cause }
            .any { failure ->
                val message = failure.message.orEmpty()
                message.contains("No space left", true) || message.contains("ENOSPC", true) ||
                    message.contains("Maximum allowed scratch file memory", true)
            }
        if (noSpace) throw BookException("This PDF needs more temporary space. Free up storage and try again.")
        throw BookException("This PDF is damaged or unsupported. Choose another file.")
    } catch (_: RuntimeException) {
        throw BookException("This PDF is damaged or unsupported. Choose another file.")
    }

    private fun stream(uri: Uri): java.io.InputStream =
        resolver.openInputStream(uri) ?: throw java.io.FileNotFoundException()

    private fun String?.cleanMetadata(): String = this?.trim().orEmpty()
        .takeUnless { it.lowercase() in setOf("untitled", "unknown", "author", "none", "microsoft word") }
        .orEmpty().take(180)

    private companion object {
        const val PDF_PARSE_MEMORY = 8L * 1024 * 1024
        const val PDF_FREE_SPACE_RESERVE = 64L * 1024 * 1024
        const val MAX_PAGE_TEXT = 28_000
    }
}
