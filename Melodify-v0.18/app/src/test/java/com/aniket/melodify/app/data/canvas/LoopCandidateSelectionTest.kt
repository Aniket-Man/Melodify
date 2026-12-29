package com.aniket.melodify.app.data.canvas

import com.aniket.melodify.app.data.hybrid.bestpart.BestPartLyric
import com.aniket.melodify.app.data.hybrid.bestpart.Heatmap
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LoopCandidateSelectionTest {
    @Test fun missingPreviewsStillGiveTwoBoundedSourceChecks() {
        val options = LoopFetchOptions(durationSeconds = 8)
        val attempts = directLoopCandidates(null, emptyList(), 180000, 0, options, emptyList())
        assertThat(attempts.map { it.startMs }.distinct()).hasSize(2)
        assertThat(attempts.all { !it.aiRanked && it.score == 0f && it.startMs in 0..172000L && it.durationMs == 8000L }).isTrue()
        assertThat(directLoopCandidates(null, emptyList(), 5000, 0, options, emptyList())).isEmpty()
    }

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

    @Test fun verifiedAiEvidenceCanChangeTheWinningSegment() {
        val body = LoopRegion(.35f,.10f,.65f,.90f)
        val face = LoopRegion(.45f,.12f,.55f,.30f)
        val good = LoopAiEvidence(16f/9f,false)
        val weak = LoopAiEvidence(16f/9f,false)
        repeat(10) { i ->
            good.observe(LoopSubject(body,.95f,face),1,false,LoopRegion())
            weak.observe(if (i % 2 == 0) LoopSubject(body,.45f) else null,i,false,LoopRegion())
        }
        val original = LoopVisualMetrics(.75f,.8f,.7f,.8f,.8f,1f,0f)
        val slightlyBetterClassical = original.copy(composition=.85f)
        assertThat(slightlyBetterClassical.rank(.8f)).isGreaterThan(original.rank(.8f))
        assertThat(original.copy(aiEvidence=good.score()).rank(.8f))
            .isGreaterThan(slightlyBetterClassical.copy(aiEvidence=weak.score()).rank(.8f))
        assertThat(original.copy(aiEvidence=good.score(),seam=.05f,visibleRatio=.5f).rank(1f))
            .isLessThan(original.rank(.8f))
    }

    @Test fun noPeopleAreNeutralAndShotsDoNotCountAsLeadSwitches() {
        val none = LoopAiEvidence(16f/9f,false)
        repeat(10) { none.observe(null,null,false,LoopRegion()) }
        assertThat(none.score()).isNull()
        val subject = LoopSubject(LoopRegion(.35f,.1f,.65f,.9f),.9f,LoopRegion(.45f,.12f,.55f,.3f))
        val cuts = LoopAiEvidence(16f/9f,false)
        val switches = LoopAiEvidence(16f/9f,false)
        repeat(8) { i ->
            cuts.observe(subject,i,true,LoopRegion())
            switches.observe(subject,i,false,LoopRegion())
        }
        assertThat(cuts.score()!!).isGreaterThan(switches.score()!!)
    }

    @Test fun poseAndFaceFitContributeToEvidence() {
        val body = LoopRegion(.15f,.1f,.85f,.9f)
        val face = LoopRegion(.45f,.12f,.55f,.3f)
        val pose = LoopRegion(.2f,.15f,.8f,.85f)
        val advanced = LoopAiEvidence(16f/9f,true)
        val hybrid = LoopAiEvidence(16f/9f,false)
        val wide = LoopAiEvidence(16f/9f,true)
        repeat(6) {
            advanced.observe(LoopSubject(body,.9f,face,pose),1,false,LoopRegion())
            hybrid.observe(LoopSubject(body,.9f,face,pose),1,false,LoopRegion())
            wide.observe(LoopSubject(body,.9f,null,pose),1,false,LoopRegion())
        }
        assertThat(advanced.score()!!).isGreaterThan(hybrid.score()!!)
        assertThat(advanced.score()!!).isGreaterThan(wide.score()!!)
    }

    @Test fun fullyComparedAiFinalistsCanReplaceCoarseWinnerButPartialCannot() {
        val coarse = LoopCandidateDecision(10_000, 20_000, .8f)
        val a = LoopCandidateDecision(10_000, 20_000, .72f, true)
        val b = LoopCandidateDecision(50_000, 20_000, .88f, true)
        assertThat(selectRankedLoop(coarse,listOf(a,b),2,2,true)).isEqualTo(b)
        assertThat(selectRankedLoop(coarse,listOf(b),1,2,true)).isEqualTo(coarse)
        assertThat(selectRankedLoop(coarse,emptyList(),0,2,true)).isEqualTo(coarse)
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

    @Test fun fixedBoundaryRequiresMeasuredInwardMotion() {
        val a = FloatArray(64) { 80f }
        val n = FloatArray(64) { 160f }
        val h = FloatArray(48) { 1f/48 }
        val first = LoopBoundaryFrame(0L,a,histogram=h,portrait=a)
        val last = LoopBoundaryFrame(9_999L,a,histogram=h,portrait=a)
        val unknown = chooseLoopBoundary(listOf(first),listOf(last),10_000L,false)
        assertThat(unknown.motionMeasured).isFalse()
        val good = chooseLoopBoundary(listOf(first.copy(neighbor=n,portraitNeighbor=n)),
            listOf(last.copy(neighbor=FloatArray(64){0f},portraitNeighbor=FloatArray(64){0f})),10_000L,false)
        val reversed = chooseLoopBoundary(listOf(first.copy(neighbor=n,portraitNeighbor=n)),
            listOf(last.copy(neighbor=n,portraitNeighbor=n)),10_000L,false)
        assertThat(good.motionMeasured).isTrue()
        assertThat(reversed.motionMeasured).isTrue()
        assertThat(good.similarity).isGreaterThan(reversed.similarity)
        assertThat(unknown.similarity).isLessThan(good.similarity)
    }
    @Test fun semanticEvidenceBreaksNearTiesButIsNeutralWhenIncomplete() {
        val first=LoopCandidateDecision(0,6000,.70f,true)
        val second=LoopCandidateDecision(8000,6000,.69f,true)
        val baseline=listOf(first,second)
        assertThat(applyLoopSemanticScores(baseline,mapOf(8000L to 1f))).isEqualTo(baseline)
        val ranked=applyLoopSemanticScores(baseline,mapOf(0L to -.5f,8000L to .8f))
        assertThat(ranked.maxBy { it.score }.startMs).isEqualTo(8000L)
        val clearWinner=first.copy(score=.90f)
        assertThat(applyLoopSemanticScores(listOf(clearWinner,second),mapOf(0L to -1f,8000L to 1f))
            .maxBy { it.score }.startMs).isEqualTo(0L)
        assertThat(loopSemanticContrast(listOf(.2f,.21f,.3f),listOf(.15f,.2f))).isGreaterThan(0f)
        assertThat(loopSemanticContrast(listOf(.2f),listOf(.21f))).isEqualTo(0f)
        assertThat(needsLoopSemanticComparison(baseline)).isTrue()
        assertThat(needsLoopSemanticComparison(listOf(clearWinner,second))).isFalse()
        assertThat(needsLoopSemanticComparison(listOf(clearWinner,second,second.copy(startMs=16000,score=.68f)))).isTrue()
    }
}
