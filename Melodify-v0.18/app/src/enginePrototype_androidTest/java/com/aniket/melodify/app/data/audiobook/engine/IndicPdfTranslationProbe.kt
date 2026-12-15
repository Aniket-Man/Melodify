package com.aniket.melodify.app.data.audiobook.engine

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aniket.melodify.app.data.audiobook.PdfBooks
import com.aniket.melodify.app.data.audiobook.PdfNativeModelInstaller
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class IndicPdfTranslationProbe {
    @Test fun extractsAndTranslatesAnActualPdfOffline() {
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            PDFBoxResourceLoader.init(context)
            val fixture = File.createTempFile("melodify-offline-pdf-", ".pdf", context.cacheDir)
            val sample = "Small changes can make a big difference."
            try {
                PDDocument().use { doc ->
                    val page = PDPage()
                    doc.addPage(page)
                    PDPageContentStream(doc, page).use { out ->
                        out.beginText()
                        out.setFont(PDType1Font.HELVETICA, 14f)
                        out.newLineAtOffset(60f, 700f)
                        out.showText(sample)
                        out.endText()
                    }
                    doc.save(fixture)
                }
                val pdf = PdfBooks(context)
                val book = pdf.inspect(Uri.fromFile(fixture), displayName = "Translation sample").first
                val extracted = pdf.extractPage(book, 0).text.joinToString(" ").trim()
                assertEquals(sample, extracted)
                val pack = checkNotNull(PdfNativeModelInstaller(context).ready(PdfNativeModelInstaller.Pack.TRANSLATION)) {
                    "Install the full translation pack through the app before switching to airplane mode"
                }.toPath()
                IndicTrans2TextEngine(pack, IndicPdfTextFrontend(), 2).use { engine ->
                    val bengali = engine.translateEnglishSentence(extracted, "bn")
                    assertTrue(bengali, bengali.contains("পরিবর্তন") && bengali.contains("পার্থক্য"))
                    val hindi = engine.translateEnglishSentence(extracted, "hi")
                    assertTrue(hindi, hindi.any { it in '\u0900'..'\u097f' && it.isLetter() })
                }
            } finally {
                fixture.delete()
            }
        }
    }
}
