package com.aniket.melodify.app.data.audiobook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RelatedBooksTest {
    private fun book(id: String, title: String, author: String = "Jane Austen", pdf: Boolean = false) =
        Audiobook(id = id, title = title, author = author, language = "en", document = "test".takeIf { pdf })

    @Test fun separatesPrivatePdfsAndSkipsDuplicateWorks() {
        val original = book("lv-254", "Pride and Prejudice (version 2)")
        val list = listOf(
            original, book("other-recording", "Pride and Prejudice"),
            book("emma", "Emma", " JANE AUSTEN "), book("emma-v2", "Emma (Version 2)"),
            book("persuasion", "Persuasion"), book("pdf-emma", "Emma", pdf = true),
            book("unknown", "Jane Eyre", "Charlotte Brontë"),
        )
        assertEquals(listOf("Emma", "Persuasion"), relatedByAuthor(original, list).map(Audiobook::title))
        val pdf = book("pdf-pride", "Pride and Prejudice", pdf = true)
        assertEquals(listOf("pdf-emma"), relatedByAuthor(pdf, list).map(Audiobook::id))
        assertTrue(relatedByAuthor(book("x", "Untitled", ""), list).isEmpty())
    }
}
