package com.aniket.melodify.app.ui.audiobook

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aniket.melodify.app.data.audiobook.BookBookmark
import com.aniket.melodify.app.data.audiobook.cursor
import com.aniket.melodify.app.data.audiobook.savedPassagePiece
import com.aniket.melodify.app.data.audiobook.savedBookVariant
import com.aniket.melodify.app.ui.player.LyricsStyle
import com.aniket.melodify.app.ui.player.LyricsStyleDialog
import com.aniket.melodify.app.ui.player.NowPlayingGlassMenu
import com.aniket.melodify.app.ui.theme.LocalLiquidGlass
import com.aniket.melodify.app.ui.theme.isLiquidGlassBackdropSupported

internal data class SharedBookActions(val read: () -> Unit, val options: () -> Unit, val author: () -> Unit)
internal val LocalSharedBookActions = androidx.compose.runtime.staticCompositionLocalOf<SharedBookActions?> { null }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SharedAudiobookPlayer(
    onCollapse: () -> Unit,
    onOpenBook: (String) -> Unit,
    onStyleChange: (LyricsStyle) -> Unit,
    onFontScaleChange: (Float) -> Unit,
    content: @Composable () -> Unit,
    vm: AudiobooksViewModel = hiltViewModel(),
) {
    val player = vm.playback.player
    val state by player.stateWithoutProgress.collectAsStateWithLifecycle()
    val cursor = state.current?.cursor()
    val books by vm.books.collectAsStateWithLifecycle()
    val book = books.firstOrNull { it.id == cursor?.id }
    val settings by vm.appSettings.collectAsStateWithLifecycle()
    val reader by vm.library.readerSettings.collectAsStateWithLifecycle()
    val online by vm.online.collectAsStateWithLifecycle()
    val notice by vm.message.collectAsStateWithLifecycle()
    val error by vm.playback.error.collectAsStateWithLifecycle()
    var read by rememberSaveable(cursor?.id) { mutableStateOf(false) }
    var panel by rememberSaveable(cursor?.id) { mutableStateOf<String?>(null) }
    var follow by rememberSaveable(cursor?.id) { mutableStateOf(cursor?.id?.let(vm.library::followOverride)) }
    var bookmarked by rememberSaveable(cursor?.id) { mutableStateOf(false) }
    var theater by rememberSaveable(cursor?.id) { mutableStateOf(false) }
    val actions = SharedBookActions(read = { if (book?.isPdf == true) read = true }, options = { panel = "menu" }, author = { panel = "author" })
    CompositionLocalProvider(LocalSharedBookActions provides actions) { content() }
    if (book == null || cursor == null) return

    if (read && book.isPdf) {
        androidx.compose.runtime.DisposableEffect(Unit) {
            com.aniket.melodify.app.playback.PlaybackUiDemand.needsHighFrequency = true
            onDispose { com.aniket.melodify.app.playback.PlaybackUiDemand.needsHighFrequency = false }
        }
        BookReadAlong(vm, book, cursor, settings.lyricsStyle, settings.lyricsFontScale,
            follow ?: reader.follow, reader.originalPage, pauseAutoHide = panel != null,
            theater = theater, onTheaterChange = { theater = it }, onOptions = actions.options, onFontScaleChange = onFontScaleChange,
            dismiss = { read = false })
    }
    if (panel == "menu") {
        val menu: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Audiobook options", style = MaterialTheme.typography.titleLarge)
                Text("Playback", style = MaterialTheme.typography.titleSmall)
                BookOptionButton(if (book.isPdf) "Go to page" else "Chapters", book.sectionTitle(cursor.index),
                    Icons.AutoMirrored.Rounded.MenuBook) { panel = "chapters" }
                BookOptionButton("Playback speed", "${state.speed}×", Icons.Rounded.Settings) { panel = "speed" }
                BookOptionButton("Sleep timer", state.sleepTimerRemainingMs?.let(::bookTime), Icons.Rounded.Timer) { panel = "sleep" }
                if (book.isPdf) {
                    Text("PDF narration", style = MaterialTheme.typography.titleSmall)
                    BookOptionButton("Language and voice", languageName(cursor.language), Icons.Rounded.Settings) { panel = "language" }
                    BookOptionButton("Read Along", if (theater) "Theater" else "Open reader", Icons.AutoMirrored.Rounded.MenuBook) {
                        panel = null
                        read = true
                    }
                    BookOptionButton("Read Along settings", if (follow ?: reader.follow) "Follow audio" else "Manual follow",
                        Icons.Rounded.Settings) { panel = "readingSettings" }
                }
                Text("Library", style = MaterialTheme.typography.titleSmall)
                BookOptionButton("Add bookmark", icon = Icons.Rounded.Bookmark) {
                    vm.playback.bookmark(); panel = null; bookmarked = true
                }
                BookOptionButton("View bookmarks", icon = Icons.Rounded.Bookmark) { panel = "bookmarks" }
                BookOptionButton("Keep offline", if (!online && !book.isPdf) "Connect to download" else null,
                    Icons.Rounded.Download, enabled = online || book.isPdf) { panel = "offline" }
                BookOptionButton("Book details", icon = Icons.AutoMirrored.Rounded.MenuBook) {
                    panel = null; read = false; onCollapse(); onOpenBook(book.id)
                }
                BookOptionButton("About the author", book.author.takeIf(String::isNotBlank), Icons.Rounded.Person,
                    enabled = book.author.isNotBlank() && !book.author.equals("Unknown author", true)) { panel = "author" }
            }
        }
        if (LocalLiquidGlass.current && isLiquidGlassBackdropSupported()) {
            Dialog(onDismissRequest = { panel = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
                    NowPlayingGlassMenu(anchor = null, backdrop = null, closing = false,
                        onDismiss = { panel = null }, onClosed = { panel = null },
                        title = "Audiobook options", preferredWidth = 392.dp) { menu() }
                }
            }
        } else ModalBottomSheet(onDismissRequest = { panel = null }) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState())) { menu() }
        }
    }
    when (panel) {
        "chapters" -> if (book.isPdf) PageDialog(book.pages, cursor.index + 1, { panel = null }) {
            panel = null
            vm.playback.play(book, chapter = it, preservePlayIntent = true)
        } else ChapterSheet(book, cursor.index, online, vm, { panel = null }) {
            panel = null; player.seekToQueueItem(it)
        }
        "speed" -> ChoiceDialog("Playback speed", listOf("0.75×", "1×", "1.25×", "1.5×", "1.75×", "2×"), { panel = null }) {
            player.setSpeed(it.removeSuffix("×").toFloat()); panel = null
        }
        "sleep" -> ChoiceDialog("Sleep timer", listOf("Off", "10 minutes", "20 minutes", "30 minutes", "60 minutes", "End of current section"), { panel = null }) {
            val endOfChapter = it.startsWith("End")
            player.setBookChapterSleep(endOfChapter)
            if (!endOfChapter) player.setSleepTimerMinutes(it.substringBefore(' ').toIntOrNull() ?: 0)
            panel = null
        }
        "language" -> BookLanguageDialog(vm, book, cursor.language, cursor.voice, { panel = null }) { target, voice ->
            panel = null
            vm.playback.play(book, language = target, voice = voice, preservePlayIntent = true)
        }
        "readingSettings" -> AlertDialog(onDismissRequest = { panel = null }, title = { Text("Read Along settings") },
            text = { Column {
                ToggleLine("Follow audio", follow ?: reader.follow) { follow = it; vm.library.setFollowOverride(book.id, it) }
                TextButton(onClick = { panel = "style" }) { Text("Reading effect · ${settings.lyricsStyle.displayName}") }
                TextButton(onClick = { panel = "textSize" }) { Text("Text size · ${(settings.lyricsFontScale * 100).toInt()}%") }
                ToggleLine("Theater mode", theater) { theater = it }
            } },
            confirmButton = { TextButton(onClick = { panel = null }) { Text("Done") } },
        )
        "textSize" -> ChoiceDialog("Read Along text size", listOf("85%", "100%", "115%", "130%", "150%"), { panel = "readingSettings" }) {
            onFontScaleChange(it.removeSuffix("%").toFloat() / 100f); panel = "readingSettings"
        }
        "style" -> LyricsStyleDialog(settings.lyricsStyle, { onStyleChange(it); panel = "readingSettings" }, { panel = null })
        "offline" -> {
            val estimate by androidx.compose.runtime.produceState<Long?>(null, book.id, cursor.language, cursor.voice) {
                if (book.isPdf) value = vm.library.offlineEstimate(book, cursor.language, cursor.voice)
            }
            OfflineDialog(book, online, { panel = null }, estimate) { wifi, charging ->
                vm.download(book, null, cursor.language, cursor.voice, wifi, charging); panel = null
            }
        }
        "bookmarks" -> {
            val flow = remember(book.id) { vm.library.bookmarks(book.id) }
            val entries by flow.collectAsStateWithLifecycle(emptyList<BookBookmark>())
            AlertDialog(onDismissRequest = { panel = null }, title = { Text("Bookmarks") },
                text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (entries.isEmpty()) Text("No bookmarks yet.")
                    entries.forEach { mark ->
                        TextButton(onClick = {
                            panel = null
                            val same = vm.library.variant(cursor.language, cursor.voice) == savedBookVariant(mark.variant)
                            val piece = savedPassagePiece(mark.variant)
                            vm.playback.play(book, chapter = mark.section,
                                position = mark.positionMs.takeIf { same || !book.isPdf },
                                language = cursor.language, voice = cursor.voice,
                                paragraph = mark.paragraph.takeIf { book.isPdf && (!same || piece != null) },
                                preservePlayIntent = true, restorePiece = piece.takeIf { same })
                        }) { Text("${book.sectionTitle(mark.section)} · ${bookTime(mark.positionMs)}") }
                    }
                } },
                confirmButton = { TextButton(onClick = { panel = null }) { Text("Close") } },
            )
        }
        "author" -> BookAuthorScreen(book, books, onDismiss = { panel = null }, onOpenBook = {
            panel = null; read = false; onCollapse(); onOpenBook(it)
        })
    }
    val message = error ?: notice ?: "Bookmark added".takeIf { bookmarked }
    if (message != null && !read) AlertDialog(onDismissRequest = {
        vm.dismissMessage(); bookmarked = false
    }, title = { Text("Audiobooks") }, text = { Text(message) }, confirmButton = {
        TextButton(onClick = { vm.dismissMessage(); bookmarked = false }) { Text("OK") }
    })
}
