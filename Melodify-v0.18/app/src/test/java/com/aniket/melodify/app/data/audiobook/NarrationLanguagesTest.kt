package com.aniket.melodify.app.data.audiobook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NarrationLanguagesTest {
    private val officialMlKitIndianTags = setOf("bn", "gu", "hi", "kn", "mr", "ta", "te", "ur")
    private val provider = (officialMlKitIndianTags + "en")::contains

    @Test fun allScheduledLanguagesAreListedButUnsupportedPacksAreNotOffered() {
        assertEquals(22, scheduledBookLanguages.size)
        assertEquals(23, audiobookLanguageTags.size)
        assertEquals(officialMlKitIndianTags,
            scheduledBookLanguages.keys.filter { translationStatus("en", it, provider) }.toSet())
        assertFalse(translationStatus("en", "pa", provider))
        assertFalse(translationStatus("pa", "hi", provider))
        assertFalse(translationStatus("", "hi", provider))
    }

    @Test fun readingOriginalDoesNotRequireATranslatorEvenWhereNoneExists() {
        assertTrue(translationStatus("pa-IN", "pa", provider))
        assertTrue(translationStatus("bn-BD", "bn-IN", provider))
        assertTrue(translationStatus("en-IN", "hi-IN", provider))
        assertTrue(translationStatus("en", "bn", provider))
    }

    @Test fun defaultNetworkPolicyAndOcrCoverageRemainExplicit() {
        assertTrue(BookReaderSettings().wifiOnlyTranslation)
        assertFalse(BookReaderSettings().copy(wifiOnlyTranslation = false).wifiOnlyTranslation)
        assertEquals(listOf("en", "hi", "bn", "gu"), audiobookScanTags)
        assertEquals(1_418_394L, scanPack("gu-IN")?.bytes)
        assertEquals(null, scanPack("ta"))
    }
}
