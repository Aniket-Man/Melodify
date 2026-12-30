package com.aniket.melodify.app.ui.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.nativeCanvas
import com.aniket.melodify.app.data.canvas.CoverRecipe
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
            .apply { if (useDepth) size(1280) }
            .build()
    }

    val source = remember(displayUrl, useDepth) { androidx.compose.runtime.mutableStateOf<android.graphics.Bitmap?>(null) }
    val recipe = remember(displayUrl, useDepth, source.value) { androidx.compose.runtime.mutableStateOf<CoverRecipe?>(null) }
    androidx.compose.runtime.LaunchedEffect(animateCover, source.value, useDepth) {
        val bitmap = source.value ?: return@LaunchedEffect
        if (!animateCover || !useDepth || android.os.Build.VERSION.SDK_INT < 33 || recipe.value != null) return@LaunchedEffect
        try {
            recipe.value = CoverDepth.recipe(context.applicationContext, bitmap)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { android.util.Log.w("CoverDepth", "Keeping original cover", e) }
        catch (e: LinkageError) { android.util.Log.w("CoverDepth", "Model runtime unavailable", e) }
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
            modifier = Modifier.fillMaxSize().selectiveCover(animateCover, source.value, recipe.value?.takeIf { it.hasMotion }?.mask, contentScale, alignment),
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

@Composable
internal fun Modifier.selectiveCover(
    active: Boolean, image: android.graphics.Bitmap?, mask: android.graphics.Bitmap?,
    scale: ContentScale, alignment: Alignment,
): Modifier {
    if (!active || image == null || mask == null || android.os.Build.VERSION.SDK_INT < 33) return this
    return motionLayer(image, mask, scale, alignment)
}

@androidx.annotation.RequiresApi(33)
@Composable
private fun Modifier.motionLayer(image: android.graphics.Bitmap, mask: android.graphics.Bitmap,
    scale: ContentScale, alignment: Alignment): Modifier {
    val shader = remember(image, mask) {
        try {
            android.graphics.RuntimeShader(DRIFT_COVER_SHADER).apply {
                val clamp = android.graphics.Shader.TileMode.CLAMP
                setInputShader("cover", android.graphics.BitmapShader(image, clamp, clamp).apply {
                    setFilterMode(android.graphics.BitmapShader.FILTER_MODE_LINEAR)
                })
                setInputBuffer("regions", android.graphics.BitmapShader(mask, clamp, clamp).apply {
                    setFilterMode(android.graphics.BitmapShader.FILTER_MODE_NEAREST)
                })
                setFloatUniform("extent", image.width.toFloat(), image.height.toFloat())
                setFloatUniform("atlas", mask.width.toFloat(), mask.height.toFloat())
            }
        } catch (e: IllegalArgumentException) {
            android.util.Log.w("CoverMotion", "Shader unavailable", e)
            null
        }
    } ?: return this
    val paint = remember(shader) { android.graphics.Paint().apply { this.shader = shader } }
    val phase = remember(shader) { androidx.compose.animation.core.Animatable(0f) }
    androidx.compose.runtime.LaunchedEffect(shader) {
        phase.animateTo(1f, androidx.compose.animation.core.infiniteRepeatable(
            animation = androidx.compose.animation.core.tween(10000, easing = androidx.compose.animation.core.LinearEasing)))
    }
    return drawWithContent {
        val canvas = drawContext.canvas.nativeCanvas
        if (!canvas.isHardwareAccelerated || image.isRecycled || mask.isRecycled) {
            drawContent()
            return@drawWithContent
        }
        val factor = scale.computeScaleFactor(androidx.compose.ui.geometry.Size(image.width.toFloat(), image.height.toFloat()), size)
        val target = androidx.compose.ui.unit.IntSize((image.width * factor.scaleX).toInt(), (image.height * factor.scaleY).toInt())
        val origin = alignment.align(target, androidx.compose.ui.unit.IntSize(size.width.toInt(), size.height.toInt()), layoutDirection)
        shader.setFloatUniform("time", phase.value)
        val saved = canvas.save()
        try {
            canvas.clipRect(0f,0f,size.width,size.height)
            canvas.translate(origin.x.toFloat(), origin.y.toFloat())
            canvas.scale(factor.scaleX, factor.scaleY)
            canvas.drawRect(0f,0f,image.width.toFloat(),image.height.toFloat(),paint)
        } finally { canvas.restoreToCount(saved) }
    }
}
