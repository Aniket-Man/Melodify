package com.aniket.melodify.app.data.audiobook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], manifest = org.robolectric.annotation.Config.NONE, application = android.app.Application::class)
class AuthorProfileTest {
    @Test fun aMatchingBookDisambiguatesAnAuthor() {
        assertEquals("OL1A", selectAuthorIdentity(listOf("OL1A"), listOf("OL1A", "OL2A")))
        assertNull(selectAuthorIdentity(listOf("OL1A", "OL2A"), listOf("OL1A", "OL2A")))
        assertNull(selectAuthorIdentity(emptyList(), listOf("OL1A", "OL2A")))
        assertEquals("OL1A", selectAuthorIdentity(emptyList(), listOf("OL1A", "OL1A")))
    }

    @Test fun authorsMatchAcrossCatalogNamingDifferences() {
        assertEquals(bookAuthorKey("Sir Arthur Conan Doyle"), bookAuthorKey("Arthur Conan Doyle"))
        assertEquals(bookAuthorKey("José Martí"), bookAuthorKey("Jose Marti"))
        assertTrue(hasAuthorName("রবীন্দ্রনাথ ঠাকুর"))
        assertFalse(hasAuthorName("Unknown Author"))
        assertFalse(hasAuthorName("Various"))
    }

    @Test fun onlyTrustedCatalogCoverArtworkIsAccepted() {
        val json = """{"books":[
            {"id":"1","title":"One","coverart_jpg":"http://archive.org/services/img/example"},
            {"id":"2","title":"Two","coverart_jpg":"https://archive.org.evil.example/image.jpg"}
        ]}"""
        val (results, count) = LibriVox.parseListing(json)
        assertEquals(2, count)
        assertEquals("https://archive.org/services/img/example", results[0].cover)
        assertNull(results[1].cover)
    }
}
