package com.aniket.melodify.app.data.audiobook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = android.app.Application::class)
class LibriVoxTest {
    @Test fun preservesPublishedSectionsAndKnownDurations() {
        val book = LibriVox.parse("254", catalog)
        assertEquals("Pride and Prejudice (version 2)", book.title)
        assertEquals("Jane Austen", book.author)
        assertEquals(listOf("Chapters 1-4", "Chapter 5"), book.sections.map { it.title })
        assertEquals("Annie Coleman Rothenberg", book.sections[0].reader)
        assertEquals(1_628_000L, book.sections[0].durationMs)
        assertNull(book.sections[1].durationMs)
        assertNull(book.cover)
    }

    @Test fun rejectsWrongEditionsAndIncompleteSectionLists() {
        assertThrows(BookException::class.java) { LibriVox.parse("253", catalog) }
        assertThrows(BookException::class.java) { LibriVox.parse("254", catalog.replace("\"num_sections\":\"2\"", "\"num_sections\":\"3\"")) }
        assertThrows(BookException::class.java) { LibriVox.parse("254", catalog.replace("solo_pride_librivox/part-2", "another_recording/part-2")) }
    }

    @Test fun downloadsOnlyAnApprovedEditionFromArchive() {
        assertTrue(LibriVox.approvedAudio("lv-254", "https://archive.org/download/solo_pride_librivox/chapter.mp3"))
        assertFalse(LibriVox.approvedAudio("lv-254", "http://archive.org/download/solo_pride_librivox/chapter.mp3"))
        assertFalse(LibriVox.approvedAudio("lv-254", "https://archive.org.example/download/solo_pride_librivox/chapter.mp3"))
        assertFalse(LibriVox.approvedAudio("lv-200", "https://archive.org/download/solo_pride_librivox/chapter.mp3"))
    }

    private val catalog = """
        {"books":[{"id":"254","title":"Pride and Prejudice (version 2)","language":"English",
        "copyright_year":"1813","num_sections":"2","url_iarchive":"https://www.archive.org/details/solo_pride_librivox",
        "authors":[{"first_name":"Jane","last_name":"Austen"}],"translators":[],
        "sections":[
          {"id":"124173","section_number":"2","title":"Chapter 5","playtime":null,
           "listen_url":"https://www.archive.org/download/solo_pride_librivox/part-2.mp3"},
          {"id":"124172","section_number":"1","title":"Chapters 1-4","playtime":"1628",
           "listen_url":"https://www.archive.org/download/solo_pride_librivox/part-1.mp3",
           "readers":[{"display_name":"Annie Coleman Rothenberg"}]}
        ]}]}
    """.trimIndent()
}
