package com.aniket.melodify.app.ui.player

import android.net.Uri
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aniket.melodify.app.data.canvas.CanvasArtwork
import com.aniket.melodify.app.data.canvas.CanvasSource
import com.aniket.melodify.app.data.canvas.LoopVideoSettings
import com.aniket.melodify.app.data.canvas.LoopFramingMode
import com.aniket.melodify.app.data.canvas.LoopSceneAnalyzer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotNull
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CanvasMotionDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun portraitAlbumMotionRendersWhenLayoutDiffersFromIntendedRevealBounds() =
        render(CanvasSource.APPLE, CanvasContentMode.FIT_PORTRAIT)

    @Test
    fun songLoopRendersUsingSharedPlayer() =
        render(CanvasSource.SPOTIFY, CanvasContentMode.CROP)

    @Test
    fun fullHeightPresenterRevealsOnlyAfterLocalClipDecodes() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val clip = File.createTempFile("song-loop-", ".mp4", instrumentation.targetContext.cacheDir)
        instrumentation.context.assets.open("canvas-motion-fixture.mp4").use { input ->
            clip.outputStream().use { input.copyTo(it) }
        }
        val initiallyTransparent = AtomicBoolean(false)
        val revealed = AtomicBoolean(false)
        try {
            compose.setContent {
                SongLoopBackground(
                    canvas = CanvasArtwork(Uri.fromFile(clip).toString(), source = CanvasSource.SPOTIFY),
                    isPlaying = true,
                    presentationAlpha = { 1f },
                    pausedForTransition = false,
                    modifier = Modifier.size(190.dp, 257.dp),
                    onCoverage = { alpha ->
                        if (alpha == 0f) initiallyTransparent.set(true)
                        if (alpha > .9f) revealed.set(true)
                    },
                )
            }
            compose.waitUntil(timeoutMillis = 20_000L) { initiallyTransparent.get() && revealed.get() }
        } finally { clip.delete() }
    }

    @Test
    fun landscapeMusicLoopRendersInPortraitViewport() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val clip = File.createTempFile("wide-loop-", ".mp4", instrumentation.targetContext.cacheDir)
        instrumentation.context.assets.open("canvas-motion-landscape.mp4").use { input ->
            clip.outputStream().use { input.copyTo(it) }
        }
        val visible = AtomicBoolean(false)
        try {
            compose.setContent {
                SongLoopBackground(
                    canvas = CanvasArtwork(Uri.fromFile(clip).toString(), source = CanvasSource.OFFICIAL_MV),
                    isPlaying = true,
                    presentationAlpha = { 1f },
                    pausedForTransition = false,
                    modifier = Modifier.size(160.dp, 320.dp),
                    settings = LoopVideoSettings(framing = LoopFramingMode.SMART, quality = 1080),
                    onCoverage = { if (it > .95f) visible.set(true) },
                )
            }
            compose.waitUntil(timeoutMillis = 30_000L) { visible.get() }
        } finally { clip.delete() }
    }

    @Test
    fun visiblePreviewRanksAboveBlackAndBoundariesStayInsideTheDownloadedClip() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        suspend fun inspect(asset: String): LoopSceneAnalyzer.Inspection? {
            val clip = File.createTempFile("preview-analysis-", ".mp4", instrumentation.targetContext.cacheDir)
            instrumentation.context.assets.open(asset).use { input ->
                clip.outputStream().use { input.copyTo(it) }
            }
            return try { LoopSceneAnalyzer.inspect(clip, 0, 6_000, true) } finally { clip.delete() }
        }
        val visible = inspect("loop-analysis-visible.mp4")
        val black = inspect("loop-analysis-black.mp4")
        assertNotNull(visible)
        assertNotNull(black)
        val a = requireNotNull(visible)
        val b = requireNotNull(black)
        assertTrue(a.framing.usable)
        assertTrue(!b.framing.usable)
        assertTrue(a.metrics.rank(.5f) > b.metrics.rank(.5f))
        assertTrue(a.boundary.durationMs in 5_200L..6_000L)
        assertTrue(a.boundary.offsetMs + a.boundary.durationMs <= 6_000L)
    }

    @Test fun embeddedLetterboxHasAStableActivePicture() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val clip = File.createTempFile("letterbox-", ".mp4", instrumentation.targetContext.cacheDir)
        instrumentation.context.assets.open("loop-letterbox.mp4").use { input ->
            clip.outputStream().use { input.copyTo(it) }
        }
        try {
            val plan = requireNotNull(LoopSceneAnalyzer.analyze(clip))
            assertTrue(plan.usable)
            assertTrue(plan.content.top > .08f)
            assertTrue(plan.content.bottom < .92f)
            assertTrue(LoopSceneAnalyzer.analyze(clip) == plan)
        } finally { clip.delete(); File(clip.path+".frame-v4").delete() }
    }

    private fun render(source: CanvasSource, mode: CanvasContentMode) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val clip = File.createTempFile("canvas-test", ".mp4", instrumentation.targetContext.cacheDir)
        instrumentation.context.assets.open("canvas-motion-fixture.mp4").use { input ->
            clip.outputStream().use { output -> input.copyTo(output) }
        }
        val rendered = AtomicBoolean(false)
        val visible = AtomicBoolean(false)
        try {
            compose.setContent {
                CanvasArtworkPlayer(
                    canvas = CanvasArtwork(url = Uri.fromFile(clip).toString(), source = source),
                    isPlaying = true,
                    modifier = Modifier.size(190.dp, 257.dp),
                    contentMode = mode,
                    portraitRevealBounds = IntSize(8, 8),
                    onRenderedChanged = { if (it) rendered.set(true) },
                    onCoverChanged = { if (it > 0.9f) visible.set(true) },
                )
            }
            compose.waitUntil(timeoutMillis = 20_000L) { rendered.get() && visible.get() }
        } finally {
            clip.delete()
        }
    }
}
