package com.aniket.melodify.app.data.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

class AudioAlignmentTest {

    private val hopsPerSecond = 1_000 / ALIGNMENT_HOP_MS

    private fun noise(seconds: Int, seed: Int): FloatArray {
        val random = Random(seed)
        return FloatArray(seconds * hopsPerSecond) { random.nextFloat() }
    }

    @Test
    fun findsIntroInTheVideo() {
        val song = noise(60, seed = 1)
        val video = noise(7, seed = 2) + song
        assertEquals(7_000L, estimateVideoOffsetMs(song, video))
    }

    @Test
    fun findsSongIntroMissingFromTheVideo() {
        val song = noise(60, seed = 1)
        val video = song.copyOfRange(3 * hopsPerSecond, song.size)
        assertEquals(-3_000L, estimateVideoOffsetMs(song, video))
    }

    @Test
    fun findsNoOffsetWhenBothMatch() {
        val song = noise(60, seed = 1)
        assertEquals(0L, estimateVideoOffsetMs(song, song.copyOf()))
    }

    @Test
    fun toleratesADifferentMaster() {
        val song = noise(60, seed = 1)
        val random = Random(3)
        val video = noise(5, seed = 2) + FloatArray(song.size) { song[it] * 0.6f + random.nextFloat() * 0.25f }
        assertEquals(5_000L, estimateVideoOffsetMs(song, video))
    }

    @Test
    fun rejectsUnrelatedAudio() {
        assertNull(estimateVideoOffsetMs(noise(60, seed = 1), noise(60, seed = 2)))
    }

    @Test
    fun rejectsPerfectlyRepetitiveAudioBecauseEveryRepeatMatches() {
        val bar = noise(2, seed = 1)
        val song = FloatArray(60 * hopsPerSecond) { bar[it % bar.size] }
        assertNull(estimateVideoOffsetMs(song, song.copyOf()))
    }

    @Test
    fun rejectsAudioTooShortToCompare() {
        assertNull(estimateVideoOffsetMs(noise(5, seed = 1), noise(60, seed = 2)))
    }

    @Test
    fun consistentEstimateAcceptsAVideoWithOneOffsetThroughout() {
        val song = noise(60, seed = 1)
        val video = noise(7, seed = 2) + song
        assertEquals(7_000L, estimateConsistentVideoOffsetMs(song, video))
    }

    @Test
    fun consistentEstimateAcceptsAVideoThatReplacesTheSongOpening() {
        val song = noise(60, seed = 1)
        val video = noise(25, seed = 2) + song.copyOfRange(30 * hopsPerSecond, song.size)
        assertEquals(-5_000L, estimateConsistentVideoOffsetMs(song, video))
    }

    @Test
    fun consistentEstimateRejectsUnrelatedAudio() {
        assertNull(estimateConsistentVideoOffsetMs(noise(60, seed = 1), noise(100, seed = 2)))
    }

    @Test
    fun consistentEstimateRejectsAVideoReEditedPartway() {
        val song = noise(60, seed = 1)
        val middle = song.size / 2
        val video = song.copyOfRange(0, middle) + noise(9, seed = 2) + song.copyOfRange(middle, song.size)
        assertNull(estimateConsistentVideoOffsetMs(song, video))
    }

    @Test
    fun mapsAVideoIntroAndInsertedScene() {
        val song = noise(70, seed = 1)
        val cut = 27 * hopsPerSecond
        val video = noise(5, seed = 2) + song.copyOfRange(0, cut) +
            noise(9, seed = 3) + song.copyOfRange(cut, song.size)
        val points = estimateVideoSyncPoints(song, video)
        assertEquals(listOf(VideoSyncPoint(0L, 5_000L), VideoSyncPoint(27_000L, 14_000L)), points)
        assertEquals(VideoSyncPosition(31_950L, 5_000L, true), videoSyncPosition(26_950L, 5_000L, points))
        assertEquals(VideoSyncPosition(41_000L, 14_000L, true), videoSyncPosition(27_000L, 5_000L, points))
    }

    @Test
    fun holdsTheLastVideoFrameWhenTheEditOmitsPartOfTheSong() {
        val song = noise(72, seed = 4)
        val cut = 28 * hopsPerSecond
        val resume = 35 * hopsPerSecond
        val video = song.copyOfRange(0, cut) + song.copyOfRange(resume, song.size)
        val points = estimateVideoSyncPoints(song, video)

        assertEquals(listOf(VideoSyncPoint(0L, 0L), VideoSyncPoint(35_000L, -7_000L)), points)
        assertEquals(VideoSyncPosition(27_950L, 0L, false), videoSyncPosition(32_000L, 0L, points))
        assertEquals(VideoSyncPosition(28_000L, -7_000L, true), videoSyncPosition(35_000L, 0L, points))
    }

    @Test
    fun mapsASecondEditAfterOneMinute() {
        val song = noise(110, seed = 8)
        val scene = 25 * hopsPerSecond
        val cut = 72 * hopsPerSecond
        val resume = 77 * hopsPerSecond
        val video = song.copyOfRange(0, scene) + noise(9, seed = 9) +
            song.copyOfRange(scene, cut) + song.copyOfRange(resume, song.size)
        val points = estimateVideoSyncPoints(song, video)

        assertEquals(
            listOf(VideoSyncPoint(0L, 0L), VideoSyncPoint(25_000L, 9_000L), VideoSyncPoint(77_000L, 4_000L)),
            points,
        )
    }

    @Test
    fun doesNotInventAnEditForUnrelatedAudio() {
        assertEquals(emptyList<VideoSyncPoint>(), estimateVideoSyncPoints(noise(80, seed = 17), noise(90, seed = 21)))
    }

    @Test
    fun onsetsOnlyCountRisesInLoudness() {
        val onsets = onsetEnvelope(floatArrayOf(0f, 1f, 0.5f))
        assertEquals(0f, onsets[0])
        assertEquals(true, onsets[1] > 0f)
        assertEquals(0f, onsets[2])
    }
}
