package com.aniket.melodify.app.data.audiobook

import android.app.Application
import android.net.Uri
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = Application::class)
class PdfBooksTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var reader: PdfBooks

    @Before fun initialize() {
        val context = RuntimeEnvironment.getApplication()
        PDFBoxResourceLoader.init(context)
        reader = PdfBooks(context)
    }

    @Test fun textPdfWithBlankCoverUsesFirstReadablePage() = runBlocking {
        val file = fixture("text.pdf") {
            addPage(PDPage())
            addReadablePage()
        }
        val (book, preview) = reader.inspect(Uri.fromFile(file), "retained-book")
        assertEquals("Untitled book", book.title)
        assertEquals(1, book.firstReadablePage)
        assertEquals(2, book.pages)
        assertNull(book.cover)
        assertTrue(preview.contains("Synthetic test paragraph"))
        assertEquals(listOf("Synthetic test paragraph."), reader.page(book, 1))
        assertThrows(BookException::class.java) { reader.page(book, 0) }
        assertEquals(64, book.fingerprint?.length)
    }

    @Test fun protectedPdfAndDamagedPdfHaveClearErrors() {
        val protected = fixture("protected.pdf") {
            addReadablePage()
            protect(StandardProtectionPolicy("owner", "reader", AccessPermission().apply { setCanExtractContent(false) }))
        }
        val broken = temporary.newFile("broken.pdf").apply { writeText("Not a PDF file") }
        val accessError = assertThrows(BookException::class.java) { runBlocking { reader.inspect(Uri.fromFile(protected), "protected") } }
        assertTrue(accessError.message.orEmpty().contains("protected"))
        val corruptError = assertThrows(BookException::class.java) { runBlocking { reader.inspect(Uri.fromFile(broken), "broken") } }
        assertTrue(corruptError.message.orEmpty().contains("damaged"))
    }

    private fun fixture(name: String, contents: PDDocument.() -> Unit): File =
        temporary.newFile(name).also { output ->
            PDDocument().use { document ->
                document.documentInformation.title = "Untitled"
                contents(document)
                document.save(output)
            }
        }

    private fun PDDocument.addReadablePage() {
        val page = PDPage().also(::addPage)
        PDPageContentStream(this, page).use { stream ->
            stream.beginText()
            stream.setFont(PDType1Font.HELVETICA, 12f)
            stream.newLineAtOffset(50f, 600f)
            stream.showText("Synthetic test paragraph.")
            stream.endText()
        }
    }
}
