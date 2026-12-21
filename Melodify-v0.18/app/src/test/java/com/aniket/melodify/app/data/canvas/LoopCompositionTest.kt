package com.aniket.melodify.app.data.canvas

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.abs

class LoopCompositionTest {
    @Test fun persistentBarsAreRemovedButDarkSceneAloneIsNotEnough() {
        val bars = LoopRegion(0f,.12f,1f,.88f)
        val active = stableContentBounds(List(10) { bars })
        assertThat(active.top).isGreaterThan(.1f)
        assertThat(active.bottom).isLessThan(.9f)
        assertThat(stableContentBounds(listOf(bars,LoopRegion(),LoopRegion()))).isEqualTo(LoopRegion())
        val t = calculateLoopTransform(1080f,2400f,16f/9,LoopVideoSettings(),content=active)!!
        assertThat(t.translateY+2400*t.scaleY*active.top).isAtMost(.001f)
        assertThat(t.translateY+2400*t.scaleY*active.bottom).isAtLeast(2399.99f)
    }

    @Test fun widePairKeepsPrimaryAndFillsViewportWhileClosePairRemainsWhole() {
        val tracker = LoopSubjectTracker()
        val left = LoopRegion(.15f,.2f,.31f,.55f)
        val right = LoopRegion(.68f,.2f,.84f,.55f)
        val dancer = LoopRegion(.45f,.3f,.51f,.42f)
        val group = tracker.update(listOf(LoopSubject(left,1f),LoopSubject(dancer,1f),LoopSubject(right,1f)),false)!!
        assertThat(group).isEqualTo(left.union(right))
        val lead = requireNotNull(tracker.primary)
        assertThat(lead == left || lead == right).isTrue()
        for (h in listOf(1920f,2400f,2600f)) {
            val t = calculateLoopTransform(1080f,h,16f/9,LoopVideoSettings(),lead.center,
                subject=group,allProtected=listOf(group),primary=lead,allPrimary=listOf(lead))!!
            assertThat(t.scaleY).isAtLeast(1f)
            assertThat(t.translateY).isAtMost(.001f)
            assertThat(t.translateY+h*t.scaleY).isAtLeast(h-.001f)
            assertThat(t.translateX+1080*t.scaleX*lead.left).isAtLeast(-.01f)
            assertThat(t.translateX+1080*t.scaleX*lead.right).isAtMost(1080.01f)
        }
        // A small enough pair is still protected together in full-screen mode.
        val close = LoopRegion(.37f,.2f,.59f,.55f)
        val t = calculateLoopTransform(1080f,1920f,16f/9,LoopVideoSettings(),close.center,
            subject=close,allProtected=listOf(close))!!
        assertThat(t.scaleY).isAtLeast(1f)
        assertThat(t.translateX+1080*t.scaleX*close.left).isAtLeast(-.01f)
        assertThat(t.translateX+1080*t.scaleX*close.right).isAtMost(1080.01f)
    }

    @Test fun pixelBudgetStopsExtraZoomOnLowResolutionButAllowsNative4k() {
        val settings = LoopVideoSettings(zoom=2f)
        fun scale(w:Float,h:Float) = calculateLoopTransform(1080f,1920f,16f/9,settings,sourceWidth=w,sourceHeight=h)!!.scaleX
        assertThat(scale(1280f,720f)).isWithin(.001f).of(256f/81f)
        assertThat(scale(3840f,2160f)).isGreaterThan(scale(1280f,720f))
    }

    @Test fun loopUsesEasedInterpolationAndStableBoundary() {
        val samples = smoothLoopFocus(listOf(LoopFocusSample(0,LoopFocus(.3f,.5f)),
            LoopFocusSample(1000,LoopFocus(.7f,.5f)),LoopFocusSample(2000,LoopFocus(.4f,.5f))),2000)
        val plan = LoopFramingPlan(2000,samples)
        assertThat(plan.focusAt(0)).isEqualTo(plan.focusAt(2000))
        assertThat(abs(plan.focusAt(10).x-plan.focusAt(0).x)).isLessThan(.001f)
    }
}
