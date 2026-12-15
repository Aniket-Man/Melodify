package com.aniket.melodify.app.data.audiobook

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

private const val FIXTURE = "audiobook-followon/step9-mixed-rotated.pdf"
private const val PIPE = "content://com.aniket.melodify.test.audiobook.pdf/book"

class PdfPipeFixture : ContentProvider() {
    override fun onCreate(): Boolean = true
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor =
        MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply {
            val size = requireNotNull(context).assets.open(FIXTURE).use { it.readBytes().size.toLong() }
            addRow(arrayOf<Any>("Mixed and rotated fixture.pdf", size))
        }
    override fun getType(uri: Uri) = "application/pdf"
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        require(mode == "r")
        val (read, write) = ParcelFileDescriptor.createPipe()
        Thread {
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(write).use { out ->
                    requireNotNull(context).assets.open(FIXTURE).use { it.copyTo(out) }
                }
            } catch (_: java.io.IOException) {
                // A capability probe may close the read side before staging begins.
            }
        }.apply { isDaemon = true }.start()
        return read
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}

@RunWith(AndroidJUnit4::class)
class FollowOnPdfDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun nonSeekableProviderCreatesAPrivatePdfAndTheRotatedPageRenders() = runBlocking {
        val importer = PdfImport(context)
        val progress = mutableListOf<PdfCopyProgress>()
        val input = importer.open(Uri.parse(PIPE), progress::add)
        val privateFile = importer.pendingFile(input.uri)
        assertNotNull(privateFile)
        try {
            val pdf = PdfBooks(context)
            val (book, preview) = pdf.inspect(input.uri, displayName = input.name, knownFingerprint = input.fingerprint)
            assertEquals(3, book.pages)
            assertTrue(preview.isNotBlank())
            assertEquals(progress.last().total, progress.last().bytes)
            val image = pdf.readAlongPage(book, 2, pdf.page(book, 2)).bitmap
            try { assertTrue(image.width > 0 && image.height > 0) } finally { image.recycle() }
        } finally { privateFile?.delete() }
    }

    @Test fun nativeOcrReadsHindiBengaliAndGujaratiWithVerifiedPacks() {
        val args: Bundle = InstrumentationRegistry.getArguments()
        assumeTrue("The device test runner needs the verified optional packs", args.getString("scanPacks") == "installed")
        val samples = listOf(Triple("bn", "ben", "এটি একটি বাংলা বই"),
            Triple("hi", "hin", "यह एक हिंदी किताब है"), Triple("gu", "guj", "આ એક ગુજરાતી પુસ્તક છે"))
        val pdfReader = PdfBooks(context)
        for ((language, model, expected) in samples) {
            val file = File.createTempFile("ocr-sample-", ".pdf", context.cacheDir)
            val bitmap = instrumentation.context.assets.open("audiobook-followon/$model.png").use(BitmapFactory::decodeStream)
            try {
                val count = if (language == "bn") 30 else 1
                val document = PdfDocument()
                try {
                    repeat(count) { i ->
                        val page = document.startPage(PdfDocument.PageInfo.Builder(650, 180, i + 1).create())
                        page.canvas.drawColor(android.graphics.Color.WHITE)
                        page.canvas.drawBitmap(bitmap, null, Rect(0, 0, 650, 110), null)
                        document.finishPage(page)
                    }
                    file.outputStream().use(document::writeTo)
                } finally { document.close() }
                val book = Audiobook("native-ocr", "Scan fixture", "", language, Uri.fromFile(file).toString(), pages = count)
                for (page in setOf(0, count - 1)) {
                    val text = pdfReader.page(book, page).joinToString(" ")
                    assertTrue("$language page ${page + 1} did not recognize the expected fixture", text.contains(expected))
                }
            } finally { bitmap.recycle(); file.delete() }
        }
    }
}
