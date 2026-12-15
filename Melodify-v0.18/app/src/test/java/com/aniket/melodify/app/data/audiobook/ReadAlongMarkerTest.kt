package com.aniket.melodify.app.data.audiobook

import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class ReadAlongMarkerTest {
    private val passage = "One. Two."
    private val first = SpeechCue(0, 0, 4, 0, 1_000, TimingPrecision.SENTENCE)
    private val second = SpeechCue(0, 5, 9, 1_000, 2_000, TimingPrecision.SENTENCE)

    @Test fun sentenceChangesAtAudioBoundaryAndSeeksBack() {
        val page = PreparedPage(listOf(passage), listOf(0), cues = listOf(first, second))
        assertEquals(first, page.activeSentence(0, 500, passage))
        assertEquals(second, page.activeSentence(0, 1_000, passage))
        assertNull(page.activeSentence(0, 2_000, passage))
        assertEquals(first, page.activeSentence(0, 0, passage))
        assertEquals(listOf("One.", "Two."), page.readerSegments(listOf(passage)).map { it.third })
        assertEquals(.5f, markerProgress(1_500, 1_000, 2_000), .001f)
        assertEquals(0f, markerProgress(1_000, 1_000, 2_000), .001f)
    }

    @Test fun onlyVerifiedSentenceInkIsSelected() {
        val left = ReadRect(.1f, .1f, .2f, .2f)
        val right = ReadRect(.3f, .1f, .4f, .2f)
        val offsets = listOf(listOf(ReadGlyph(0, 4, left), ReadGlyph(5, 9, right)))
        val rows = listOf(listOf(left.union(right)))
        assertEquals(listOf(right), pdfSentenceCue(0, second, listOf(passage), rows, offsets, listOf(passage)).rects)
        assertEquals("Two.", pdfSentenceCue(0, second, listOf(passage), rows, emptyList(), listOf(passage)).spokenPassage)
        val bengali = "এক। দুই।"
        val translated = pdfSentenceCue(0, null, listOf(passage), rows, offsets, listOf(bengali))
        assertTrue(translated.rects.isEmpty())
        assertEquals(bengali, translated.spokenPassage)
    }

    @Test fun translatedAudioUsesItsExplicitSourceSentenceAndClipOffset() {
        val spoken = "দুই।"
        val part = PreparedPage(listOf("Two."), listOf(0), listOf(spoken),
            sourceCues = listOf(SpeechCue(0, 0, 4, 0, 900, TimingPrecision.SENTENCE)), sourceOffset = 5)
        val cue = part.activeSourceSentence(0, 500)!!
        assertEquals(5, cue.start)
        val ink = ReadRect(.3f, .1f, .4f, .2f)
        val marker = pdfSentenceCue(0, cue, listOf(passage), emptyList(),
            listOf(listOf(ReadGlyph(5, 9, ink))), listOf(spoken), verifiedSource = true)
        assertTrue(marker.progressive)
        assertEquals(listOf(ink), marker.rects)
    }

    @Test fun missingTimestampDoesNotInventSentenceTiming() {
        val page = PreparedPage(listOf(passage), listOf(0), cues = listOf(first))
        assertEquals(listOf(passage), page.readerSegments(listOf(passage)).map { it.third })
        val text = "One. Two."
        assertEquals(listOf("One.", "Two."), sentenceRanges(text, Locale.ENGLISH).map(text::substring))
    }
}
