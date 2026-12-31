package com.aniket.melodify.app.ui.player

import android.net.Uri
import android.graphics.Matrix
import android.graphics.RectF
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.platform.LocalView
import androidx.compose.runtime.SideEffect
import java.util.concurrent.atomic.AtomicReference
import com.aniket.melodify.app.data.canvas.LoopFocusSample
import com.aniket.melodify.app.data.canvas.LoopFramingPlan
import com.aniket.melodify.app.data.canvas.LoopRegion
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.draw.clipToBounds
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout
import com.aniket.melodify.app.data.canvas.BestPartClipStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    @Test fun selectiveMotionPreservesLockedPixels() {
        val bitmap = android.graphics.Bitmap.createBitmap(96, 96, android.graphics.Bitmap.Config.ARGB_8888)
        for (y in 0 until 96) for (x in 0 until 96) {
            bitmap.setPixel(x, y, if ((x / 8 + y / 8) % 2 == 0) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
        }
        if (android.os.Build.VERSION.SDK_INT < 33) return
        val mask = android.graphics.Bitmap.createBitmap(96,96,android.graphics.Bitmap.Config.ARGB_8888)
        for (y in 0 until 96) for (x in 48 until 96) {
            val family = when (y / 32) { 0 -> 51; 1 -> 102; else -> 153 }
            mask.setPixel(x,y,android.graphics.Color.rgb(255,family,128))
        }
        compose.mainClock.autoAdvance = false
        try {
            compose.setContent {
                Box(Modifier.size(160.dp).clipToBounds().testTag("original-cover")) {
                    Image(bitmap.asImageBitmap(), contentDescription = null,
                        modifier = Modifier.fillMaxSize().selectiveCover(true, bitmap, mask, androidx.compose.ui.layout.ContentScale.Fit, androidx.compose.ui.Alignment.Center))
                }
            }
            compose.mainClock.advanceTimeBy(32)
            val first = compose.onNodeWithTag("original-cover").captureToImage().toPixelMap()
            compose.mainClock.advanceTimeBy(4_000)
            val middle = compose.onNodeWithTag("original-cover").captureToImage().toPixelMap()
            val changed = IntArray(3)
            for (y in 0 until first.height step 4) for (x in 0 until first.width step 4) {
                if (x < first.width / 2 - 4) assertEquals(first[x,y], middle[x,y])
                else if (first[x, y] != middle[x, y]) changed[(y * 3 / first.height).coerceAtMost(2)]++
            }
            assertTrue("Each semantic animation family must visibly move", changed.all { it > 10 })
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun driftAtmosphereAndLightRespectProtectedRegions() {
        val bitmap = android.graphics.Bitmap.createBitmap(96, 96, android.graphics.Bitmap.Config.ARGB_8888)
        for (y in 0 until 96) for (x in 0 until 96) {
            bitmap.setPixel(x, y, if ((x / 8 + y / 8) % 2 == 0) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
        }
        if (android.os.Build.VERSION.SDK_INT < 33) return
        val mask = android.graphics.Bitmap.createBitmap(96,96,android.graphics.Bitmap.Config.ARGB_8888)
        for (y in 0 until 96) for (x in 48 until 96) {
            val family = if (y < 48) 204 else 255
            mask.setPixel(x,y,android.graphics.Color.rgb(255,family,128))
        }
        compose.mainClock.autoAdvance = false
        try {
            compose.setContent {
                Box(Modifier.size(160.dp).clipToBounds().testTag("original-cover")) {
                    Image(bitmap.asImageBitmap(), contentDescription = null,
                        modifier = Modifier.fillMaxSize().selectiveCover(true, bitmap, mask, androidx.compose.ui.layout.ContentScale.Fit, androidx.compose.ui.Alignment.Center))
                }
            }
            compose.mainClock.advanceTimeBy(32)
            val first = compose.onNodeWithTag("original-cover").captureToImage().toPixelMap()
            compose.mainClock.advanceTimeBy(2_400)
            val middle = compose.onNodeWithTag("original-cover").captureToImage().toPixelMap()
            val changed = IntArray(2)
            for (y in 0 until first.height step 4) for (x in 0 until first.width step 4) {
                if (x < first.width / 2 - 4) assertEquals(first[x,y], middle[x,y])
                else if (first[x, y] != middle[x, y]) changed[(y * 2 / first.height).coerceAtMost(1)]++
            }
            assertTrue("Each semantic animation family must visibly move", changed.all { it > 10 })
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun preparedAuthorizedClipActuallyRendersFromPublishedCache() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        val key = java.util.UUID.randomUUID().toString()
        val source = File(app.cacheDir, "authorized-$key.mp4")
        instrumentation.context.assets.open("canvas-motion-fixture.mp4").use { input ->
            source.outputStream().use { input.copyTo(it) }
        }
        val store = BestPartClipStore(app)
        val clip = runBlocking {
            val published = requireNotNull(store.prepareAuthorized(key, Uri.fromFile(source), 0, 3000))
            assertEquals(published, store.cached(key))
            File(requireNotNull(published.path))
        }
        val visible = AtomicBoolean(false)
        try {
            source.delete()
            compose.setContent {
                SongLoopBackground(
                    canvas = CanvasArtwork(Uri.fromFile(clip).toString(), source = CanvasSource.OFFICIAL_MV),
                    isPlaying = true, presentationAlpha = { 1f }, pausedForTransition = false,
                    modifier = Modifier.size(160.dp, 320.dp),
                    onCoverage = { if (it > .95f) visible.set(true) },
                )
            }
            compose.waitUntil(timeoutMillis = 30_000L) { visible.get() }
            compose.onNodeWithText("Loop Studio",substring=true).performClick()
            compose.waitUntil(timeoutMillis=15000L) {
                compose.onAllNodesWithText("Regenerate").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Regenerate").performClick()
            compose.onNodeWithText("Reset").performClick()
            compose.onNodeWithText("Close").performClick()
        } finally { source.delete(); clip.delete(); File(clip.path+".access").delete() }
    }

    @Test fun originalCoverLayerActuallyMovesWithoutAnotherImage() {
        val bitmap = android.graphics.Bitmap.createBitmap(96, 96, android.graphics.Bitmap.Config.ARGB_8888)
        for (y in 0 until 96) for (x in 0 until 96) {
            bitmap.setPixel(x, y, if ((x / 8 + y / 8) % 2 == 0) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
        }
        compose.mainClock.autoAdvance = false
        try {
            compose.setContent {
                Box(Modifier.size(160.dp).clipToBounds().testTag("original-cover")) {
                    Image(bitmap.asImageBitmap(), contentDescription = null,
                        modifier = Modifier.fillMaxSize().coverMotion(true, "same-cover"))
                }
            }
            compose.mainClock.advanceTimeBy(32)
            val first = compose.onNodeWithTag("original-cover").captureToImage().toPixelMap()
            compose.mainClock.advanceTimeBy(4_000)
            val middle = compose.onNodeWithTag("original-cover").captureToImage().toPixelMap()
            var changed = 0
            for (y in 0 until first.height step 4) for (x in 0 until first.width step 4) {
                if (first[x, y] != middle[x, y]) changed++
            }
            assertTrue("The displayed cover must visibly move", changed > 30)
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun originalCoverMotionHasVisibleTravelAndContinuousSeam() {
        val start = coverMotionTransform(0f)
        val middle = coverMotionTransform(.5f)
        val end = coverMotionTransform(1f)
        assertEquals(1f, start.scale, .0001f)
        assertTrue(middle.scale >= 1.07f)
        assertEquals(start.scale, end.scale, .0001f)
        assertEquals(start.x, end.x, .0001f)
        for (i in 0..100) {
            val motion = coverMotionTransform(i / 100f)
            assertTrue(kotlin.math.abs(motion.x) <= (motion.scale - 1f) * .25f + .00001f)
        }
    }

    @Test fun publishedClipDoesNotWaitForAnotherExportValidation() = runBlocking {
        val inst = InstrumentationRegistry.getInstrumentation()
        val app = inst.targetContext
        val key = java.util.UUID.randomUUID().toString()
        val source = File(app.cacheDir, "cached-test-$key.mp4")
        inst.context.assets.open("canvas-motion-fixture.mp4").use { input ->
            source.outputStream().use { input.copyTo(it) }
        }
        val store = BestPartClipStore(app)
        val published = requireNotNull(store.prepareAuthorized(key, Uri.fromFile(source), 0, 3000))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val staged = async {
            store.prepareAuthorized("$key-next", Uri.fromFile(source), 0, 3000,
                validateStaged = { entered.complete(Unit); release.await(); false })
        }
        try {
            withTimeout(90_000) { entered.await() }
            assertEquals(published, withTimeout(1500) { store.cached(key) })
            assertNull(withTimeout(1500) { store.cached("$key-next") })
        } finally {
            release.complete(Unit)
            staged.await()
            source.delete()
            published.path?.let { path -> File(path).delete(); File("$path.access").delete() }
        }
    }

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
        } finally { clip.delete(); File(clip.path+".frame-v5").delete() }
    }

    @Test fun oversizedGroupDoesNotLetterboxTheActualTextureView() = verifyWideGroup(false)

    @Test fun detectedFacesStayInsideActualTextureWithVideoBackdrop() = verifyWideGroup(true)

    private fun verifyWideGroup(detected: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val clip = File.createTempFile("wide-group-", ".mp4", instrumentation.targetContext.cacheDir)
        instrumentation.context.assets.open("canvas-motion-landscape.mp4").use { input ->
            clip.outputStream().use { input.copyTo(it) }
        }
        val visible = AtomicBoolean(false)
        val root = AtomicReference<View>()
        val group = LoopRegion(.05f,.2f,.95f,.6f)
        val primary = LoopRegion(.15f,.2f,.30f,.6f)
        val plan = LoopFramingPlan(3000,listOf(
            LoopFocusSample(0,primary.center,group,primary,faces=if (detected) group else null),
            LoopFocusSample(3000,primary.center,group,primary,faces=if (detected) group else null)))
        fun texture(view: View): TextureView? {
            if (view is TextureView) return view
            if (view is ViewGroup) for (n in 0 until view.childCount) {
                texture(view.getChildAt(n))?.let { return it }
            }
            return null
        }
        try {
            compose.setContent {
                val view = LocalView.current
                SideEffect { root.set(view.rootView) }
                CanvasArtworkPlayer(
                    canvas = CanvasArtwork(Uri.fromFile(clip).toString(),source=CanvasSource.OFFICIAL_MV),
                    isPlaying = true, modifier = Modifier.size(160.dp,320.dp),
                    contentMode = CanvasContentMode.CROP, loopSettings = LoopVideoSettings(),
                    loopPlan = plan, onCoverChanged = { if (it > .95f) visible.set(true) },
                )
            }
            compose.waitUntil(timeoutMillis=30_000L) { visible.get() }
            compose.runOnIdle {
                val view = requireNotNull(texture(requireNotNull(root.get())))
                val matrix = view.getTransform(Matrix())
                val mapped = RectF(0f,0f,view.width.toFloat(),view.height.toFloat())
                matrix.mapRect(mapped)
                if (detected) {
                    assertTrue(mapped.left+mapped.width()*group.left >= -.01f)
                    assertTrue(mapped.left+mapped.width()*group.right <= view.width+.01f)
                    assertTrue(mapped.height() < view.height)
                    assertTrue((view.parent as View).background != null)
                    return@runOnIdle
                }
                assertTrue(mapped.left <= .01f && mapped.top <= .01f)
                assertTrue(mapped.right >= view.width-.01f && mapped.bottom >= view.height-.01f)
                val clipBounds = view.clipBounds
                assertTrue(clipBounds == null || (clipBounds.width() >= view.width-1 && clipBounds.height() >= view.height-1))
            }
        } finally { clip.delete() }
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
