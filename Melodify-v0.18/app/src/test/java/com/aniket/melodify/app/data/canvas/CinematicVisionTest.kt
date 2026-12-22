package com.aniket.melodify.app.data.canvas

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CinematicVisionTest {
    private fun rgb(v: Int) = (255 shl 24) or (v shl 16) or (v shl 8) or v
    private fun frame(w: Int = 64, h: Int = 40, pixel: (Int,Int)->Int) =
        VisionFrame(w,h,IntArray(w*h) { pixel(it%w,it/w) })

    @Test fun structuralSimilarityPenalizesReversedPatternAndBrightness() {
        val a = FloatArray(256) { if (it%2==0) 30f else 200f }
        val opposite = FloatArray(256) { 230f-a[it] }
        val darker = FloatArray(256) { a[it]*.4f }
        assertThat(structuralSimilarity(a,a)).isWithin(.001f).of(1f)
        assertThat(structuralSimilarity(a,opposite)).isLessThan(.1f)
        assertThat(structuralSimilarity(a,darker)).isLessThan(.8f)
    }
    @Test fun letterboxAndEmptyFrameAreNotMistakenForContent() {
        val bars = frame { x,y -> rgb(if (y<5 || y>=35) 0 else if ((x+y)%2==0) 90 else 190) }
        val bound = contentBounds(bars)
        assertThat(bound.top).isEqualTo(5)
        assertThat(bound.bottom).isEqualTo(35)
        assertThat(measureVision(bars,null,LoopFocus()).visible).isTrue()
        assertThat(measureVision(frame { _,_ -> rgb(0) },null,LoopFocus()).visible).isFalse()
    }
    @Test fun compressedBlackBarsAndAdaptiveCuts() {
        val bars = frame { x,y -> rgb(if (y<5 || y>=35) 22 else if ((x+y)%2==0) 90 else 190) }
        assertThat(contentBounds(bars).top).isEqualTo(5)
        assertThat(contentBounds(bars).bottom).isEqualTo(35)
        val lowLight = frame { x,y -> rgb(if ((x+y)%2==0) 14 else 32) }
        assertThat(contentBounds(lowLight)).isEqualTo(VisionBounds(0,0,64,40))
        assertThat(loopShotCut(listOf(.08f,.10f,.09f), .45f)).isTrue()
        assertThat(loopShotCut(listOf(.28f,.34f,.32f,.35f), .45f)).isFalse()
        assertThat(loopShotCut(emptyList(), .75f)).isTrue()
    }

    @Test fun saliencyPrefersRightHandSubjectWithoutFaceDetector() {
        val image = frame { x,y -> rgb(if (x in 43..58 && y in 10..29) if ((x+y)%2==0) 235 else 60 else 90) }
        val v = measureVision(image,null,LoopFocus())
        assertThat(v.focus.x).isGreaterThan(.6f)
        assertThat(v.crop).isGreaterThan(.6f)
    }
    @Test fun adaptiveCutAndVelocityDiscriminateJumpsAndReversedMotion() {
        assertThat(adaptiveCuts(listOf(.06f,.07f,.84f,.08f,.06f))).isEqualTo(1)
        val f = FloatArray(64) { 80f }
        val next = FloatArray(64) { 120f }
        val prior = FloatArray(64) { 40f }
        assertThat(seamVelocity(f,next,prior,f)).isWithin(.001f).of(1f)
        assertThat(seamVelocity(f,next,next,f)).isLessThan(.2f)
    }
    @Test fun missingMotionDoesNotEarnPositiveScoreAndCadenceIsNormalized() {
        val a = FloatArray(64) { 80f }
        val next = FloatArray(64) { 100f }
        val previous = FloatArray(64) { 40f }
        assertThat(seamVelocity(a,null,previous,a)).isEqualTo(0f)
        assertThat(seamVelocity(a,next,previous,a,100L,200L)).isWithin(.001f).of(1f)
        assertThat(seamVelocity(a,next,next,a,100L,100L)).isLessThan(.3f)
        val (starts,ends) = loopBoundaryTimes(10_000L,false,true)
        assertThat(starts).containsExactly(0L)
        assertThat(ends).containsExactly(9_999L)
        assertThat(inwardLoopNeighbor(starts.single(),10_000L,true)).isEqualTo(100L)
        assertThat(inwardLoopNeighbor(ends.single(),10_000L,false)).isEqualTo(9_899L)
    }

    @Test fun colorHistogramDetectsDifferentPalettes() {
        val a = measureVision(frame { x,y -> if ((x+y)%2==0) 0xffff0000.toInt() else 0xffaa0000.toInt() },null,LoopFocus())
        val b = measureVision(frame { x,y -> if ((x+y)%2==0) 0xff00ff00.toInt() else 0xff00aa00.toInt() },null,LoopFocus())
        assertThat(histogramDistance(a.histogram,b.histogram)).isGreaterThan(.5f)
    }
    @Test fun localBeatHintNeverExtrapolatesOrMovesTooFar() {
        val hint = LoopBeatHint(1000,10000,500.0,1000.0)
        assertThat(hint.nearest(1120)).isEqualTo(1000L)
        assertThat(hint.nearest(1250)).isNull()
        assertThat(hint.nearest(12000)).isNull()
        assertThat(hint.score(1500)).isEqualTo(1f)
    }
    @Test fun seamBlendRejectsHardCutsAndIdenticalFrames() {
        val a = IntArray(64) { rgb(100) }
        assertThat(seamBlendPixels(a,a)).isNull()
        assertThat(seamBlendPixels(a,IntArray(64) { rgb(220) })).isNull()
        val b = IntArray(64) { if (it<32) rgb(135) else rgb(100) }
        val blend = requireNotNull(seamBlendPixels(a,b))
        assertThat(blend[0] ushr 24).isGreaterThan(0)
        assertThat(blend[63] ushr 24).isEqualTo(0)
    }
    @Test fun versionDefaultsToHdAndKeepsPreviousSettings() {
        assertThat(LoopVideoSettings().quality).isEqualTo(720)
        assertThat(LoopVideoSettings().durationSeconds).isEqualTo(20)
        val previous = LoopVideoSettings.decode("SMART|1080|1.0|0.0|0.0|0.45|true|10|AUTO|ARTWORK|BALANCED|true")
        assertThat(previous.durationSeconds).isEqualTo(10)
        assertThat(previous.quality).isEqualTo(1080)
    }
    @Test fun nanoDetDistributionIsStableAndNmsKeepsDistinctPeople() {
        val uniform = java.nio.FloatBuffer.wrap(FloatArray(8))
        assertThat(loopNanoDetDistance(uniform,0)).isWithin(.0001f).of(3.5f)
        val peak = java.nio.FloatBuffer.wrap(FloatArray(8) { if(it==5) 1000f else -1000f })
        assertThat(loopNanoDetDistance(peak,0)).isWithin(.0001f).of(5f)
        val a = LoopPersonBox(LoopRegion(.1f,.1f,.35f,.9f),.9f)
        val duplicate = LoopPersonBox(LoopRegion(.11f,.1f,.36f,.9f),.7f)
        val b = LoopPersonBox(LoopRegion(.6f,.12f,.9f,.87f),.8f)
        assertThat(suppressNanoDetPeople(listOf(duplicate,b,a))).containsExactly(a,b).inOrder()
    }
}
