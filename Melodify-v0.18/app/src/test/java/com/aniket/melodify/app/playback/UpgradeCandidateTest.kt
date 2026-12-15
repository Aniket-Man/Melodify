package com.aniket.melodify.app.playback

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpgradeCandidateTest {

    private data class Candidate(val url: String, val durationSec: Int)

    @Test
    fun aMismatchedCandidateDoesNotBlockTheNextOne() = runBlocking {
        val calls = mutableListOf<Set<String>>()
        val selected = selectDurationCompatibleUpgrade(
            expectedSec = 149,
            urlOf = { it.url },
            durationSecOf = { it.durationSec },
        ) { excluded ->
            calls += excluded.toSet()
            when {
                "long" !in excluded -> Candidate("long", 248)
                else -> Candidate("match", 151)
            }
        }
        assertEquals("match", selected?.url)
        assertEquals(listOf(emptySet(), setOf("long")), calls)
    }

    @Test
    fun equivalentQualityDoesNotBlockABetterMatchingStream() = runBlocking {
        val calls = mutableListOf<Set<String>>()
        val selected = selectDurationCompatibleUpgrade(
            expectedSec = 185,
            urlOf = { it.url },
            durationSecOf = { it.durationSec },
            accepts = { it.url == "lossless" },
        ) { excluded ->
            calls += excluded.toSet()
            if ("fallback" !in excluded) Candidate("fallback", 185) else Candidate("lossless", 185)
        }
        assertEquals("lossless", selected?.url)
        assertEquals(listOf(emptySet(), setOf("fallback")), calls)
    }

    @Test
    fun noBetterMatchLeavesPlaybackUnchanged() = runBlocking {
        val selected = selectDurationCompatibleUpgrade(
            expectedSec = 185,
            urlOf = { it.url },
            durationSecOf = { it.durationSec },
            accepts = { false },
        ) { Candidate("same-quality", 185) }
        assertNull(selected)
    }

    @Test
    fun bothLookupsStartAndFasterLossyDoesNotHideLossless() = runBlocking {
        val alternativeStarted = CompletableDeferred<Unit>()
        val selected = withTimeout(2_000) {
            selectParallelQualityCandidate(
                preferred = { alternativeStarted.await(); "FLAC" },
                alternative = { alternativeStarted.complete(Unit); "AAC" },
                preferredIsFinal = { it == "FLAC" },
                alternativeIsBetter = { _, _ -> false },
            )
        }
        assertEquals("FLAC", selected)
    }

    @Test
    fun verifiedLosslessCancelsAnUnneededFallback() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val selected = withTimeout(2_000) {
            selectParallelQualityCandidate(
                preferred = { started.await(); "FLAC" },
                alternative = {
                    try { started.complete(Unit); awaitCancellation() }
                    finally { stopped.complete(Unit) }
                },
                preferredIsFinal = { true },
                alternativeIsBetter = { _, _ -> false },
            )
        }
        assertEquals("FLAC", selected)
        assertTrue(stopped.isCompleted)
    }

    @Test
    fun oneProviderFailureDoesNotLoseTheOtherStream() = runBlocking {
        val selected = selectParallelQualityCandidate(
            preferred = { throw java.io.IOException("provider unavailable") },
            alternative = { "AAC" },
            preferredIsFinal = { it == "FLAC" },
            alternativeIsBetter = { _, _ -> false },
        )
        assertEquals("AAC", selected)
    }

    @Test
    fun higherQualityLossyStreamCanWin() = runBlocking {
        val selected = selectParallelQualityCandidate(
            preferred = { 160 }, alternative = { 320 },
            preferredIsFinal = { false },
            alternativeIsBetter = { primary, other -> other > primary },
        )
        assertEquals(320, selected)
    }

    @Test
    fun everyMismatchLeavesPlaybackUnchanged() = runBlocking {
        val selected = selectDurationCompatibleUpgrade(
            expectedSec = 291,
            urlOf = { it.url },
            durationSecOf = { it.durationSec },
        ) { excluded ->
            val next = listOf("a" to 236, "b" to 400, "c" to 10).firstOrNull { it.first !in excluded }
            next?.let { Candidate(it.first, it.second) }
        }
        assertNull(selected)
    }

    @Test
    fun theAttemptCapIsHonored() = runBlocking {
        var calls = 0
        val selected = selectDurationCompatibleUpgrade(
            expectedSec = 100,
            maxAttempts = 3,
            urlOf = { it.url },
            durationSecOf = { it.durationSec },
        ) {
            calls++
            Candidate("again-$calls", 400)
        }
        assertNull(selected)
        assertEquals(3, calls)
    }

    @Test
    fun aRepeatedUrlStopsTheWalk() = runBlocking {
        var calls = 0
        val selected = selectDurationCompatibleUpgrade(
            expectedSec = 100,
            urlOf = { it.url },
            durationSecOf = { it.durationSec },
        ) {
            calls++
            Candidate("same", 400)
        }
        assertNull(selected)
        assertTrue(calls < UPGRADE_DURATION_ATTEMPTS)
    }

    @Test
    fun thirtyFiveSecondsIsStillTheCeiling() {
        assertTrue(durationCompatible(183, 183 + 35))
        assertTrue(!durationCompatible(183, 183 + 36))
    }

    @Test
    fun aTenSecondCeilingRejectsANearEditAndTakesTheNext() = runBlocking {
        val selected = selectDurationCompatibleUpgrade(
            expectedSec = 200,
            toleranceSec = 10,
            urlOf = { it.url },
            durationSecOf = { it.durationSec },
        ) { excluded ->
            when {
                "near" !in excluded -> Candidate("near", 220)
                else -> Candidate("close", 206)
            }
        }
        assertEquals("close", selected?.url)
    }
}
