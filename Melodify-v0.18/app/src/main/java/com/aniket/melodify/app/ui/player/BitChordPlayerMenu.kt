// Menu geometry, grouped rows and anchored motion adapted from BitChord IosMenu.kt (GPL-3.0).
package com.aniket.melodify.app.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.colorControls
import com.aniket.melodify.app.R
import com.aniket.melodify.app.ui.common.splashMotionEnabled
import kotlin.math.roundToInt

/** Now Playing actions shared by the glass popover and the plain sheet. */
data class NowPlayingTrackMenu(
    val glassEnabled: Boolean,
    val anchor: Rect?,
    val backdrop: Backdrop?,
    val liked: Boolean,
    val onToggleLike: () -> Unit,
    val onOpenLyrics: (() -> Unit)? = null,
    val onLyricsOffset: (() -> Unit)? = null,
    val onOpenAudioControls: (() -> Unit)? = null,
    val videoActive: Boolean = false,
    val onToggleVideo: (() -> Unit)? = null,
    val onChooseVideo: (() -> Unit)? = null,
    val onPickSongLoop: (() -> Unit)? = null,
    val onAudioQuality: (() -> Unit)? = null,
    val onUpgradeAudio: (() -> Unit)? = null,
    val sleepTimerRemainingMs: Long? = null,
    val onOriginalAudio: (() -> Unit)? = null,
    val onAutoMix: (() -> Unit)? = null,
    val onCopyTrackInfo: (() -> Unit)? = null,
)

internal class LyricsGlassMenuHost {
    var panel by mutableStateOf<LyricsGlassMenuPanel?>(null)
}

internal class LyricsGlassMenuPanel(
    val title: () -> String,
    val anchor: () -> Rect?,
    val onDismiss: () -> Unit,
    val content: @Composable ColumnScope.() -> Unit,
)

internal val LocalLyricsGlassMenuHost = staticCompositionLocalOf<LyricsGlassMenuHost?> { null }

@Composable
internal fun Modifier.nowPlayingGlassSurface(
    backdrop: Backdrop? = null,
    plate: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    foreground: Color = MaterialTheme.colorScheme.onSurface,
    translucent: Boolean = false,
): Modifier {
    val dark = plate.luminance() < 0.5f
    val shape = RoundedCornerShape(28.dp)
    val tint = plate.copy(alpha = if (dark) 0.53f else 0.71f)
    val rim = foreground.copy(alpha = if (dark) 0.36f else 0.28f)
    val highlights = Brush.verticalGradient(listOf(lerp(plate, foreground, 0.16f), plate))
    val frost = if (backdrop == null) {
        val alpha = when {
            translucent -> 0.48f
            dark -> 0.88f
            else -> 0.94f
        }
        Modifier.background(highlights, shape, alpha = alpha)
    } else Modifier.drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            colorControls(brightness = 0f, contrast = 1f, saturation = 1.28f)
            blur(23.dp.toPx())
        },
        onDrawSurface = {
            drawRect(tint)
            drawRect(highlights, alpha = 0.16f)
        },
    )
    return then(frost).clip(shape).border(1.dp, rim, shape)
}

/** Render in the player window so the panel can sample the same backdrop as song options. */
@Composable
internal fun LyricsGlassPanel(
    host: LyricsGlassMenuHost,
    title: String,
    onDismiss: () -> Unit,
    anchor: Rect? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val currentTitle by rememberUpdatedState(title)
    val currentAnchor by rememberUpdatedState(anchor)
    val dismiss by rememberUpdatedState(onDismiss)
    val body by rememberUpdatedState(content)
    DisposableEffect(host) {
        val panel = LyricsGlassMenuPanel({ currentTitle }, { currentAnchor }, { dismiss() }) { body() }
        host.panel = panel
        onDispose { if (host.panel === panel) host.panel = null }
    }
}

@Composable
internal fun NowPlayingGlassMenu(
    anchor: Rect?,
    backdrop: Backdrop?,
    closing: Boolean,
    onDismiss: () -> Unit,
    onClosed: () -> Unit,
    title: String = stringResource(R.string.pd_song_options_cd),
    preferredWidth: Dp = 280.dp,
    glassEnabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val context = LocalContext.current
    val reduceMotion = !splashMotionEnabled(context)
    val progress = remember { Animatable(0f) }
    val closed by rememberUpdatedState(onClosed)
    LaunchedEffect(closing) {
        if (closing) {
            progress.animateTo(0f, tween(if (reduceMotion) 100 else 170, easing = FastOutSlowInEasing))
            closed()
        } else {
            // Give the backing player layer a frame to draw at its new bounds.
            if (backdrop != null) withFrameNanos { }
            progress.animateTo(
                1f,
                if (reduceMotion) tween(120) else spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = 600f,
                ),
            )
        }
    }
    BackHandler { onDismiss() }

    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.5f
    val shape = RoundedCornerShape(28.dp)
    val panelSurface = if (glassEnabled) Modifier.nowPlayingGlassSurface(backdrop)
        else Modifier.clip(shape).background(scheme.surfaceContainerHigh)
    val foreground = scheme.onSurface
    val scrim = Color.Black.copy(alpha = if (dark) 0.30f else 0.14f)
    val inset = WindowInsets.safeDrawing
    val closeLabel = stringResource(R.string.common_close)
    var windowOrigin by remember { mutableStateOf(Offset.Zero) }

    Layout(
        modifier = Modifier.fillMaxSize().onGloballyPositioned { windowOrigin = it.positionInWindow() },
        content = {
            Box(
                Modifier.fillMaxSize()
                    .drawBehind { drawRect(scrim, alpha = progress.value) }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClickLabel = closeLabel,
                        onClick = onDismiss,
                    ),
            )
            // Keep the shadow separate so the panel's scaled layer does not cut it off.
            Box(Modifier.shadow(20.dp, shape, clip = false))
            Box(
                panelSurface
                    .pointerInput(Unit) { /* The gaps between menu rows still belong to the panel. */ }
                    .semantics { paneTitle = title },
            ) {
                CompositionLocalProvider(LocalContentColor provides foreground) {
                    Column(
                        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                        content = content,
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val margin = minOf(14.dp.roundToPx(), width / 2)
        val top = (inset.getTop(this) + 8.dp.roundToPx()).coerceAtMost(height)
        val bottom = (height - inset.getBottom(this) - 12.dp.roundToPx()).coerceAtLeast(top)
        val panelWidth = preferredWidth.roundToPx().coerceAtMost(width - 2 * margin)
        val scrimPlaceable = measurables[0].measure(Constraints.fixed(width, height))
        val panel = measurables[2].measure(
            Constraints(minWidth = panelWidth, maxWidth = panelWidth, maxHeight = bottom - top),
        )
        val shadow = measurables[1].measure(Constraints.fixed(panel.width, panel.height))
        val localAnchor = anchor?.translate(-windowOrigin)
        val rtl = layoutDirection == LayoutDirection.Rtl
        val anchorX = if (rtl) localAnchor?.left ?: margin.toFloat()
            else (localAnchor?.right ?: (width - margin).toFloat()) - panel.width
        val x = anchorX.roundToInt().coerceIn(margin, width - margin - panel.width)
        val endY = bottom - panel.height
        val hangFrom = localAnchor?.takeIf { it.center.y < height / 2f }
        val y = hangFrom?.top?.roundToInt()?.coerceIn(top, endY) ?: endY
        val origin = TransformOrigin(if (rtl) 0f else 1f, if (hangFrom != null) 0f else 1f)
        layout(width, height) {
            scrimPlaceable.place(0, 0)
            shadow.placeWithLayer(x, y) {
                val p = progress.value
                alpha = (p * 2.5f).coerceIn(0f, 1f)
                transformOrigin = origin
                scaleX = if (reduceMotion) 1f else 0.30f + 0.70f * p
                scaleY = scaleX
            }
            panel.placeWithLayer(x, y) {
                val p = progress.value
                alpha = (p * 2.5f).coerceIn(0f, 1f)
                transformOrigin = origin
                scaleX = if (reduceMotion) 1f else 0.30f + 0.70f * p
                scaleY = scaleX
            }
        }
    }
}

@Composable
internal fun NowPlayingMenuDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        thickness = 0.5.dp,
        color = LocalContentColor.current.copy(alpha = 0.15f),
    )
}

@Composable
internal fun NowPlayingMenuRow(
    icon: ImageVector,
    label: String,
    supportingText: String? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val foreground = LocalContentColor.current.copy(alpha = if (enabled) 1f else 0.55f)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 6.dp)
            .clip(RoundedCornerShape(18.dp)).clickable(enabled = enabled, onClick = onClick)
            .heightIn(min = 48.dp).padding(horizontal = 13.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        Icon(icon, null, Modifier.size(21.dp), tint = foreground)
        Column(Modifier.weight(1f)) {
            Text(label, color = foreground, fontSize = 15.sp)
            if (!supportingText.isNullOrBlank()) {
                Text(supportingText, color = foreground.copy(alpha = foreground.alpha * 0.70f),
                    fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun RowScope.NowPlayingMenuQuickAction(
    icon: ImageVector,
    label: String,
    enabled: Boolean = true,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    val tint = if (selected) MaterialTheme.colorScheme.primary else LocalContentColor.current
    Column(
        Modifier.weight(1f).clip(RoundedCornerShape(18.dp)).clickable(enabled = enabled, onClick = onClick)
            .heightIn(min = 62.dp).padding(horizontal = 4.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
    ) {
        Icon(icon, null, Modifier.size(23.dp), tint = tint)
        Text(label, color = tint, fontSize = 12.sp, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
