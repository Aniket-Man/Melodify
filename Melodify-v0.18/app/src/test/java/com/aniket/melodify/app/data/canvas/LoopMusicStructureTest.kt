package com.aniket.melodify.app.data.canvas

import com.aniket.melodify.app.playback.automix.analysis.TrackAnalyzer
import com.google.common.truth.Truth.assertThat
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Test

class LoopMusicStructureTest {
    @Test fun repeatedNonOverlappingMusicalSectionsGenerateDiverseAnchors() {
        val notes = listOf(0,2,4,5,7,9,11,7,5,4,2,0)
        val frames = (0 until 72).map { i ->
            val note = when (i) {
                in 12..23 -> notes[i-12]
                in 48..59 -> notes[i-48]
                else -> if (i<36) 1 else 8
            }
            LoopMusicFrame(i*500L,FloatArray(12) { if(it==note) 1f else 0f },.5f)
        }
        val hints = repeatedMusicHints(frames,6_000)
        assertThat(hints.any { it.timeMs in 5_000L..7_000L }).isTrue()
        assertThat(hints.any { it.timeMs in 23_000L..25_000L }).isTrue()
        assertThat(hints.sortedBy { it.timeMs }.zipWithNext().all { (a,b) -> b.timeMs-a.timeMs>=6_000 }).isTrue()
    }

    @Test fun constantChordsAndSilenceAreNotHookEvidence() {
        for (energy in listOf(0f,.4f)) {
            val frames=(0 until 80).map { LoopMusicFrame(it*500L,FloatArray(12){ if(it==2) 1f else 0f },energy) }
            assertThat(repeatedMusicHints(frames,8_000)).isEmpty()
        }
    }

    @Test fun fftFeaturesUseRealPcmAndPreserveTime() {
        val rate=11_025
        val pcm=FloatArray(rate*3) { i -> (.4*sin(2*PI*440*i/rate)).toFloat() }
        val frames=TrackAnalyzer.loopMusicFrames(pcm,rate,3_000.0) {}
        assertThat(frames.first().timeMs).isEqualTo(3000L)
        assertThat(frames[1].timeMs).isIn(3499L..3500L)
        assertThat(frames.first().chroma.indices.maxByOrNull { frames.first().chroma[it] }).isEqualTo(9)
    }

    @Test fun musicEvidenceCanMoveSelectionBeyondFixedAnchor() {
        val result=chooseLoopAnchors(null,emptyList(),200_000,3_000,10_000,
            LoopSearchMode.BALANCED,listOf(LoopMusicHint(111_000,.95f)))
        assertThat(result.first().startMs).isEqualTo(114_000L)
        val visual=LoopVisualMetrics(.8f,.8f,.8f,.8f,.8f,1f,0f)
        assertThat(visual.rank(.95f)-visual.rank(.35f)).isGreaterThan(.14f)
    }

    @Test fun cropAwareSeamPrefersMatchingVisibleContent() {
        val a=floatArrayOf(12f,50f,180f,230f)
        val b=floatArrayOf(230f,180f,50f,12f)
        val h=floatArrayOf(1f)
        val start=LoopBoundaryFrame(0,a,histogram=h,portrait=a)
        val ends=listOf(LoopBoundaryFrame(9_999,a,histogram=h,portrait=b),
            LoopBoundaryFrame(9_799,a,histogram=h,portrait=a))
        assertThat(chooseLoopBoundary(listOf(start),ends,10_000,true).durationMs).isEqualTo(9_800L)
    }
}
