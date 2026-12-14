package com.aniket.melodify.app.data.audiobook

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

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

    @Test fun downloadsAreBoundedBeforeDecoding() {
        val bytes = byteArrayOf(1, 2, 3)
        assertArrayEquals(bytes, bytes.inputStream().readBounded(3))
        assertThrows(BookException::class.java) { bytes.inputStream().readBounded(2) }
    }
}
