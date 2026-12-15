package com.aniket.melodify.app.data.audiobook

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = Application::class)
class BookPassageQueueTest {
    @Test fun transportRoutesByPageWhenCurrentPageHasMultipleMediaItems() {
        val book = Audiobook("pdf", "Test book", "An Author", "en", document = "content://fixture", pages = 5)
        val queue = book.queue("bn", "offline-voice", splitPage = 2, passages = (0..3).map { PassageAddress(it) })
        assertEquals(listOf(0, 1, 2, 2, 2, 2, 3, 4), queue.map { it.cursor()?.index })
        assertEquals(2, bookSectionQueueIndex(queue, book.id, 2))
        assertEquals(6, bookSectionQueueIndex(queue, book.id, 3))
        assertEquals(1, bookSectionQueueIndex(queue, book.id, 1))
        assertEquals(-1, bookSectionQueueIndex(queue, "other", 2))
        assertEquals(3, queue[5].cursor()?.passage)
        assertEquals(3, queue[5].trackNumber)
        assertEquals(queue.size, queue.map { it.internalTrackId }.distinct().size)
    }

    @Test fun resumeFormatSeparatesClipTimeFromLegacyPageTime() {
        val clip = BookCursor("book", 2, "bn", "offline", passage = 3, piece = 2)
        assertEquals(2, savedPassagePiece(clip.progressVariant()))
        assertTrue(isPassageOffset(clip.progressVariant()))
        assertFalse(isPassageOffset(clip.copy(passage = null).progressVariant()))
        assertEquals("bn/offline", savedBookVariant(clip.progressVariant()))
    }

    @Test fun switchingUsesRealParagraphStartsAndRejectsOffsetsPastEof() {
        val clock = PreparedPage(listOf("First.", "Second."), listOf(0, 834), listOf("প্রথম।", "দ্বিতীয়।"))
        assertEquals(0, clock.paragraphAt(833))
        assertEquals(1, clock.paragraphAt(834))
        assertEquals(834L, clock.seekStart(1, 835))
        assertNull(clock.seekStart(1, 834))
        assertNull(clock.seekStart(2, 1000))
    }
}
