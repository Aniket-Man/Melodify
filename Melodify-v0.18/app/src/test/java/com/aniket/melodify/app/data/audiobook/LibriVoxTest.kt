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
        assertTrue(LibriVox.approvedAudio(Audiobook("lv-254", "", "", "en"), "https://archive.org/download/solo_pride_librivox/chapter.mp3"))
        assertFalse(LibriVox.approvedAudio(Audiobook("lv-254", "", "", "en"), "http://archive.org/download/solo_pride_librivox/chapter.mp3"))
        assertFalse(LibriVox.approvedAudio(Audiobook("lv-254", "", "", "en"), "https://archive.org.example/download/solo_pride_librivox/chapter.mp3"))
        assertFalse(LibriVox.approvedAudio(Audiobook("lv-200", "", "", "en"), "https://archive.org/download/solo_pride_librivox/chapter.mp3"))
    }

    @Test fun browsingAnUnvettedEditionKeepsPlaybackOnTheOfficialSite() {
        val (results, count) = LibriVox.parseListing(catalog.replace("254", "253"))
        assertEquals(1, count)
        val result = results.single()
        assertEquals("253", result.id)
        assertFalse(result.playableInApp)
        assertTrue(result.url.startsWith("https://librivox.org/"))
        assertFalse(LibriVox.approvedAudio(Audiobook("lv-253", "", "", "en"),
            "https://archive.org/download/solo_pride_librivox/chapter.mp3"))
        assertTrue(LibriVox.parseListing(catalog).first.single().playableInApp)
    }

    @Test fun bundledCatalogUsesOnlyApprovedRecordingAndArtworkLinks() {
        val seedFolder = java.io.File("src/main/assets/librivox")
        assertEquals(LibriVox.ids.toSet(), seedFolder.listFiles().orEmpty().map { it.nameWithoutExtension }.toSet())
        for (id in LibriVox.ids) {
            val book = LibriVox.parse(id, java.io.File(seedFolder, "$id.json").readText())
            assertEquals("lv-$id", book.id)
            assertTrue(book.sections.isNotEmpty())
            assertTrue(book.sections.all { LibriVox.approvedAudio(book, it.audio) })
            assertTrue(LibriVox.coverUrl(book.id)?.startsWith("https://archive.org/services/img/") == true)
        }
        assertNull(LibriVox.coverUrl("unapproved"))
        assertNull(LibriVox.coverUrl("200"))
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
