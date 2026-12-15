package com.aniket.melodify.app.data.audiobook

import com.aniket.melodify.app.ui.audiobook.CatalogPager
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class CatalogBrowseTest {
    @Test fun normalizationPreservesIndicVowelsAndMatchesAccentedLatin() {
        assertEquals("cafe muller", normalizedBookSearch(" Café  Müller "))
        assertEquals("বাংলা किताब ગુજરાતી", normalizedBookSearch("বাংলা किताब ગુજરાતી"))
        val book = Audiobook("local", "Café", "লেখক", "bn", document = "content://sample")
        assertTrue(matchesPrivateBook(book, normalizedBookSearch("cafe")))
        assertTrue(matchesPrivateBook(book, normalizedBookSearch("লেখ")))
        assertFalse(matchesPrivateBook(book.copy(document = null), normalizedBookSearch("cafe")))
    }

    @Test fun slowCancelledPageCannotReplaceNewQueryAndEditionsDedupeById() = runTest {
        val pager = CatalogPager(this) { field, query, offset ->
            if (query == "old") withContext(NonCancellable) { delay(1_000) }
            else delay(10)
            when {
                query == "old" -> CatalogPage(listOf(edition("old")), null, false)
                offset > 0 -> CatalogPage(listOf(edition("1"), edition("3")), null, false)
                field == CatalogField.AUTHOR -> CatalogPage(listOf(edition("1"), edition("2")), null, false)
                else -> CatalogPage(listOf(edition("1")), 24, false)
            }
        }
        pager.reset("old", listOf(CatalogField.TITLE))
        runCurrent()
        pager.reset("new", listOf(CatalogField.TITLE, CatalogField.AUTHOR))
        advanceUntilIdle()
        assertEquals(listOf("1", "2"), pager.results.value.editions.map { it.id })
        assertTrue(pager.results.value.hasMore)
        pager.next()
        advanceUntilIdle()
        assertEquals(listOf("1", "2", "3"), pager.results.value.editions.map { it.id })
        assertFalse(pager.results.value.hasMore)
    }

    @Test fun retryKeepsPreviouslyLoadedPageAndReportsCachedResults() = runTest {
        var failed = false
        val pager = CatalogPager(this) { _, _, offset ->
            if (offset > 0 && !failed) {
                failed = true
                throw BookException("Offline")
            }
            CatalogPage(listOf(edition(if (offset == 0) "1" else "2")), (24).takeIf { offset == 0 }, offset > 0)
        }
        pager.reset("", listOf(CatalogField.BROWSE))
        advanceUntilIdle()
        pager.next()
        advanceUntilIdle()
        assertEquals("Offline", pager.results.value.error)
        assertEquals("1", pager.results.value.editions.single().id)
        pager.next()
        advanceUntilIdle()
        assertTrue(pager.results.value.offline)
        assertEquals(2, pager.results.value.editions.size)
    }

    private fun edition(id: String) = CatalogEdition(id, "Edition", "Author", "English", "https://librivox.org/$id")
}
