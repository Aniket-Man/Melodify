package com.aniket.melodify.app.data.audiobook

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PdfReadAlongDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val paragraph = "This is an original test paragraph."

    @Test fun selectableTextHasVerifiedPositionsOnTheRenderedPage() {
        fixture(imageOnly = false) { book ->
            val reader = PdfBooks(context)
            val text = reader.page(book, 0)
            assertEquals(listOf(paragraph), text)
            val rendered = reader.readAlongPage(book, 0, text)
            try {
                assertTrue(rendered.bitmap.width > 0)
                assertEquals(1, rendered.regions.size)
                val line = rendered.regions.single().single()
                assertTrue(line.contains(.2f, .25f))
                assertTrue(!line.contains(.2f, .80f))
            } finally {
                rendered.bitmap.recycle()
            }
        }
    }

    @Test fun anImageOnlyPageStillRendersWithoutUnverifiedHighlights() {
        fixture(imageOnly = true) { book ->
            val rendered = PdfBooks(context).readAlongPage(book, 0, emptyList())
            try {
                assertTrue(rendered.bitmap.height > 0)
                assertTrue(rendered.regions.isEmpty())
            } finally {
                rendered.bitmap.recycle()
            }
        }
    }

    private inline fun fixture(imageOnly: Boolean, run: (Audiobook) -> Unit) {
        val file = File.createTempFile("reader-fixture-", ".pdf", context.cacheDir)
        try {
            val doc = PdfDocument()
            try {
                val page = doc.startPage(PdfDocument.PageInfo.Builder(360, 480, 1).create())
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 13f }
                if (imageOnly) {
                    val bitmap = Bitmap.createBitmap(360, 480, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    Canvas(bitmap).drawText(paragraph, 36f, 122f, paint)
                    page.canvas.drawBitmap(bitmap, 0f, 0f, null)
                    doc.finishPage(page)
                    bitmap.recycle()
                } else {
                    page.canvas.drawText(paragraph, 36f, 122f, paint)
                    doc.finishPage(page)
                }
                file.outputStream().use(doc::writeTo)
            } finally {
                doc.close()
            }
            run(Audiobook(id = "fixture", title = "Reader test", author = "", language = "en",
                document = Uri.fromFile(file).toString(), pages = 1))
        } finally {
            file.delete()
        }
    }
}
