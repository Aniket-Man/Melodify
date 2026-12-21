package com.aniket.melodify.app.data.canvas

import com.aniket.melodify.app.data.hybrid.bestpart.BestPartLyric
import com.aniket.melodify.app.data.hybrid.bestpart.Heatmap
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LoopCandidateSelectionTest {
    @Test fun candidateLimitsAndDiversity() {
        for (mode in LoopSearchMode.entries) {
            val result = chooseLoopAnchors(null, emptyList(), 240_000, 0, 20_000, mode)
            assertThat(result).hasSize(mode.candidateLimit)
            assertThat(result.first().startMs).isEqualTo(72_000L)
            assertThat(result.all { it.startMs in 0L..220_000L }).isTrue()
            assertThat(result.map { it.startMs }.sorted().zipWithNext().all { (a, b) -> b - a >= 20_000 }).isTrue()
        }
        assertThat(chooseLoopAnchors(null, emptyList(), 5_000, 0, 10_000, LoopSearchMode.FAST)).isEmpty()
    }

    @Test fun heatAndRepeatedChorusesUseVideoTimeline() {
        val lyrics = listOf(
            BestPartLyric(8_000, "verse"), BestPartLyric(25_000, "chorus words"),
            BestPartLyric(50_000, "bridge"), BestPartLyric(90_000, "chorus words")
        )
        val heat = Heatmap(1000, List(180) { if (it in 115..125) 1f else .1f })
        val result = chooseLoopAnchors(heat, lyrics, 180_000, 4_000, 10_000, LoopSearchMode.CINEMATIC)
        assertThat(result.first().startMs).isAtLeast(100_000L)
        assertThat(result.map { it.startMs }).contains(28_750L)
        assertThat(result.map { it.startMs }).contains(93_750L)
    }

    @Test fun matchingFramesWinAndDisabledOptimizationRetainsDuration() {
        val a = floatArrayOf(10f, 70f, 200f, 100f)
        val b = floatArrayOf(200f, 100f, 10f, 70f)
        assertThat(loopFrameSimilarity(a, a)).isWithin(.001f).of(1f)
        assertThat(loopFrameSimilarity(a, b)).isLessThan(.7f)
        val starts = listOf(LoopBoundaryFrame(0, a), LoopBoundaryFrame(200, b))
        val ends = listOf(LoopBoundaryFrame(9_999, b), LoopBoundaryFrame(9_799, a))
        val optimized = chooseLoopBoundary(starts, ends, 10_000, true)
        assertThat(optimized.similarity).isWithin(.001f).of(1f)
        assertThat(optimized.durationMs).isEqualTo(9_800L)
        assertThat(chooseLoopBoundary(starts, ends, 10_000, false).durationMs).isEqualTo(10_000L)
    }

    @Test fun aSteadyClearLandscapeCanBeatAPopularButBadShot() {
        val landscape = LoopVisualMetrics(.85f, .9f, .75f, .85f, .95f, 1f, 0f)
        val bad = LoopVisualMetrics(.8f, .55f, .3f, .4f, .2f, .6f, .5f)
        assertThat(landscape.rank(.35f)).isGreaterThan(bad.rank(1f))
        assertThat(landscape.rank(.35f)).isAtMost(1f)
    }

    @Test fun preferencesMigrateAndDecisionCacheIgnoresQualityButNotMode() {
        val old = "SMART|1080|1.0|0.0|0.0|0.45|true|10|AUTO|ARTWORK"
        val migrated = LoopVideoSettings.decode(old)
        assertThat(migrated.quality).isEqualTo(1080)
        assertThat(migrated.searchMode).isEqualTo(LoopSearchMode.BALANCED)
        assertThat(migrated.seamless).isTrue()
        val custom = migrated.copy(searchMode = LoopSearchMode.CINEMATIC, seamless = false)
        assertThat(LoopVideoSettings.decode(custom.encode())).isEqualTo(custom)
        val a = custom.fetchOptions
        val b = a.copy(quality = 720)
        assertThat(a.analysisKey("song","video")).isEqualTo(b.analysisKey("song","video"))
        assertThat(a.cacheKey("song")).isNotEqualTo(b.cacheKey("song"))
        assertThat(a.analysisKey("song","video")).isNotEqualTo(a.copy(seamless = true).analysisKey("song","video"))
    }
}
