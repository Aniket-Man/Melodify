package com.aniket.melodify.app.data.audiobook.engine

import android.net.Uri
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aniket.melodify.app.data.audiobook.PdfRendition
import com.aniket.melodify.app.data.audiobook.PdfBooks
import com.aniket.melodify.app.data.audiobook.AudiobookLibrary
import com.aniket.melodify.app.data.audiobook.PreparedPage
import com.aniket.melodify.app.data.audiobook.translateUncachedParagraphs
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
    @Test fun opensTranslatorOnceForUncachedParagraphs() = runBlocking {
        val calls = mutableListOf<List<String>>()
        val cache = mutableMapOf(1 to listOf("cached"))
        val input = listOf(listOf("first", "second"), listOf("middle"), listOf("last"))
        suspend fun run() = translateUncachedParagraphs(input, cache::get, { part, text -> cache[part] = text }) {
            calls += it
            it.map { sentence -> "spoken:$sentence" }
        }
        val expected = listOf(listOf("spoken:first", "spoken:second"), listOf("cached"), listOf("spoken:last"))
        assertEquals(expected, run())
        assertEquals(listOf(listOf("first", "second", "last")), calls)
        assertEquals(expected, run())
        assertEquals(1, calls.size)
    }

    @Test fun timesAFullEnglishPdfPageIntoSpokenBengali() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        PDFBoxResourceLoader.init(context)
        val pdfFile = File.createTempFile("melodify-page-benchmark-", ".pdf", context.cacheDir)
        val wav = File.createTempFile("melodify-page-benchmark-", ".wav", context.cacheDir)
        val sample = listOf(
            "When Leena reached the station, the platform was almost empty. Her morning train had been delayed by rain, so she found a seat beside the window and opened her notebook. She wanted to write about several small habits that had helped her finish difficult projects.",
            "At first, she tried to change everything at once. That did not work because the plan was too hard to follow after a long day. Instead, she began by writing one paragraph before breakfast and checking her notes again after dinner.",
            "After a few weeks, the routine felt ordinary. She could see which ideas were clear, which needed more evidence, and which should be saved for another chapter. When the train finally arrived, Leena closed her notebook and decided to keep the same routine the next morning.",
        )
        fun now() = android.os.SystemClock.elapsedRealtime()
        try {
            PDDocument().use { doc ->
                val page = PDPage()
                doc.addPage(page)
                PDPageContentStream(doc, page).use { out ->
                    out.beginText()
                    out.setFont(PDType1Font.HELVETICA, 12f)
                    out.newLineAtOffset(60f, 710f)
                    for (paragraph in sample) {
                        val lines = mutableListOf<String>()
                        var line = ""
                        for (word in paragraph.split(' ')) {
                            if (line.isNotEmpty() && line.length + word.length + 1 > 72) {
                                lines += line
                                line = word
                            } else line = listOf(line, word).filter(String::isNotEmpty).joinToString(" ")
                        }
                        if (line.isNotEmpty()) lines += line
                        for (entry in lines) {
                            out.showText(entry)
                            out.newLineAtOffset(0f, -17f)
                        }
                        out.newLineAtOffset(0f, -18f)
                    }
                    out.endText()
                }
                doc.save(pdfFile)
            }
            val pdf = PdfBooks(context)
            val extractedStart = now()
            val book = pdf.inspect(Uri.fromFile(pdfFile), displayName = "Full-page timing sample").first.copy(language = "en")
            val text = pdf.extractPage(book, 0).text.joinToString(" ")
            val extractionMs = now() - extractedStart
            val sentences = text.split(Regex("""(?<=[.!?])\s+""")).filter(String::isNotBlank)
            val sourceWords = text.split(Regex("""\s+""")).size
            assertTrue("fixture must be a full text page", sourceWords >= 120 && sentences.size >= 7)
            val backend = NativePdfNarrationBackend(context)
            val translateStart = now()
            val bengali = backend.translate(sentences, "en", "bn")
            val translationMs = now() - translateStart
            assertEquals(sentences.size, bengali.size)
            assertTrue("must contain Bengali output", bengali.all { line -> line.any { it in '\u0980'..'\u09ff' && it.isLetter() } })
            val synthesisStart = now()
            val timing = backend.synthesize(bengali, bengali.map { listOf(it.indices) }, "bn", "charvi", wav)
            val synthesisMs = now() - synthesisStart
            val decoder = MediaExtractor()
            try {
                decoder.setDataSource(wav.absolutePath)
                val lengthMs = decoder.getTrackFormat(0).getLong(MediaFormat.KEY_DURATION) / 1000L
                assertTrue(lengthMs > 20_000L && timing.cues.size >= sentences.size)
                android.util.Log.i("PdfPrepTime", "full_page words=$sourceWords sentences=${sentences.size} extract_ms=$extractionMs translate_ms=$translationMs voice_ms=$synthesisMs audio_ms=$lengthMs")
            } finally { decoder.release() }
        } finally {
            pdfFile.delete()
            wav.delete()
        }
    }

    @Test fun extractsTranslatesAndRendersActualPdfOffline() {
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            PDFBoxResourceLoader.init(context)
            val fixture = File.createTempFile("melodify-offline-pdf-", ".pdf", context.cacheDir)
            val sample = "Small changes can make a big difference."
            try {
                PDDocument().use { doc ->
                    repeat(2) {
                    val page = PDPage()
                    doc.addPage(page)
                    PDPageContentStream(doc, page).use { out ->
                        out.beginText()
                        out.setFont(PDType1Font.HELVETICA, 14f)
                        out.newLineAtOffset(60f, 700f)
                        out.showText(sample)
                        out.endText()
                    }
                    }
                    doc.save(fixture)
                }
                val pdf = PdfBooks(context)
                val book = pdf.inspect(Uri.fromFile(fixture), displayName = "Translation sample").first
                val extracted = pdf.extractPage(book, 0).text.joinToString(" ").trim()
                assertEquals(sample, extracted)
                val library = AudiobookLibrary(context)
                val bookForTranslation = book.copy(language = "en")
                for (pageIndex in 0..1) {
                    val language = "bn"
                    val speaker = "charvi"
                    val choice = PdfRendition(indic = true, mithi = true, voice = speaker).voiceKey()
                    assertEquals(PdfRendition(true, true, speaker), PdfRendition.parse(choice))
                    val started = android.os.SystemClock.elapsedRealtime()
                    val wav = library.preparePage(bookForTranslation, pageIndex, language, choice)
                    android.util.Log.i("PdfPrepTime", "cold page ${pageIndex + 1}: ${android.os.SystemClock.elapsedRealtime() - started} ms")
                    val meta = File(wav.parentFile, "${wav.nameWithoutExtension}.json")
                    val readAlong = Json.decodeFromString<PreparedPage>(meta.readText())
                    val spoken = readAlong.narratedText.orEmpty().single()
                    assertEquals(sample, readAlong.text.single())
                    assertTrue(spoken, if (language == "bn") {
                        spoken.contains("পরিবর্তন") && spoken.contains("পার্থক্য")
                    } else spoken.any { it in '\u0900'..'\u097f' && it.isLetter() })
                    assertEquals(0, readAlong.cues.single().start)
                    assertEquals(0L, readAlong.cues.single().fromMs)
                    assertEquals(spoken.length, readAlong.cues.single().end)
                    assertEquals(sample.length, readAlong.sourceCues.single().end)
                    val decoder = MediaExtractor()
                    try {
                        decoder.setDataSource(wav.absolutePath)
                        assertEquals(1, decoder.trackCount)
                        val format = decoder.getTrackFormat(0)
                        assertEquals(24_000, format.getInteger(MediaFormat.KEY_SAMPLE_RATE))
                        assertEquals(1, format.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                        val durationUs = format.getLong(MediaFormat.KEY_DURATION)
                        assertTrue(durationUs >= 400_000)
                        assertTrue(kotlin.math.abs(durationUs / 1_000 - readAlong.cues.single().untilMs) < 5)
                        println("Melodify page=${pageIndex + 1} durationMs=${durationUs / 1_000}")
                    } finally { decoder.release() }
                    val previousTimestamp = meta.lastModified()
                    assertEquals(wav, library.preparePage(bookForTranslation, pageIndex, language, choice))
                    assertEquals(previousTimestamp, meta.lastModified())
                }
            } finally {
                fixture.delete()
            }
        }
    }
}
