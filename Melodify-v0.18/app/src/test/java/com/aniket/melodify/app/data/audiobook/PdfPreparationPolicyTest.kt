package com.aniket.melodify.app.data.audiobook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfPreparationPolicyTest {
    private val first = ReadRect(.1f, .1f, .8f, .15f)
    private val second = ReadRect(.1f, .2f, .7f, .25f)
    private val third = ReadRect(.1f, .4f, .7f, .45f)

    @Test fun matchedOcrLinesCanComposeOneNarratedParagraph() {
        assertEquals(listOf(listOf(first, second), listOf(third)), verifiedParagraphRegions(
            listOf("One paragraph wraps twice.", "A separate paragraph."),
            listOf("One paragraph" to listOf(first), "wraps twice." to listOf(second),
                "A separate paragraph." to listOf(third)),
        ))
    }

    @Test fun untrustedOrAmbiguousRegionsNeverLightTheWrongParagraph() {
        val spoken = listOf("First paragraph.", "Last paragraph.")
        assertEquals(listOf(emptyList<ReadRect>(), listOf(third)), verifiedParagraphRegions(
            spoken, listOf("First paragraph." to emptyList(), "Last paragraph." to listOf(third)),
        ))
        assertTrue(verifiedParagraphRegions(spoken, listOf("First paragraph. Last paragraph." to listOf(first))).isEmpty())
        assertTrue(verifiedParagraphRegions(spoken, listOf("Different words." to listOf(first),
            "Last paragraph." to listOf(third))).isEmpty())
        assertTrue(verifiedParagraphRegions(spoken, listOf("Last paragraph." to listOf(third),
            "First paragraph." to listOf(first))).isEmpty())
    }

    @Test fun bufferingCapsTheNextPagesAndStopsAtTheEnd() {
        assertEquals(1..24, narrationLookAhead(0, 5_000))
        assertEquals(2_001..2_024, narrationLookAhead(2_000, 5_000))
        assertEquals(listOf(7, 8), narrationLookAhead(6, 9).toList())
        assertTrue(narrationLookAhead(8, 9).isEmpty())
        assertTrue(narrationLookAhead(-1, 9).isEmpty())
    }

    @Test fun longParagraphStartsFromACompleteShortPassage() {
        val paragraph = "The first passage is short. The second sentence stands on its own. Last sentence here."
        assertEquals(listOf("The first passage is short.", "The second sentence stands on its own.", "Last sentence here."),
            narrationPieces(paragraph, "en", targetChars = 41))
        val source = listOf("A sentence with enough length to have boundaries. ".repeat(12).trim(), "Next paragraph.")
        val plan = narrationPassages(source, "en")
        assertTrue(plan.count { it.paragraph == 0 } > 1)
        assertEquals(PassageAddress(1, 0), plan.last())
    }

    @Test fun bufferBudgetAccountsForPlaybackSpeed() {
        assertEquals(180_000L, narrationBufferTarget(1f))
        assertEquals(360_000L, narrationBufferTarget(2f))
        assertTrue(hasBookPreloadBuffer(8_000, 39_000, 60_000, 2f))
        assertTrue(!hasBookPreloadBuffer(8_000, 24_000, 60_000, 2f))
        assertTrue(hasBookPreloadBuffer(8_000, 12_000, 12_000, 1f))
        assertTrue(!hasBookPreloadBuffer(11_999, 12_000, 12_000, 1f))
    }

    @Test fun mithiPreparesTwoPagesThenLooksAheadFourWithoutRunningPastTheBook() {
        assertEquals(8..9, mithiStartupPages(8, 100, fresh = true))
        assertEquals(8..8, mithiStartupPages(8, 9, fresh = true))
        assertEquals(8..8, mithiStartupPages(8, 100, fresh = false))
        assertEquals(9..12, narrationLookAhead(8, 100, MITHI_READY_PAGES))
        assertEquals(9..10, narrationLookAhead(8, 11, MITHI_READY_PAGES))
    }

    @Test fun aTrustworthyOutlineCanStartAtMainContentWithoutGuessing() {
        val book = Audiobook("book", "Test", "", "en", document = "content://book", pages = 100,
            firstReadablePage = 2, headings = listOf(BookHeading(2, "Contents"), BookHeading(5, "Introduction"),
                BookHeading(9, "Chapter 1: First Steps"), BookHeading(14, "Chapter 10")))
        assertEquals(9, pdfNarrationStart(book))
        assertEquals(5, pdfNarrationStart(book.copy(headings = book.headings.take(2))))
        assertEquals(2, pdfNarrationStart(book.copy(headings = listOf(BookHeading(45, "Chapter One")))))
        assertEquals(2, pdfNarrationStart(book.copy(headings = emptyList())))
    }
}
