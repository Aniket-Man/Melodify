package com.aniket.melodify.app.data.audiobook

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = android.app.Application::class)
class BookCoverLookupTest {
    @Test fun isbnSearchDoesNotTransmitTitleOrAuthor() {
        val url = BookCoverLookup.requestUrl("Private title", "Private author", "978-0-14-032872-1")
        assertEquals("openlibrary.org", url.host)
        assertEquals("isbn:9780140328721", url.queryParameter("q"))
        assertNull(url.queryParameter("title"))
        assertNull(url.queryParameter("author"))
    }

    @Test fun searchesWithEncodedTitleAndAuthorOnly() {
        val url = BookCoverLookup.requestUrl("বাংলা & reading", "अनाम लेखक", "")
        assertEquals("বাংলা & reading", url.queryParameter("title"))
        assertEquals("अनाम लेखक", url.queryParameter("author"))
        assertNull(url.queryParameter("q"))
        assertEquals("5", url.queryParameter("limit"))
    }

    @Test fun incompleteMetadataNeverStartsABroadSearch() {
        assertThrows(BookException::class.java) { BookCoverLookup.requestUrl("Draft", "", "") }
    }

    @Test fun wrongTitleAuthorOrIsbnDoesNotOfferACover() {
        val book = Audiobook("local", "The Test Book", "Jane Austen", "en")
        val payload = """{"docs":[
            {"title":"Different Book","author_name":["Jane Austen"],"cover_i":1},
            {"title":"The Test Book","author_name":["Different Author"],"cover_i":2},
            {"title":"The Test Book","author_name":["Austen, Jane"],"cover_i":3,"isbn":["9780140328721"]}
        ]}"""
        assertEquals("/b/id/3-M.jpg", BookCoverLookup.matches(book, payload).single().url.encodedPath)
        assertEquals("/b/isbn/9780140328721-M.jpg",
            BookCoverLookup.matches(book.copy(isbn = "9780140328721"), payload).single().url.encodedPath)
        assertEquals(emptyList<CoverChoice>(), BookCoverLookup.matches(book.copy(isbn = "9780306406157"), payload))
        assertThrows(BookException::class.java) { BookCoverLookup.requestUrl(book.title, book.author, "9780140328722") }
    }

    @Test fun downloadsAreBoundedBeforeDecoding() {
        val bytes = byteArrayOf(1, 2, 3)
        assertArrayEquals(bytes, bytes.inputStream().readBounded(3))
        assertThrows(BookException::class.java) { bytes.inputStream().readBounded(2) }
    }
}
