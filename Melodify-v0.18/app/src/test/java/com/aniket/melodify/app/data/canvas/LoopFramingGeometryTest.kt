package com.aniket.melodify.app.data.canvas

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.abs

class LoopFramingGeometryTest {
    @Test fun facesStayInsideTallScreensWithoutStretchOrZoomPumping() {
        val near = LoopRegion(.48f,.2f,.89f,.78f)
        val pair = LoopRegion(.11f,.15f,.94f,.66f)
        val small = LoopRegion(.4f,.2f,.5f,.45f)
        val plan = LoopFramingPlan(3000, listOf(
            LoopFocusSample(0,near.center,faces=near),LoopFocusSample(900,pair.center,faces=pair),
            LoopFocusSample(1800,small.center,shotCut=true,faces=small)))
        for (height in listOf(1920f,2400f,2520f)) {
            val settings = LoopVideoSettings(zoom=1.6f)
            val t = plan.transformAt(900,1080f,height,16f/9,settings)!!
            assertThat(t.scaleY).isLessThan(1f)
            assertThat(t.scaleY).isEqualTo(plan.transformAt(0,1080f,height,16f/9,settings)!!.scaleY)
            assertThat(abs(1080*t.scaleX/(height*t.scaleY)-16f/9)).isLessThan(.0001f)
            assertThat(t.translateX+1080*t.scaleX*pair.left).isAtLeast(0f)
            assertThat(t.translateX+1080*t.scaleX*pair.right).isAtMost(1080f)
            assertThat(plan.transformAt(1800,1080f,height,16f/9,settings)!!.scaleY).isAtLeast(1f)
            assertThat(plan.transformAt(900,1080f,height,16f/9,settings.copy(framing=LoopFramingMode.FILL))!!.scaleY).isAtLeast(1f)
        }
    }

    @Test fun defaultQualityAndSettingsRoundTrip() {
        assertThat(LoopVideoSettings().quality).isEqualTo(720)
        val chosen = LoopVideoSettings(LoopFramingMode.MANUAL, 1080, 1.4f, -.3f, .4f, .6f,
            false, 20, LoopVideoSource.MUSIC_VIDEO_FIRST, LoopVideoFallback.FIT)
        assertThat(LoopVideoSettings.decode(chosen.encode())).isEqualTo(chosen)
        assertThat(LoopVideoSettings.decode("broken").quality).isEqualTo(720)
        assertThat(chosen.copy(quality = 2160, zoom = Float.NaN, durationSeconds = 99).normalized().quality).isEqualTo(2160)
        assertThat(chosen.copy(zoom = 2f, horizontal = 1f).fetchOptions).isEqualTo(chosen.fetchOptions)
        assertThat(LoopFetchOptions(720).cacheKey("song")).isNotEqualTo(LoopFetchOptions(1080).cacheKey("song"))
        assertThat(LoopFetchOptions(1080, 10).cacheKey("song")).isNotEqualTo(LoopFetchOptions(1080, 20).cacheKey("song"))
    }
    @Test fun fillUsesAspectPreservingCoverAndNeverExposesEdges() {
        for (video in listOf(16f/9, 9f/16, 1f, .3f, 2.4f)) {
            for (viewport in listOf(480f to 1066f, 1080f to 1920f, 1200f to 800f)) {
                val (w, h) = viewport
                val transform = calculateLoopTransform(w, h, video, LoopVideoSettings(), LoopFocus(.9f, .1f))!!
                assertThat(transform.scaleX).isAtLeast(1f)
                assertThat(transform.scaleY).isAtLeast(1f)
                assertThat(transform.translateX).isAtLeast(-w * (transform.scaleX - 1f))
                assertThat(transform.translateX).isAtMost(0f)
                assertThat(transform.translateY).isAtLeast(-h * (transform.scaleY - 1f))
                assertThat(transform.translateY).isAtMost(0f)
                assertThat(abs(w * transform.scaleX / (h * transform.scaleY) - video)).isLessThan(.0001f)
            }
        }
    }
    @Test fun originalFitKeepsWholeVideoAndIgnoresZoom() {
        val result = calculateLoopTransform(480f, 1066f, 16f/9,
            LoopVideoSettings(framing = LoopFramingMode.ORIGINAL, zoom = 2f))!!
        assertThat(result.scaleX).isEqualTo(1f)
        assertThat(result.scaleY).isLessThan(1f)
        assertThat(result.translateY).isGreaterThan(0f)
    }
    @Test fun manualPanMovesOnlyWithinCropOverflow() {
        val settings = LoopVideoSettings(framing = LoopFramingMode.MANUAL, zoom = 1.5f, horizontal = -1f, vertical = -1f)
        val left = calculateLoopTransform(480f, 1066f, 16f/9, settings)!!
        val right = calculateLoopTransform(480f, 1066f, 16f/9, settings.copy(horizontal = 1f, vertical = 1f))!!
        assertThat(left.translateX).isEqualTo(-0f)
        assertThat(right.translateX).isEqualTo(-480f * (right.scaleX - 1f))
        assertThat(right.translateY).isEqualTo(-1066f * (right.scaleY - 1f))
    }
    @Test fun focusPathInterpolatesAndReturnsToBeginning() {
        val path = smoothLoopFocus(listOf(LoopFocusSample(0, LoopFocus(.2f, .5f)),
            LoopFocusSample(500, LoopFocus(.9f, .5f))), 1000)
        val plan = LoopFramingPlan(1000, path)
        assertThat(plan.focusAt(250).x).isGreaterThan(.2f)
        assertThat(plan.focusAt(500).x).isLessThan(.35f)
        assertThat(plan.focusAt(1000)).isEqualTo(plan.focusAt(0))
        assertThat(calculateLoopTransform(0f, 100f, 1f, LoopVideoSettings())).isNull()
    }
}
