package com.aniket.melodify.app.ui.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aniket.melodify.app.R
import com.aniket.melodify.app.playback.PlaybackProgressState
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

// Adapted from the fixed deck slot and CurrentLyricStrip in the supplied BitChord ZIP
// (NowPlayingScreen.kt and PlayerLyrics.kt, GPL-3.0). Reuse Melodify's vocal/gap model
// and offset; publish only changes of the line, not each progress sample.
@Composable
internal fun BitChordCurrentLyricStrip(
    trackKey: String,
    lyricsState: LyricsUiState,
    progressState: StateFlow<PlaybackProgressState>,
    lyricsOffsetMs: Long,
    onOpenFullLyrics: () -> Unit,
) {
    key(trackKey) {
        val lines = eligibleSyncedLines(lyricsState, trackKey)
        val stage = remember(lines) { lines?.let(::buildLyricsStage) }
        val activeTextFlow = remember(stage, progressState, lyricsOffsetMs) {
            progressState.map {
                stage?.let { song -> resolveMiniLyricsLine(song, it.positionMs, lyricsOffsetMs)?.text }
            }.distinctUntilChanged()
        }
        val activeText by activeTextFlow.collectAsStateWithLifecycle(
            initialValue = stage?.let { resolveMiniLyricsLine(it, progressState.value.positionMs, lyricsOffsetMs)?.text },
        )
        val label = activeText ?: stringResource(when {
            stage != null || (lyricsState as? LyricsUiState.Success)?.isInstrumental == true -> R.string.reference_lyrics_instrumental
            lyricsState == LyricsUiState.Loading -> R.string.reference_lyrics_loading
            else -> R.string.player_mini_lyrics_open_cd
        })
        val foreground = LocalPlayerForeground.current
        Row(
            Modifier.fillMaxWidth().heightIn(min = 34.dp)
                .clickable(role = Role.Button, onClick = hapticClick(action = onOpenFullLyrics))
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(Icons.Rounded.MusicNote, null, Modifier.size(14.dp), tint = foreground.copy(alpha = .72f))
            Text(label, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = foreground.copy(alpha = if (activeText != null) .95f else .72f),
                style = MaterialTheme.typography.bodyMedium)
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(16.dp),
                tint = foreground.copy(alpha = .72f))
        }
    }
}
