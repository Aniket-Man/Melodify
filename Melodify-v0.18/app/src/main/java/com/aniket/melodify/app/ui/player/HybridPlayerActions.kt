package com.aniket.melodify.app.ui.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aniket.melodify.app.R
import com.aniket.melodify.app.data.hybrid.bestpart.BestPart
import com.aniket.melodify.app.data.hybrid.bestpart.BestPartLyric
import com.aniket.melodify.app.data.hybrid.bestpart.BestPartStart
import com.aniket.melodify.app.data.hybrid.bestpart.BestParts
import com.aniket.melodify.app.data.hybrid.bestpart.Heatmap
import com.aniket.melodify.app.data.hybrid.bestpart.playerBestPart
import com.aniket.melodify.app.playback.MediaType
import com.aniket.melodify.app.playback.MusicPlayer
import com.aniket.melodify.app.playback.MusicPlayerState
import com.aniket.melodify.app.playback.isLocalTrack
import com.aniket.melodify.app.ui.theme.LiquidGlassPreset
import com.aniket.melodify.app.ui.theme.LocalLiquidGlass
import com.aniket.melodify.app.ui.theme.liquidGlassChrome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun NowPlayingBestPart(
    player: MusicPlayer,
    state: MusicPlayerState,
    lyrics: LyricsUiState,
    lyricsOffsetMs: Long,
    modifier: Modifier = Modifier,
) {
    val track = state.current?.takeIf { it.mediaType == MediaType.SONG } ?: return
    val key = lyricsTrackKey(track)
    val progress = player.progressState.collectAsStateWithLifecycle()
    val duration = remember(key, track.durationMs, state.durationMs, progress) {
        derivedStateOf {
            track.durationMs?.takeIf { it > 0L } ?: state.durationMs.takeIf { it > 0L }
                ?: progress.value.durationMs
        }
    }.value
    val replayId = track.videoId?.takeUnless { track.isLocalTrack() }
    val synced = (lyrics as? LyricsUiState.Success)?.takeIf {
        it.isSynced && !it.isInstrumental && it.trackKey == key
    }
    val context = LocalContext.current.applicationContext
    val heat = remember(replayId) { mutableStateOf<Heatmap?>(null) }
    LaunchedEffect(context, replayId) {
        if (replayId != null) heat.value = BestParts.heatmapFor(context, replayId)
    }
    val effectiveDuration = duration.takeIf { it > 0L } ?: heat.value?.durationMs ?: 0L
    if (effectiveDuration <= 1L) return
    val result = remember(key) { mutableStateOf<BestPartStart?>(null) }
    LaunchedEffect(effectiveDuration, heat.value, synced, lyricsOffsetMs) {
        val curve = heat.value
        result.value = withContext(Dispatchers.Default) {
            val lines = synced?.lines.orEmpty().asSequence()
                .filter { it.timeMs >= 0 && it.text.isNotBlank() }
                .map { BestPartLyric(it.timeMs - lyricsOffsetMs, it.text) }
                .filter { it.timeMs in 0..effectiveDuration }
                .sortedBy { it.timeMs }
                .distinctBy { it.timeMs }
                .toList()
            playerBestPart(curve, lines, effectiveDuration)
        }
    }

    val estimate = BestPart.fallbackMs(effectiveDuration).takeIf { it > 0L }
        ?: ((effectiveDuration * 0.35).toLong()).coerceIn(1L, effectiveDuration - 1L)
    val highlight = result.value?.takeIf { it.startMs in 1L until effectiveDuration }
        ?: BestPartStart(estimate, BestPartStart.Source.FALLBACK)
    val estimated = highlight.source == BestPartStart.Source.FALLBACK
    val label = stringResource(if (estimated) R.string.hybrid_best_part_estimated else R.string.hybrid_best_part)
    val accessibilityLabel = if (estimated) label else "$label. ${stringResource(R.string.hybrid_best_part_detail)}"
    val foreground = LocalPlayerForeground.current
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Surface(
            onClick = {
                val current = player.state.value
                val active = current.current
                val realDuration = current.durationMs.takeIf { it > 0L }
                    ?: active?.durationMs ?: effectiveDuration
                if (active != null && lyricsTrackKey(active) == key &&
                    current.error == null && !current.isCrossfading && !current.deckBlendTelemetry.isBlendingActive &&
                    highlight.startMs in 1L until realDuration
                ) {
                    player.seekTo(highlight.startMs)
                    if (!current.isPlaying && !current.isBuffering) player.resume()
                }
            },
            enabled = state.error == null && !state.isCrossfading && !state.deckBlendTelemetry.isBlendingActive,
            shape = CircleShape,
            color = foreground.copy(alpha = 0.14f),
            contentColor = foreground,
            border = BorderStroke(1.dp, foreground.copy(alpha = 0.32f)),
            modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = accessibilityLabel },
        ) {
            Row(
                modifier = Modifier.liquidGlassChrome(CircleShape, LocalLiquidGlass.current, LiquidGlassPreset.FloatingControls)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Replay, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun NowPlayingQueueShortcut(onQueue: () -> Unit) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        TextButton(onClick = onQueue, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.hybrid_up_next), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
