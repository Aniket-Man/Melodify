package com.aniket.melodify.app.ui.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import com.aniket.melodify.app.data.canvas.CoverDepth
import com.aniket.melodify.app.data.canvas.LoopFocus
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.aniket.melodify.app.data.artwork.ArtworkNormalizer

/**
 * Renders static album cover art in a full-bleed top-anchored hero mode.
 *
 * Characteristics:
 * - Uses the high-resolution master image (Spotify/Apple Music/Tidal/Deezer) or upscaled YouTube art.
 * - Anchors top-aligned and crops to fill full viewport width down to the playback controls.
 * - Applies a hardware-accelerated bottom alpha gradient fade (BlendMode.DstIn) to smoothly melt
 *   the artwork into the dark scrim and fluid background behind the player controls.
 * - Hardware-accelerated alpha transition when switching between player tabs.
 * - Smooth 350ms crossfade between consecutive tracks.
 */
@Composable
fun StaticArtworkHero(
    name: String,
    artist: String,
    embeddedUrl: String?,
    resolvedUrl: String?,
    modifier: Modifier = Modifier,
    alpha: Float = 1f,
    bottomFade: Float = 0.42f,
    contentScale: ContentScale = ContentScale.Crop,
    alignment: Alignment = Alignment.TopCenter,
    animateCover: Boolean = false,
    useDepth: Boolean = false,
) {
    val context = LocalContext.current

    val highResUrl = resolvedUrl?.takeIf { it.isNotBlank() }
    val displayUrl = if (highResUrl != null) {
        highResUrl
    } else if (ArtworkNormalizer.isRealImage(embeddedUrl)) {
        ArtworkNormalizer.upscaleYoutubeArtwork(embeddedUrl)
    } else {
        null
    }

    if (displayUrl.isNullOrBlank()) return

    val model = remember(displayUrl, context, useDepth) {
        ImageRequest.Builder(context)
            .data(displayUrl)
            .crossfade(350)
            .allowHardware(!useDepth)
            .build()
    }

    val source = remember(displayUrl, useDepth) { androidx.compose.runtime.mutableStateOf<android.graphics.Bitmap?>(null) }
    val focus = remember(displayUrl, useDepth) { androidx.compose.runtime.mutableStateOf(LoopFocus()) }
    androidx.compose.runtime.LaunchedEffect(animateCover, source.value, useDepth) {
        val bitmap = source.value ?: return@LaunchedEffect
        if (!animateCover || !useDepth) return@LaunchedEffect
        kotlinx.coroutines.delay(600L)
        try {
            focus.value = CoverDepth.focus(context.applicationContext, displayUrl, bitmap)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { android.util.Log.w("CoverDepth", "Using centered motion", e) }
    }

    Box(
        modifier = modifier
            .graphicsLayer {
                this.alpha = alpha
                compositingStrategy = CompositingStrategy.Offscreen
            }
            .drawWithContent {
                if (alpha <= 0.001f) return@drawWithContent
                drawContent()
                if (bottomFade > 0.001f) {
                    val fadeFrac = bottomFade.coerceIn(0f, 1f)
                    val fadeStartY = size.height * (1f - fadeFrac)
                    drawRect(
                        brush = Brush.verticalGradient(
                            0f to Color.Black,
                            (fadeStartY / size.height) to Color.Black,
                            1f to Color.Transparent,
                            startY = 0f,
                            endY = size.height,
                        ),
                        blendMode = BlendMode.DstIn,
                    )
                }
            },
    ) {
        AsyncImage(
            model = model,
            onSuccess = { state ->
                if (useDepth) source.value = (state.result.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
            },
            contentDescription = null,
            contentScale = contentScale,
            alignment = alignment,
            modifier = Modifier.fillMaxSize().coverMotion(animateCover, displayUrl, focus.value),
        )
    }
}

/** Transform the existing layer. No second artwork request, video or frame readback. */
@Composable
internal fun Modifier.coverMotion(active: Boolean, key: String?, focus: LoopFocus = LoopFocus()): Modifier {
    if (!active) return this
    val phase = remember(key) { androidx.compose.animation.core.Animatable(0f) }
    androidx.compose.runtime.LaunchedEffect(phase) {
        phase.animateTo(1f, androidx.compose.animation.core.infiniteRepeatable(
            animation = androidx.compose.animation.core.tween(8000,
                easing = androidx.compose.animation.core.LinearEasing),
        ))
    }
    val focusX = androidx.compose.animation.core.animateFloatAsState(focus.x, androidx.compose.animation.core.tween(650), label = "coverFocusX")
    val focusY = androidx.compose.animation.core.animateFloatAsState(focus.y, androidx.compose.animation.core.tween(650), label = "coverFocusY")
    return graphicsLayer {
        transformOrigin = androidx.compose.ui.graphics.TransformOrigin(focusX.value, focusY.value)
        val motion = coverMotionTransform(phase.value)
        scaleX = motion.scale
        scaleY = motion.scale
        translationX = size.width * motion.x
    }
}

internal data class CoverMotionTransform(val scale: Float, val x: Float)

/** Smooth periodic trajectory: no discontinuity at the loop seam. Translation stays
 * inside the available zoom overscan even for an off-center depth-guided pivot. */
internal fun coverMotionTransform(phase: Float): CoverMotionTransform {
    val angle = phase * 2.0 * Math.PI
    val drift = ((1.0 - kotlin.math.cos(angle)) * .5).toFloat()
    return CoverMotionTransform(1f + .075f * drift,
        .014f * drift * kotlin.math.sin(angle).toFloat())
}
