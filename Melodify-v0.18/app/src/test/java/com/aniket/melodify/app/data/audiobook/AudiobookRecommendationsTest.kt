package com.aniket.melodify.app.data.audiobook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudiobookRecommendationsTest {
    private fun book(id: String, title: String, author: String, pdf: Boolean = false) = Audiobook(
        id = id, title = title, author = author, language = "en",
        document = "local".takeIf { pdf },
        sections = listOf(BookSection("1", "Chapter 1", "audio")),
    )

    private fun heard(id: String, milliseconds: Long = 90_000) = BookProgress(
        bookId = id, section = 0, positionMs = milliseconds, durationMs = 200_000,
        speed = 1f, updatedAt = 100,
    )

    private val base = listOf(
        book("lv-254", "Pride and Prejudice (version 2)", "Jane Austen"),
        book("lv-620", "Sense and Sensibility", "Jane Austen"),
        book("lv-661", "Persuasion", "Jane Austen"),
        book("lv-332", "Wonderful Wizard of Oz", "L. Frank Baum"),
        book("lv-200", "Alice's Adventures in Wonderland", "Lewis Carroll"),
        book("pdf-private", "Private journal", "Jane Austen", pdf = true),
    )

    @Test fun coldStartIsStableAndNeverSurfacesPrivatePdfs() {
        val first = recommendAudiobooks(base, listOf(heard("pdf-private")), 20_000)
        assertEquals(first, recommendAudiobooks(base.reversed(), emptyList(), 20_000))
        assertFalse(first.personalized)
        assertTrue(first.books.none(Audiobook::isPdf))
        assertTrue(first.books.first().id.removePrefix("lv-") in LibriVox.starterIds)
    }

    @Test fun listeningChangesRankingWithoutRepeatingTheHeardWork() {
        val edition = book("lv-dup", "Pride and Prejudice", "Jane Austen")
        val results = recommendAudiobooks(base + edition, listOf(heard("lv-254")), 20_000)
        assertTrue(results.personalized)
        assertEquals(setOf("lv-620", "lv-661"), results.books.take(2).map(Audiobook::id).toSet())
        assertTrue(results.books.none { it.id == "lv-254" || it.id == "lv-dup" })
    }

    @Test fun aBriefPlayIsNotTreatedAsAListeningPreference() {
        assertEquals(recommendAudiobooks(base, emptyList(), 20_000),
            recommendAudiobooks(base, listOf(heard("lv-254", 2_000)), 20_000))
    }

    @Test fun exhaustedCatalogueDoesNotFillTheShelfWithRepeatedBooks() {
        val results = recommendAudiobooks(base, base.map { heard(it.id) }, 20_000)
        assertTrue(results.books.isEmpty())
    }
}
