package com.aniket.melodify.app.data.canvas

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.abs

class HybridLoopCompositionTest {
    @Test fun heldOccludedTrackIsNotFreshAiEvidence() {
        val tracker = LoopSubjectTracker()
        val body = LoopRegion(.35f,.1f,.65f,.9f)
        val face = LoopRegion(.45f,.12f,.55f,.3f)
        val observation = LoopSubject(body,.9f,face)
        tracker.update(listOf(observation),false,0)
        assertThat(tracker.observedLead).isEqualTo(observation)
        val id = tracker.selectedTrackId
        tracker.update(emptyList(),false,250)
        assertThat(tracker.primary).isNotNull()
        assertThat(tracker.selectedTrackId).isEqualTo(id)
        assertThat(tracker.observedLead).isNull()
    }

    @Test fun faceProtectedRatherThanWideBodyWithFastBackgroundDancer() {
        val tracker=LoopSubjectTracker()
        val lead=LoopRegion(.10f,.12f,.54f,.94f)
        val face=LoopRegion(.26f,.16f,.39f,.34f)
        val dancer=LoopRegion(.62f,.25f,.83f,.69f)
        repeat(5) { i ->
            val x=i*.006f
            tracker.update(listOf(LoopSubject(lead.shift(x,0f),.91f,face.shift(x,0f)),
                LoopSubject(dancer.shift(-x,0f),.99f)),false,i*250L)
        }
        val chosen=face.shift(.024f,0f)
        assertThat(tracker.primary).isEqualTo(chosen)
        val transform=calculateLoopTransform(1080f,2400f,16f/9f,LoopVideoSettings(),
            tracker.focus!!,primary=chosen,sourceWidth=1920f,sourceHeight=1080f)!!
        assertThat(transform.translateX+1080*transform.scaleX*chosen.left).isAtLeast(-.01f)
        assertThat(transform.translateX+1080*transform.scaleX*chosen.right).isAtMost(1080.01f)
        assertThat(transform.scaleY).isAtLeast(1f)
    }

    @Test fun weakObservationRetainsTrackAndCutDiscardsOldPerformer() {
        val tracker=LoopSubjectTracker()
        val left=LoopRegion(.10f,.2f,.30f,.6f)
        val right=LoopRegion(.60f,.1f,.95f,.9f)
        tracker.update(listOf(LoopSubject(left,.9f)),false,0)
        val moved=left.shift(.02f,0f)
        tracker.update(listOf(LoopSubject(moved,.25f),LoopSubject(right,.9f)),false,200)
        assertThat(tracker.primary).isEqualTo(moved)
        tracker.update(listOf(LoopSubject(right,.9f)),true,400)
        assertThat(tracker.primary).isEqualTo(right)
    }

    @Test fun detectionFlickerDoesNotInstantlySwitchLead() {
        val tracker=LoopSubjectTracker()
        val a=LoopRegion(.1f,.15f,.4f,.85f)
        val b=LoopRegion(.50f,.05f,.98f,.95f)
        repeat(5) { i -> tracker.update(listOf(LoopSubject(a,.9f)),false,i*250L) }
        tracker.update(listOf(LoopSubject(a,.8f),LoopSubject(b,.99f)),false,1500)
        assertThat(tracker.primary).isEqualTo(a)
        tracker.update(listOf(LoopSubject(a,.9f)),false,1750)
        assertThat(tracker.primary).isEqualTo(a)
    }

    @Test fun hardCutNeverPansAcrossUnrelatedFaces() {
        val a=LoopRegion(.05f,.1f,.16f,.3f)
        val b=LoopRegion(.75f,.1f,.88f,.3f)
        val samples=smoothLoopFocus(listOf(
            LoopFocusSample(0,a.center,a,a), LoopFocusSample(500,a.center,a,a),
            LoopFocusSample(1000,b.center,b,b,true), LoopFocusSample(1500,b.center,b,b)),2000)
        val plan=LoopFramingPlan(2000,samples)
        assertThat(plan.focusAt(999)).isEqualTo(a.center)
        assertThat(plan.focusAt(1000)).isEqualTo(b.center)
        assertThat(plan.primaryAt(999)).isEqualTo(a)
        assertThat(plan.primaryAt(1000)).isEqualTo(b)
        assertThat(plan.primaryWindows.all { it.width<.2f }).isTrue()
        assertThat(plan.focusAt(2000)).isEqualTo(a.center)
    }

    @Test fun smallSubjectJitterUsesAStationaryCamera() {
        val samples=(0..10).map { i ->
            LoopFocusSample(i*150L,LoopFocus(.45f+if(i%2==0) .01f else -.01f,.5f))
        }
        val plan=LoopFramingPlan(1800,smoothLoopFocus(samples,1800))
        assertThat(plan.samples.map { it.focus }.distinct()).hasSize(1)
    }

    @Test fun distantClosingFaceDoesNotCauseArtificialReturnPan() {
        val a=LoopRegion(.08f,.2f,.20f,.4f)
        val b=LoopRegion(.70f,.2f,.82f,.4f)
        val samples=(0..9).map { i ->
            val r=a.blend(b,i/9f)
            LoopFocusSample(i*1000L,r.center,r,r)
        }
        val plan=LoopFramingPlan(10_000,smoothLoopFocus(samples,10_000))
        assertThat(plan.samples.last().shotCut).isTrue()
        assertThat(plan.primaryAt(9_999)).isEqualTo(b)
        assertThat(plan.focusAt(9_999).x).isGreaterThan(.45f)
    }

    @Test fun nearbyFacesStillFitWhenAnotherShotContainsWideGroup() {
        val close=LoopRegion(.31f,.20f,.54f,.45f)
        val wide=LoopRegion(.05f,.10f,.92f,.55f)
        val primary=LoopRegion(.32f,.20f,.40f,.45f)
        val t=calculateLoopTransform(1080f,1920f,16f/9f,LoopVideoSettings(zoom=2f),
            LoopFocus(.1f,.5f),subject=close,sourceWidth=3840f,sourceHeight=2160f,
            allProtected=listOf(wide,close),primary=primary,allPrimary=listOf(primary))!!
        assertThat(t.translateX+1080*t.scaleX*close.left).isAtLeast(-.01f)
        assertThat(t.translateX+1080*t.scaleX*close.right).isAtMost(1080.01f)
        assertThat(t.scaleY).isAtLeast(1f)
        assertThat(abs(t.scaleX-16f/9f*1920f/1080f)).isLessThan(.001f)
    }

    @Test fun occlusionExpiryUsesLastObservationNotPredictionCount() {
        val a=LoopRegion(.1f,.15f,.4f,.85f)
        fun retained(step:Long): LoopSubjectTracker {
            val tracker=LoopSubjectTracker()
            tracker.update(listOf(LoopSubject(a,.9f)),false,0)
            for (t in step..1500L step step) tracker.update(emptyList(),false,t)
            assertThat(tracker.primary).isNotNull()
            assertThat(tracker.observedLead).isNull()
            tracker.update(emptyList(),false,1700)
            assertThat(tracker.primary).isNull()
            return tracker
        }
        retained(100L)
        retained(500L)
    }

    @Test fun greaterChallengerMustPersistInElapsedTime() {
        val a=LoopRegion(.1f,.25f,.27f,.65f)
        val b=LoopRegion(.5f,.05f,.98f,.95f)
        val tracker=LoopSubjectTracker()
        tracker.update(listOf(LoopSubject(a,.9f)),false,0)
        for (t in 100L..500L step 100L) {
            tracker.update(listOf(LoopSubject(a,.9f),LoopSubject(b,.99f)),false,t)
            assertThat(tracker.primary).isEqualTo(a)
        }
        tracker.update(listOf(LoopSubject(a,.9f),LoopSubject(b,.99f)),false,600L)
        assertThat(tracker.primary).isEqualTo(b)
    }
}
