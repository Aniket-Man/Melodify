package com.aniket.melodify.app.data.audiobook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadAlongTest {
    private val english = listOf("First paragraph.", "Then go home.")
    private val bengali = listOf("প্রথম অনুচ্ছেদ।", "তারপর বাড়ি যাও।")

    @Test fun translatedAndOriginalParagraphsShareOneAnchor() {
        val translated = PreparedPage(english, listOf(0, 4750), bengali)
        val original = PreparedPage(english, listOf(0, 2000), english)
        val anchor = translated.paragraphAt(5000)
        assertEquals(1, anchor)
        assertEquals("তারপর বাড়ি যাও।", translated.displayText(true)?.get(anchor))
        assertEquals("Then go home.", translated.displayText(false)?.get(anchor))
        assertEquals(2000L, original.seekStart(anchor))
    }

    @Test fun legacyPagesNeverPretendOriginalIsTranslated() {
        val legacy = PreparedPage(english, listOf(0, 2000))
        assertNull(legacy.displayText(true))
        assertEquals(english, legacy.displayText(false))
        assertEquals(1, legacy.paragraphAt(2050))
    }

    @Test fun seekingUsesRealBoundariesAndRejectsUnverifiedOffsets() {
        val page = PreparedPage(english, listOf(0, 4300), bengali)
        assertEquals(0, page.paragraphAt(4299))
        assertEquals(1, page.paragraphAt(4300))
        assertEquals(4300L, page.seekStart(1, 5800))
        assertNull(page.seekStart(1, 4300))
        assertNull(page.seekStart(2))
        assertFalse(PreparedPage(english, listOf(0, 0)).timingsValid())
        assertNull(PreparedPage(english, listOf(50L)).seekStart(0))
    }

    @Test fun pageRegionsAcceptExactAlignedTextAndKeepItsLineBoxes() {
        val a = ReadRect(.1f, .1f, .9f, .15f)
        val b = ReadRect(.1f, .2f, .5f, .24f)
        val c = ReadRect(.1f, .4f, .8f, .44f)
        assertEquals(listOf(listOf(a, b), listOf(c)), verifiedParagraphRegions(
            english, listOf("First\nparagraph." to listOf(a, b), "Then go home." to listOf(c)),
        ))
        assertTrue(a.contains(.4f, .12f))
        assertFalse(a.contains(.4f, .19f))
    }

    @Test fun uncertainCoordinatesAreSkippedAndReorderedTextNeverHighlights() {
        val valid = ReadRect(.1f, .1f, .9f, .2f)
        val invalid = ReadRect(-1f, .1f, .9f, .2f)
        assertTrue(verifiedParagraphRegions(english,
            listOf("Then go home." to listOf(valid), "First paragraph." to listOf(valid))).isEmpty())
        assertEquals(listOf(emptyList<ReadRect>(), listOf(valid)), verifiedParagraphRegions(english,
            listOf("First paragraph." to listOf(invalid), "Then go home." to listOf(valid))))
        assertTrue(verifiedParagraphRegions(english, emptyList()).isEmpty())
    }

    @Test fun glowFallsBackToActualSpokenPassageThenRecoversVerifiedInk() {
        val a = ReadRect(.1f, .1f, .9f, .15f)
        val b = ReadRect(.2f, .2f, .8f, .25f)
        val regions = listOf(emptyList(), listOf(a, b))
        assertEquals(PdfGlowCue(spokenPassage = bengali[0]), pdfGlowCue(0, regions, bengali))
        assertEquals(PdfGlowCue(rects = listOf(a, b)), pdfGlowCue(1, regions, bengali))
        assertEquals(PdfGlowCue(spokenPassage = bengali[1]), pdfGlowCue(1, emptyList(), bengali))
    }

    @Test fun glowNeverGuessesGeometryOrDisplaysTextWithoutAPlaybackAnchor() {
        val bad = ReadRect(-1f, .1f, .9f, .15f)
        assertEquals(PdfGlowCue(spokenPassage = english[0]), pdfGlowCue(0, listOf(listOf(bad)), english))
        assertEquals(PdfGlowCue(), pdfGlowCue(-1, emptyList(), english))
        assertEquals(PdfGlowCue(), pdfGlowCue(2, emptyList(), english))
        assertEquals(PdfGlowCue(), pdfGlowCue(0, emptyList(), emptyList()))
    }
}
