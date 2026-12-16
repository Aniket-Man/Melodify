package com.aniket.melodify.app.data.audiobook.engine

import android.net.Uri
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aniket.melodify.app.data.audiobook.PdfBooks
import com.aniket.melodify.app.data.audiobook.AudiobookLibrary
import com.aniket.melodify.app.data.audiobook.PreparedPage
import kotlinx.serialization.json.Json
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
            val assets = File(context.filesDir, "native-probe")
            val pronunciation = File(context.noBackupFilesDir, "pdf-pronunciation")
            check(!pronunciation.exists()) { "Run the QA probe in a fresh test install" }
            try {
                for (name in listOf(
                    "mithi-phone-vocab.json", "espeak-web/espeak_g2p.mjs",
                    "espeak-web/vendor/espeak/espeak-ng.js", "espeak-web/vendor/espeak/espeak-ng.data",
                )) {
                    val target = File(pronunciation, name)
                    target.parentFile?.mkdirs()
                    File(assets, name).copyTo(target)
                }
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
                val library = AudiobookLibrary(context)
                val bookForTranslation = book.copy(language = "en")
                for ((language, speaker) in listOf("bn" to "charvi", "hi" to "anirban")) {
                    val choice = "@pdf1:indic:mithi:$speaker"
                    val wav = library.preparePassage(bookForTranslation, 0, 0, language, choice, piece = 0)
                    val meta = File(wav.parentFile, "${wav.nameWithoutExtension}.json")
                    val readAlong = Json.decodeFromString<PreparedPage>(meta.readText())
                    val spoken = readAlong.narratedText.orEmpty().single()
                    assertEquals(sample, readAlong.text.single())
                    assertTrue(spoken, if (language == "bn") {
                        spoken.contains("পরিবর্তন") && spoken.contains("পার্থক্য")
                    } else spoken.any { it in '\u0900'..'\u097f' && it.isLetter() })
                    assertEquals(0, readAlong.cues.single().start)
                    assertEquals(spoken.length, readAlong.cues.single().end)
                    assertEquals(sample.length, readAlong.sourceCues.single().end)
                    val decoder = MediaExtractor()
                    try {
                        decoder.setDataSource(wav.absolutePath)
                        assertEquals(1, decoder.trackCount)
                        val format = decoder.getTrackFormat(0)
                        assertEquals(24_000, format.getInteger(MediaFormat.KEY_SAMPLE_RATE))
                        assertEquals(1, format.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                        assertTrue(format.getLong(MediaFormat.KEY_DURATION) >= 400_000)
                    } finally { decoder.release() }
                    val previousTimestamp = meta.lastModified()
                    assertEquals(wav, library.preparePassage(bookForTranslation, 0, 0, language, choice, piece = 0))
                    assertEquals(previousTimestamp, meta.lastModified())
                }
            } finally {
                fixture.delete()
                pronunciation.deleteRecursively()
            }
        }
    }
}
