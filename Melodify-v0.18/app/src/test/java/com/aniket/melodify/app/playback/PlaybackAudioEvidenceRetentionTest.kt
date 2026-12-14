package com.aniket.melodify.app.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackAudioEvidenceRetentionTest {
    @Test fun keepsMeasuredQualityAcrossSameStreamRefreshes() {
        for (codec in listOf(ObservedAudioCodec.AAC, ObservedAudioCodec.OPUS, ObservedAudioCodec.MP3, ObservedAudioCodec.FLAC)) {
            val evidence = PlaybackAudioEvidence("song", "stream", "test", codec, 44_100, null, false, 128)
            assertEquals(evidence, evidence.forActiveStream("song", "stream"))
        }
    }

    @Test fun dropsPreviousRecordingEvenWhenStreamKeyMatches() {
        assertNull(evidence.forActiveStream("next-song", "stream"))
    }

    @Test fun dropsPreviousRenditionEvenWhenRecordingMatches() {
        assertNull(evidence.forActiveStream("song", "fallback"))
    }

    @Test fun missingFormatOrStoppedPlayerStaysBlank() {
        val missing: PlaybackAudioEvidence? = null
        assertNull(missing.forActiveStream("song", "stream"))
        assertNull(evidence.forActiveStream(null, null))
    }

    private val evidence = PlaybackAudioEvidence("song", "stream", "test", ObservedAudioCodec.FLAC, 44_100, 16, false)
}
