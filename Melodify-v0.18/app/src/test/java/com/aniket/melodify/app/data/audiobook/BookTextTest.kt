package com.aniket.melodify.app.data.audiobook

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = android.app.Application::class)
class BookTextTest {
    @Test fun preservesParagraphOrderAndKnownSpelling() {
        assertEquals(
            listOf("A well-known book has a soft hyphen.", "Printed in 1901."),
            BookText.paragraphs("A well-known book has\na soft hy­phen.\r\n\r\nPrinted in 1901."),
        )
        assertFalse(BookText.isReadable("\n\uFFFD\uFFFD\uFFFD 001"))
        assertTrue(BookText.isReadable("A real paragraph from the text."))
    }

    @Test fun detectsBengaliAndDevanagariAndLeavesAmbiguousLatinToTheReader() {
        assertEquals("bn", BookText.originalLanguage("আমার বই", null))
        assertEquals("hi", BookText.originalLanguage("यह मेरी किताब है", null))
        assertEquals("", BookText.originalLanguage("Une phrase sans métadonnées.", null))
        assertEquals("en", BookText.originalLanguage("A short book.", "en-IN"))
    }

    @Test fun segmentsKeepGraphemesIntact() {
        val family = "👩‍👩‍👧‍👦"
        val chunks = BookText.chunks("${family}${family}", Locale.ENGLISH, family.length)
        assertEquals(listOf(family, family), chunks)
        assertTrue(BookText.chunks("A line of several words.", Locale.ENGLISH, 10).all { it.length <= 10 })
    }

    @Test fun paragraphAnchorUsesMeasuredOffsets() {
        val page = PreparedPage(listOf("One", "Two", "Three"), listOf(0L, 400L, 850L))
        assertEquals(0, page.paragraphAt(399))
        assertEquals(1, page.paragraphAt(400))
        assertEquals(2, page.paragraphAt(4_000))
    }
}
