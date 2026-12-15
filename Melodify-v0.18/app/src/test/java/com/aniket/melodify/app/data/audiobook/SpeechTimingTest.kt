package com.aniket.melodify.app.data.audiobook

import java.util.Locale
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTimingTest {
    @Test fun frameTimingIsShiftedByRealPcmAndTextOffsets() {
        val text = "Read this."
        val cues = verifiedSpeechCues(text, Locale.ENGLISH, 0, 0, 900, PcmSegment(16_000, 12_000),
            listOf(EngineRange(0, 4, 1600), EngineRange(5, 9, 6400)))
        val prepared = PreparedPage(listOf("Source"), listOf(0), listOf(text), cues, TimingPrecision.WORD)
        assertEquals(SpeechCue(0, 0, 4, 1000, 1300, TimingPrecision.WORD), prepared.activeCue(0, 1100, text))
        assertEquals("this", prepared.activeCue(0, 1360, text)?.let { text.substring(it.start, it.end) })
        assertNull(prepared.activeCue(0, 850, text))
        assertNull(prepared.activeCue(0, 1660, text))
        assertEquals(prepared, Json.decodeFromString(PreparedPage.serializer(), Json.encodeToString(PreparedPage.serializer(), prepared)))
    }

    @Test fun outOfOrderAndOutOfFileCallbacksAreNeverShown() {
        val pcm = PcmSegment(16_000, 12_000)
        assertTrue(verifiedSpeechCues("Read this", Locale.ENGLISH, 0, 0, 0, pcm,
            listOf(EngineRange(5, 9, 3000), EngineRange(0, 4, 4000))).isEmpty())
        assertTrue(verifiedSpeechCues("Read this", Locale.ENGLISH, 0, 0, 0, pcm,
            listOf(EngineRange(0, 4, 12000))).isEmpty())
        assertTrue(verifiedSpeechCues("𐐀a", Locale.ENGLISH, 0, 0, 0, pcm,
            listOf(EngineRange(1, 2, 10))).isEmpty())
    }

    @Test fun originalParagraphIsIndependentFromHindiAndBengaliCueRanges() {
        val original = "The original page."
        listOf("यह किताब है।" to "hi", "এটি বাংলা বই।" to "bn").forEach { (spoken, language) ->
            val end = spoken.indexOf(' ')
            val cues = verifiedSpeechCues(spoken, Locale.forLanguageTag(language), 0, 0, 0,
                PcmSegment(1000, 2000), listOf(EngineRange(0, end, 70)))
            val page = PreparedPage(listOf(original), listOf(0), listOf(spoken), cues)
            assertEquals(original, page.text.single())
            assertTrue(cues.any { it.precision == TimingPrecision.SENTENCE && it.end == spoken.length })
            assertNull(page.activeCue(0, 60, spoken))
        }
    }

    @Test fun oldSidecarsRemainParagraphTimedAndInvalidTimesStayNeutral() {
        val old = Json.decodeFromString<PreparedPage>("""{"text":["Original"],"startsMs":[0]}""")
        assertEquals(TimingPrecision.PARAGRAPH, old.precision)
        assertNull(old.activeCue(0, 0, "Original"))
        assertEquals(TimingPrecision.UNAVAILABLE, PreparedPage(emptyList(), emptyList()).precision)
    }
}
