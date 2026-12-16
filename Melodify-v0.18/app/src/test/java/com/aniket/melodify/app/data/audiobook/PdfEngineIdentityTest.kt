package com.aniket.melodify.app.data.audiobook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class PdfEngineIdentityTest {
    @Test fun legacyCacheNamesAreUnchanged() {
        assertEquals("mlkit-17.0.3-book",PdfEngineIdentity.Default.translationLayerKey("book"))
        assertEquals("book",PdfEngineIdentity.Default.speechMaterial("book"))
    }

    @Test fun changingSpeechOnlyReusesTranslationButNotSpeech() {
        val standard=PdfEngineIdentity.Default
        val mithi=PdfEngineIdentity(speech="mithi-edge-7daa03162a35")
        assertEquals(standard.translationLayerKey("book"),mithi.translationLayerKey("book"))
        assertNotEquals(standard.speechMaterial("book"),mithi.speechMaterial("book"))
    }

    @Test fun changingTranslationInvalidatesTextAndSpeech() {
        val standard=PdfEngineIdentity.Default
        val indic=PdfEngineIdentity(translation="indictrans2-e88c4f837dfb")
        assertNotEquals(standard.translationLayerKey("book"),indic.translationLayerKey("book"))
        assertNotEquals(standard.speechMaterial("book"),indic.speechMaterial("book"))
    }
}
