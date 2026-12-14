package com.aniket.melodify.app.ui.common

import android.animation.ValueAnimator
import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.splashscreen.SplashScreenViewProvider
import com.aniket.melodify.app.R
import com.aniket.melodify.app.ui.player.LYRIC_GLOW_ALPHA
import com.aniket.melodify.app.ui.player.LyricsStyle
import com.aniket.melodify.app.ui.player.toThemeSpec
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal fun splashMotionEnabled(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ValueAnimator.areAnimatorsEnabled()
    else Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f

/** Ownership of the one platform splash view; release at most once on all exits. */
internal class HomeSplash(private val provider: SplashScreenViewProvider) {
    private var released = false

    fun iconBounds(): LogoBounds? {
        val icon = provider.iconView
        if (icon.width <= 0 || icon.height <= 0) return null
        val location = IntArray(2)
        icon.getLocationInWindow(location)
        return LogoBounds(location[0].toFloat(), location[1].toFloat(), icon.width.toFloat(), icon.height.toFloat())
    }

    fun release() {
        if (released) return
        released = true
        provider.remove()
    }
}

@Stable
private class HomeMarkAnchor {
    var bounds by mutableStateOf<LogoBounds?>(null)
    var inFlight by mutableStateOf(false)
}

private data class SplashArtwork(val source: LogoBounds, val window: LogoBounds) {
    val image = source.scaled(SPLASH_IMAGE_FRACTION)
    val tile = source.scaled(SPLASH_ART_FRACTION)
}
private val LocalHomeMarkAnchor = staticCompositionLocalOf<HomeMarkAnchor?> { null }

private fun LayoutCoordinates.logoBounds(): LogoBounds {
    val location = positionInWindow()
    return LogoBounds(location.x, location.y, size.width.toFloat(), size.height.toFloat())
}

/**
 * Release the platform splash as soon as we can continue with the app's artwork.
 * The route can finish loading behind the artwork without delaying the app's first draw.
 */
@Composable
internal fun HomeSplashHandoff(
    splash: HomeSplash?,
    isHome: Boolean,
    isLaunchPending: Boolean,
    onConsumed: (HomeSplash) -> Unit,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val anchor = remember { HomeMarkAnchor() }
    val progress = remember { Animatable(0f) }
    val bloomProgress = remember { Animatable(0f) }
    val flowStyle = remember { LyricsStyle.FLOW.toThemeSpec() }
    val currentHome by rememberUpdatedState(isHome)
    val launchPending by rememberUpdatedState(isLaunchPending)
    val consumed by rememberUpdatedState(onConsumed)
    var bounds by remember { mutableStateOf<LogoBounds?>(null) }
    var artwork by remember { mutableStateOf<SplashArtwork?>(null) }
    var destination by remember { mutableStateOf<LogoBounds?>(null) }

    DisposableEffect(splash) {
        onDispose { splash?.release() }
    }
    LaunchedEffect(splash) {
        val platform = splash ?: return@LaunchedEffect
        try {
            if (!splashMotionEnabled(context)) return@LaunchedEffect
            withFrameNanos { }
            val window = bounds ?: return@LaunchedEffect
            val source = platform.iconBounds() ?: return@LaunchedEffect
            if ((!currentHome && !launchPending) || !window.contains(source)) return@LaunchedEffect

            progress.snapTo(0f)
            bloomProgress.snapTo(0f)
            artwork = SplashArtwork(source, window)
            // Swap on a frame boundary so the Compose tile can cover the platform tile.
            withFrameNanos { }
            platform.release()
            coroutineScope {
                val bloom = launch {
                    bloomProgress.animateTo(1f, tween(LOGO_FLIGHT_MS, easing = LinearEasing))
                }
                snapshotFlow { currentHome || !launchPending }.first { it }
                // The platform splash is already released. Give Compose a short
                // window to measure the header after Home becomes the current route.
                val target = if (currentHome) withTimeoutOrNull(120L) {
                    snapshotFlow { anchor.bounds?.takeIf(window::contains) }.filterNotNull().first()
                } else null
                if (target == null || !currentHome) {
                    bloom.cancel()
                    return@coroutineScope
                }

                destination = target
                anchor.inFlight = true
                progress.animateTo(1f, tween(LOGO_FLIGHT_MS, easing = LinearEasing))
            }
        } finally {
            artwork = null
            destination = null
            anchor.inFlight = false
            platform.release()
            consumed(platform)
        }
    }

    CompositionLocalProvider(LocalHomeMarkAnchor provides anchor) {
        Box(Modifier.fillMaxSize().onGloballyPositioned { bounds = it.logoBounds() }) {
            content()
            val active = artwork
            if (active != null && (isHome || isLaunchPending)) {
                val logo = painterResource(R.drawable.melodify_launcher_artwork)
                val mark = painterResource(R.drawable.ic_launcher_logo)
                val background = colorResource(R.color.splash_background)
                val tint = remember { ColorFilter.tint(Color.White) }
                val easing = flowStyle.transitionEasing
                val glowRadius = with(LocalDensity.current) { flowStyle.activeLineGlowRadiusPx.toDp() }
                val imageSize = with(LocalDensity.current) { active.image.width.toDp() }
                val target = destination
                val tileOpacity = { if (target == null) 1f else logoTileAlpha(progress.value) }
                val glowOpacity = {
                    val t = bloomProgress.value
                    // A single swell around the original tile, like Flow's active line.
                    val rise = easing.transform((t / 0.14f).coerceIn(0f, 1f))
                    val fall = 1f - easing.transform(((t - 0.14f) / 0.38f).coerceIn(0f, 1f))
                    LYRIC_GLOW_ALPHA * rise * fall * tileOpacity()
                }

                Canvas(Modifier.fillMaxSize()) {
                    drawRect(background, alpha = tileOpacity())
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    // Blur the logo silhouette on a small layer. The sharp artwork
                    // below is drawn separately with its original alpha and corners.
                    Canvas(
                        Modifier.size(imageSize).graphicsLayer {
                            translationX = active.image.x - active.window.x
                            translationY = active.image.y - active.window.y
                        }.blur(glowRadius, BlurredEdgeTreatment.Unbounded),
                    ) {
                        val opacity = glowOpacity()
                        if (opacity > 0f) with(logo) { draw(size, alpha = opacity, colorFilter = tint) }
                    }
                } else {
                    Canvas(Modifier.fillMaxSize()) {
                        val opacity = glowOpacity()
                        if (opacity > 0f) {
                            val center = Offset(active.tile.centerX - active.window.x, active.tile.centerY - active.window.y)
                            val radius = active.tile.width * 0.8f
                            drawCircle(
                                brush = Brush.radialGradient(listOf(Color.White, Color.Transparent), center, radius),
                                center = center,
                                radius = radius,
                                alpha = opacity,
                            )
                        }
                    }
                }

                Canvas(Modifier.fillMaxSize()) {
                    val tileAlpha = tileOpacity()
                    if (tileAlpha > 0f) placeLogo(logo, active.image, active.window, tileAlpha)
                    if (target != null) {
                        val p = progress.value
                        // The bitmap curves line up with the Home vector. Start moving
                        // once the teal tile has almost finished fading.
                        val travel = easing.transform(((p - LOGO_TILE_FADE_END) / (1f - LOGO_TILE_FADE_END)).coerceIn(0f, 1f))
                        val frame = logoFlightFrame(active.tile, target, p, travel)
                        placeLogo(mark, frame.mark, active.window, 1f - tileAlpha)
                    }
                }
            }
        }
    }
}

private fun DrawScope.placeLogo(painter: Painter, rect: LogoBounds, window: LogoBounds, alpha: Float) {
    translate(rect.x - window.x, rect.y - window.y) {
        with(painter) { draw(Size(rect.width, rect.height), alpha = alpha) }
    }
}

@Composable
internal fun MelodifyHomeBrand() {
    val anchor = LocalHomeMarkAnchor.current
    DisposableEffect(anchor) { onDispose { anchor?.bounds = null } }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.semantics(mergeDescendants = true) { heading() },
    ) {
        Image(
            painter = painterResource(R.drawable.ic_launcher_logo),
            contentDescription = null,
            modifier = Modifier.size(36.dp)
                .onGloballyPositioned { anchor?.bounds = it.logoBounds() }
                .graphicsLayer { alpha = if (anchor?.inFlight == true) 0f else 1f },
        )
        Text(
            text = stringResource(R.string.app_name),
            style = MaterialTheme.typography.headlineLarge.copy(
                fontSize = 28.sp, lineHeight = 36.sp, letterSpacing = (-0.5).sp,
            ),
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}
