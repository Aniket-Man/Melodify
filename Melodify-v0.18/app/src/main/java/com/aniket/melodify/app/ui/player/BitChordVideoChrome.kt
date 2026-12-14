// Adapted from BitChord MusicVideoLayout.kt (GPL-3.0). Melodify supplies the video and audio clocks.
package com.aniket.melodify.app.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aniket.melodify.app.R
import com.aniket.melodify.app.playback.MusicPlayer
import com.aniket.melodify.app.playback.MusicPlayerState
import com.aniket.melodify.app.playback.PlayableTrack
import com.aniket.melodify.app.playback.PlaybackProgressState
import com.aniket.melodify.app.ui.common.ExpressiveModalSheet
import kotlinx.coroutines.flow.StateFlow

internal const val BITCHORD_VIDEO_CONTROLS_IDLE_MS = 3_500L

@Composable
internal fun BitChordVideoCornerControls(
    ready: SyncedVideoUiState.Ready?,
    renderedHeight: Int,
    fullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
    onOpenQuality: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(8.dp)
    val fill = Color.Black.copy(alpha = 0.40f)
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (ready != null && ready.bundle.availableStreams.mapNotNull { it.height }.distinct().size > 1) {
            val label = if (ready.isAuto && renderedHeight > 0) "${renderedHeight}p" else ready.currentQualityLabel
            Box(
                Modifier.widthIn(min = 48.dp).heightIn(min = 44.dp).clip(shape)
                    .background(fill).clickable(onClickLabel = stringResource(R.string.video_quality), onClick = onOpenQuality)
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
            }
        }
        Box(Modifier.size(44.dp).clip(shape).background(fill).clickable(onClick = onToggleFullscreen),
            contentAlignment = Alignment.Center) {
            Icon(
                if (fullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                stringResource(if (fullscreen) R.string.player_exit_fullscreen else R.string.video_enter_fullscreen),
                tint = Color.White,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Composable
internal fun BitChordFullscreenVideoControls(
    track: PlayableTrack,
    musicPlayer: MusicPlayer,
    state: MusicPlayerState,
    progressState: StateFlow<PlaybackProgressState>,
    ready: SyncedVideoUiState.Ready?,
    renderedHeight: Int,
    visible: Boolean,
    onMinimize: () -> Unit,
    onQuality: () -> Unit,
    onSeek: (Long) -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(200)),
        exit = fadeOut(tween(300)),
        modifier = Modifier.fillMaxSize(),
    ) {
        CompositionLocalProvider(LocalPlayerForeground provides Color.White) {
            Box(
                Modifier.fillMaxSize()
                    .background(Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.62f),
                        0.30f to Color.Transparent,
                        0.55f to Color.Transparent,
                        1f to Color.Black.copy(alpha = 0.78f),
                    ))
                    .windowInsetsPadding(WindowInsets.displayCutout)
                    .padding(horizontal = 24.dp, vertical = 12.dp),
            ) {
                Row(Modifier.align(Alignment.TopCenter).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(track.title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(track.artist, color = Color.White.copy(alpha = 0.70f), fontSize = 14.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    BitChordVideoCornerControls(ready, renderedHeight, true, onMinimize, onQuality)
                }
                Box(Modifier.align(Alignment.Center).widthIn(max = 420.dp)) {
                    BitChordTransportRow(state, musicPlayer)
                }
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                    BitChordPlayerScrubber(
                        progressState = progressState,
                        trackKey = lyricsTrackKey(track),
                        fallbackDurationMs = track.durationMs ?: state.durationMs,
                        onSeek = onSeek,
                        accent = Color.White,
                    )
                }
            }
        }
    }
}

@Composable
internal fun BitChordVideoQualitySheet(
    ready: SyncedVideoUiState.Ready,
    renderedHeight: Int,
    onSelect: (Int?) -> Unit,
    onDismiss: () -> Unit,
) {
    val streams = ready.bundle.availableStreams.filter { (it.height ?: 0) > 0 }
        .distinctBy { it.height }.sortedByDescending { it.height }
    ExpressiveModalSheet(
        title = stringResource(R.string.video_quality_title),
        icon = Icons.Rounded.HighQuality,
        onDismiss = onDismiss,
    ) {
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            NowPlayingMenuRow(
                icon = if (ready.isAuto) Icons.Rounded.Check else Icons.Rounded.HighQuality,
                label = stringResource(R.string.video_quality_auto),
                supportingText = renderedHeight.takeIf { ready.isAuto && it > 0 }?.let { "${it}p" },
            ) {
                onSelect(null)
                onDismiss()
            }
            streams.forEach { stream ->
                NowPlayingMenuRow(
                    icon = if (stream.height == ready.selectedHeight) Icons.Rounded.Check else Icons.Rounded.HighQuality,
                    label = stream.displayQuality,
                    supportingText = "${stream.height}p",
                ) {
                    onSelect(stream.height)
                    onDismiss()
                }
            }
        }
    }
}
