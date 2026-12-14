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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AudiobookPlayer(
    onCollapse: () -> Unit,
    viewModel: AudiobooksViewModel = hiltViewModel(),
) {
    val player = viewModel.playback.player
    val state by player.stateWithoutProgress.collectAsStateWithLifecycle()
    val preparing by viewModel.playback.preparing.collectAsStateWithLifecycle()
    val preparationError by viewModel.playback.error.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val cursor = state.current?.cursor() ?: return
    val books by viewModel.books.collectAsStateWithLifecycle()
    val item = books.firstOrNull { it.id == cursor.id } ?: return
    val online by viewModel.online.collectAsStateWithLifecycle()
    var panel by rememberSaveable(cursor.id) { mutableStateOf<String?>(null) }
    var chapterSleep by rememberSaveable(cursor.id) { mutableStateOf(false) }
    var bookmarkAdded by rememberSaveable(cursor.id) { mutableStateOf(false) }
    val readerSettings by viewModel.library.readerSettings.collectAsStateWithLifecycle()
    val appSettings by viewModel.appSettings.collectAsStateWithLifecycle()
    var autoFollowOverride by rememberSaveable(cursor.id) { mutableStateOf(viewModel.library.followOverride(cursor.id)) }
    val follow = autoFollowOverride ?: readerSettings.follow
    val palette = MaterialTheme.colorScheme
    val glass = LocalLiquidGlass.current && isLiquidGlassBackdropSupported()
    val backdrop = rememberLayerBackdrop {
        drawRect(palette.surface)
        drawContent()
    }
    val coverShape = MaterialTheme.shapes.large

    Surface(color = palette.surface, modifier = Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().liquidGlassSource(backdrop.takeIf { glass })) {
                Box(
                    Modifier.fillMaxWidth().height(185.dp)
                        .background(palette.secondaryContainer.copy(alpha = .4f)),
                )
            }
            Column(
                Modifier.fillMaxSize().safeDrawingPadding(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                        .liquidGlassChrome(coverShape, enabled = glass, preset = LiquidGlassPreset.Header, backdrop = backdrop),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onCollapse) { Icon(Icons.Rounded.ExpandMore, "Collapse player") }
                    Text("Audiobooks", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    IconButton(onClick = { panel = "quick" }) { Icon(Icons.Rounded.Settings, "Audiobook quick settings") }
                    IconButton(onClick = { viewModel.playback.bookmark(); bookmarkAdded = true }) {
                        Icon(Icons.Rounded.BookmarkAdd, "Bookmark current position")
                    }
                }
                Column(
                    Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(Modifier.height(8.dp))
                    BookCover(item, Modifier.width(156.dp).aspectRatio(.71f))
                    Text(item.title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                    if (item.author.isNotBlank()) Text(item.author, textAlign = TextAlign.Center)
                    Text(
                        if (item.isPdf) "PDF narration · ${languageName(cursor.language)}" else "LibriVox recording",
                        style = MaterialTheme.typography.labelLarge, color = palette.onSurfaceVariant,
                    )
                    if (item.isPdf && cursor.language != item.language) {
                        Text("Automatically translated by Google Translate", style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { panel = "chapters" }) { Text(item.sectionTitle(cursor.index), textAlign = TextAlign.Center) }
                    item.sections.getOrNull(cursor.index)?.reader?.takeIf(String::isNotBlank)?.let {
                        Text("Read by $it", style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                    }
                    if (preparing || state.isBuffering) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(if (item.isPdf) "Preparing section…" else "Buffering chapter…", style = MaterialTheme.typography.bodySmall)
                        if (preparing) TextButton(onClick = viewModel.playback::cancelPreparation) { Text("Cancel preparation") }
                    }
                    val error = preparationError ?: state.error ?: message
                    if (error != null) {
                        Text(error, color = palette.error, textAlign = TextAlign.Center)
                        if (state.error != null) TextButton(onClick = {
                            viewModel.playback.play(item, chapter = cursor.index, position = player.progressState.value.positionMs)
                        }) { Text("Retry") }
                        else TextButton(onClick = viewModel::dismissMessage) { Text("Dismiss") }
                    }
                    BookSeekBar(player)
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center, verticalArrangement = Arrangement.Center,
                    ) {
                        IconButton(enabled = cursor.index > 0 && !preparing, onClick = { player.seekToQueueItem(cursor.index - 1) }) {
                            Icon(Icons.Rounded.SkipPrevious, "Previous chapter or page")
                        }
                        IconButton(onClick = { player.seekTo((player.progressState.value.positionMs - 10_000).coerceAtLeast(0)) }) {
                            Icon(Icons.Rounded.Replay10, "Rewind 10 seconds")
                        }
                        Button(onClick = player::togglePlayPause, enabled = !preparing) {
                            Icon(if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                if (state.isPlaying) "Pause" else "Play")
                        }
                        IconButton(onClick = {
                            val progress = player.progressState.value
                            player.seekTo((progress.positionMs + 10_000).coerceAtMost(progress.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE))
                        }) { Icon(Icons.Rounded.Forward10, "Forward 10 seconds") }
                        IconButton(enabled = cursor.index + 1 < item.sectionCount && !preparing, onClick = player::next) {
                            Icon(Icons.Rounded.SkipNext, "Next chapter or page")
                        }
                    }
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        TextButton(onClick = { panel = "speed" }) { Text("${state.speed}×") }
                        TextButton(onClick = { panel = "sleep" }) {
                            Text(if (chapterSleep) "End of section" else state.sleepTimerRemainingMs?.let(::bookTime) ?: "Sleep timer")
                        }
                        if (item.isPdf) {
                            TextButton(onClick = { panel = "read" }) { Text("Read Along") }
                            TextButton(onClick = { panel = "language" }) { Text("Language") }
                        }
                    }
                    if (bookmarkAdded) {
                        TextButton(onClick = { bookmarkAdded = false }) { Text("Bookmark added") }
                    }
                    TextButton(onClick = { onCollapse(); player.returnToPreviousMusic() }) { Text("Return to music") }
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
    }

    when (panel) {
        "chapters" -> {
            if (item.isPdf) PageDialog(item.pages, cursor.index + 1, { panel = null }) {
                panel = null
                player.seekToQueueItem(it)
            }
            else ChapterSheet(item, cursor.index, online, viewModel, { panel = null }) {
                panel = null
                player.seekToQueueItem(it)
            }
        }
        "language" -> BookLanguageDialog(viewModel, item, cursor.language, cursor.voice, { panel = null }) { target, voice ->
            panel = null
            viewModel.playback.play(item, language = target, voice = voice, preservePlayIntent = true)
        }
        "quick" -> BookQuickSettings(
            pdf = item.isPdf, speed = state.speed, follow = follow,
            language = cursor.language, sleep = chapterSleep,
            dismiss = { panel = null }, chooseSpeed = { panel = "speed" },
            chooseSleep = { panel = "sleep" }, chooseLanguage = { panel = "language" },
            onFollow = { autoFollowOverride = it; viewModel.library.setFollowOverride(cursor.id, it) },
        )
        "read" -> BookReadAlong(
            viewModel, item, cursor, glow = appSettings.lyricsStyle == com.aniket.melodify.app.ui.player.LyricsStyle.HALO,
            autoFollow = follow, originalByDefault = readerSettings.originalPage, dismiss = { panel = null },
        )
        "speed" -> ChoiceDialog("Playback speed", listOf("0.75×", "1×", "1.25×", "1.5×", "1.75×", "2×"), { panel = null }) {
            player.setSpeed(it.removeSuffix("×").toFloat())
            panel = null
        }
        "sleep" -> ChoiceDialog("Sleep timer", listOf("Off", "10 minutes", "20 minutes", "30 minutes", "60 minutes", "End of current section"), { panel = null }) {
            chapterSleep = it.startsWith("End")
            player.setBookChapterSleep(chapterSleep)
            if (!chapterSleep) player.setSleepTimerMinutes(it.substringBefore(' ').toIntOrNull() ?: 0)
            panel = null
        }
    }
}

@Composable
private fun BookSeekBar(player: MusicPlayer) {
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
private fun ChapterSheet(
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
private fun ChoiceDialog(title: String, options: List<String>, dismiss: () -> Unit, select: (String) -> Unit) {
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
