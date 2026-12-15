package com.aniket.melodify.app.data.audiobook.engine

import android.net.Uri
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aniket.melodify.app.data.audiobook.PdfBooks
import com.aniket.melodify.app.data.audiobook.PdfNativeModelInstaller
import com.aniket.melodify.app.data.audiobook.preparePdfSentenceAudio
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
    @Test fun extractsTranslatesAndRendersActualPdfOffline() {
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
                val translations = IndicTrans2TextEngine(pack, IndicPdfTextFrontend(), 2).use { engine ->
                    val bengali = engine.translateEnglishSentence(extracted, "bn")
                    assertTrue(bengali, bengali.contains("পরিবর্তন") && bengali.contains("পার্থক্য"))
                    val hindi = engine.translateEnglishSentence(extracted, "hi")
                    assertTrue(hindi, hindi.any { it in '\u0900'..'\u097f' && it.isLetter() })
                    listOf("bn" to bengali, "hi" to hindi)
                }
                val voicePack = checkNotNull(PdfNativeModelInstaller(context).ready(PdfNativeModelInstaller.Pack.VOICE))
                    .toPath().resolve("onnx")
                val assets = context.filesDir.toPath().resolve("native-probe")
                MithiPdfNarrationProbe(voicePack, assets).use { narrator ->
                    for ((language, text) in translations) {
                        val wav = File.createTempFile("melodify-narration-$language-", ".wav", context.cacheDir)
                        try {
                            val timing = preparePdfSentenceAudio(listOf(text), listOf(listOf(text.indices)), wav) { sentence, segment ->
                                narrator.render(sentence, language, segment.toPath())
                            }
                            val cue = timing.cues.single()
                            assertEquals(0, cue.start)
                            assertEquals(text.length, cue.end)
                            val decoder = MediaExtractor()
                            try {
                                decoder.setDataSource(wav.absolutePath)
                                assertEquals(1, decoder.trackCount)
                                val format = decoder.getTrackFormat(0)
                                assertEquals(24_000, format.getInteger(MediaFormat.KEY_SAMPLE_RATE))
                                assertEquals(1, format.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                                assertTrue(format.getLong(MediaFormat.KEY_DURATION) >= 400_000)
                            } finally { decoder.release() }
                        } finally { wav.delete() }
                    }
                }
            } finally {
                fixture.delete()
            }
        }
    }
}
