package com.aniket.melodify.app.ui.audiobook

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aniket.melodify.app.data.audiobook.Audiobook
import com.aniket.melodify.app.data.audiobook.cursor
import com.aniket.melodify.app.playback.MusicPlayer
import com.aniket.melodify.app.ui.theme.LiquidGlassPreset
import com.aniket.melodify.app.ui.theme.LocalLiquidGlass
import com.aniket.melodify.app.ui.theme.isLiquidGlassBackdropSupported
import com.aniket.melodify.app.ui.theme.liquidGlassChrome
import com.aniket.melodify.app.ui.theme.liquidGlassSource
import com.aniket.melodify.app.ui.theme.rememberLayerBackdrop

@Composable
internal fun BookSeekBar(player: MusicPlayer) {
    val progress by player.progressState.collectAsStateWithLifecycle()
    var drag by remember { mutableStateOf<Float?>(null) }
    val duration = progress.durationMs.coerceAtLeast(0)
    val display = drag?.let { (it * duration).toLong() } ?: progress.positionMs
    if (duration > 0) {
        Slider(
            value = drag ?: (progress.positionMs.toFloat() / duration).coerceIn(0f, 1f),
            onValueChange = { drag = it },
            onValueChangeFinished = {
                drag?.let { player.seekTo((it * duration).toLong()) }
                drag = null
            },
            modifier = Modifier.semantics { contentDescription = "Seek in current section" },
        )
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(bookTime(display), style = MaterialTheme.typography.bodySmall)
        if (duration > 0) Text("−${bookTime(duration - display)}", style = MaterialTheme.typography.bodySmall)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChapterSheet(
    book: Audiobook,
    index: Int,
    online: Boolean,
    vm: AudiobooksViewModel,
    dismiss: () -> Unit,
    play: (Int) -> Unit,
) {
    ModalBottomSheet(onDismissRequest = dismiss) {
        LazyColumn(Modifier.fillMaxWidth()) {
            item { Text("Chapters", Modifier.padding(16.dp), style = MaterialTheme.typography.titleLarge) }
            itemsIndexed(book.sections, key = { _, section -> section.id }) { i, section ->
                val offline = vm.library.downloaded(book, i)
                ListItem(
                    modifier = Modifier.clickable(enabled = online || offline) { play(i) },
                    headlineContent = { Text(section.title) },
                    supportingContent = {
                        Text(listOfNotNull(
                            "Current chapter".takeIf { i == index },
                            section.reader.takeIf(String::isNotBlank),
                            section.durationMs?.let(::bookTime),
                            "Offline".takeIf { offline },
                        ).joinToString(" · "))
                    },
                )
            }
        }
    }
}

@Composable
internal fun ChoiceDialog(title: String, options: List<String>, dismiss: () -> Unit, select: (String) -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                options.forEach { TextButton(onClick = { select(it) }, modifier = Modifier.fillMaxWidth()) { Text(it) } }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("Close") } },
    )
}
