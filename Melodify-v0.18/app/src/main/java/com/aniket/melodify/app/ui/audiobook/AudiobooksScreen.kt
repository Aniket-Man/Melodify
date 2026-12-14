package com.aniket.melodify.app.ui.audiobook

import android.speech.tts.Voice
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import coil.compose.AsyncImage
import com.aniket.melodify.app.data.audiobook.Audiobook
import com.aniket.melodify.app.data.audiobook.BookBookmark
import com.aniket.melodify.app.data.audiobook.BookProgress
import com.aniket.melodify.app.ui.common.ExpressiveHeader
import com.aniket.melodify.app.ui.player.LocalMiniPlayerScrollClearance
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AudiobooksScreen(
    onBack: () -> Unit,
    initialPane: String = "Library",
    viewModel: AudiobooksViewModel = hiltViewModel(),
) {
    val books by viewModel.books.collectAsStateWithLifecycle()
    val progress by viewModel.progress.collectAsStateWithLifecycle()
    val work by viewModel.work.collectAsStateWithLifecycle()
    val online by viewModel.online.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val preparing by viewModel.playback.preparing.collectAsStateWithLifecycle()
    val catalog by viewModel.catalog.collectAsStateWithLifecycle()
    val covers by viewModel.covers.collectAsStateWithLifecycle()
    val draft by viewModel.draft.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val playbackError by viewModel.playback.error.collectAsStateWithLifecycle()

    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var pane by rememberSaveable { mutableStateOf(initialPane.takeIf { it == "Downloads" } ?: "Library") }
    var search by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var resultQuery by remember { mutableStateOf("") }
    var pickerId by rememberSaveable { mutableStateOf<String?>(null) }
    var pickerEditsDraft by rememberSaveable { mutableStateOf(false) }
    var overflow by remember { mutableStateOf(false) }
    var confirm by rememberSaveable { mutableStateOf<String?>(null) }

    val detail = books.firstOrNull { it.id == selectedId }
    val progressById = remember(progress) { progress.associateBy(BookProgress::bookId) }
    val catalogBooks = books.filterNot(Audiobook::isPdf)
    val bookmarked: Flow<List<BookBookmark>> = remember(detail?.id) {
        detail?.let { viewModel.library.bookmarks(it.id) } ?: flowOf(emptyList())
    }
    val bookmarks by bookmarked.collectAsState(initial = emptyList())
    val pickPdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val relink = books.firstOrNull { it.id == pickerId }
            if (relink != null) viewModel.relink(relink, uri) else viewModel.pickPdf(uri)
        }
        pickerId = null
    }
    val pickCover = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val book = if (pickerEditsDraft) draft?.book else books.firstOrNull { it.id == pickerId }
            if (book != null) viewModel.pickCover(book, uri, pickerEditsDraft)
        }
        pickerId = null
    }
    val config = androidx.compose.ui.platform.LocalConfiguration.current
    val compactActions = config.screenWidthDp < 390 || config.fontScale > 1.25f
    val libraryActions: @Composable () -> Unit = {
        IconButton(onClick = { search = !search; pane = "Library"; if (!search) query = "" }) {
            Icon(Icons.Rounded.Search, "Search audiobooks")
        }
        TextButton(onClick = { pickerId = null; pickPdf.launch(arrayOf("application/pdf")) }) {
            Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
            Text("Add PDF", maxLines = 1, softWrap = false)
        }
    }
    val back: () -> Unit = {
        when {
            detail != null -> selectedId = null
            search -> { search = false; query = "" }
            pane != "Library" -> pane = "Library"
            else -> onBack()
        }
    }
    BackHandler(detail != null || search || pane != "Library", onBack = back)
    LaunchedEffect(online) { if (online) viewModel.refresh() }
    LaunchedEffect(query) { delay(270); resultQuery = query.trim().lowercase(Locale.ROOT) }

    Scaffold(
        topBar = {
            ExpressiveHeader(
                title = if (detail != null) "Book details" else if (pane != "Library") pane else "Audiobooks",
                onBack = back,
                bottomContent = if (detail == null && compactActions) {
                    {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.End) {
                            libraryActions()
                        }
                    }
                } else null,
                actions = {
                    if (detail == null) {
                        if (!compactActions) libraryActions()
                    } else {
                        Box {
                            IconButton(onClick = { overflow = true }) {
                                Icon(Icons.Rounded.MoreVert, "Book options")
                            }
                            DropdownMenu(expanded = overflow, onDismissRequest = { overflow = false }) {
                                DropdownMenuItem(text = { Text("Edit book details") }, onClick = {
                                    overflow = false
                                    viewModel.edit(detail)
                                })
                                DropdownMenuItem(text = { Text("Change cover") }, onClick = {
                                    overflow = false
                                    pickerId = detail.id
                                    pickerEditsDraft = false
                                    pickCover.launch(arrayOf("image/*"))
                                })
                                if (detail.isPdf) {
                                    DropdownMenuItem(text = { Text("Find PDF again") }, onClick = {
                                        overflow = false
                                        pickerId = detail.id
                                        pickPdf.launch(arrayOf("application/pdf"))
                                    })
                                }
                                DropdownMenuItem(text = { Text("Remove offline audio") }, onClick = {
                                    overflow = false
                                    confirm = "offline"
                                })
                                if (detail.isPdf) {
                                    DropdownMenuItem(text = { Text("Remove imported book") }, onClick = {
                                        overflow = false
                                        confirm = "import"
                                    })
                                }
                            }
                        }
                    }
                },
            )
        },
    ) { insets ->
        if (detail != null) {
            BookDetails(
                viewModel, detail, progressById[detail.id], bookmarks, work, online, preparing,
                Modifier.padding(insets),
            )
        } else {
            val visibleBooks = books.filter {
                resultQuery.isBlank() || "${it.title} ${it.author}".lowercase(Locale.ROOT).contains(resultQuery)
            }
            val continueBook = progress.firstNotNullOfOrNull { saved ->
                books.firstOrNull { it.id == saved.bookId &&
                    (saved.positionMs > 0L || saved.section > it.firstReadablePage) }
                    ?.let { it to saved }
            }
            val downloaded by androidx.compose.runtime.produceState(emptyList<Audiobook>(), books, work, progress) {
                value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    books.filter { book ->
                        val (language, voice) = book.listenVariant(progressById[book.id])
                        (0 until book.sectionCount).any { viewModel.library.downloaded(book, it, language, voice) }
                    }
                }
            }
            val bottom = LocalMiniPlayerScrollClearance.current
            LazyColumn(Modifier.fillMaxSize().padding(insets), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (search) {
                    item {
                        OutlinedTextField(
                            value = query, onValueChange = { query = it }, singleLine = true,
                            label = { Text("Book title or author") }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        )
                    }
                }
                if (!online) item { SectionNote("You’re offline. Your PDFs and downloaded chapters are available here.") }
                if (preparing) item { PreparationStatus("Preparing narration…", viewModel.playback::cancelPreparation) }
                if (pane == "Library" && resultQuery.isBlank()) {
                    if (continueBook != null) {
                        item {
                            ContinueCard(continueBook.first, continueBook.second) {
                                viewModel.playback.play(continueBook.first)
                            }
                        }
                    }
                    item {
                        FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(false, { pane = "Downloads" }, label = { Text("Downloads") })
                            FilterChip(false, { pane = "History" }, label = { Text("History") })
                        }
                    }
                }
                when (pane) {
                    "Downloads" -> {
                        val shown = (downloaded + books.filter { viewModel.activeWork(it, work) != null }).distinctBy(Audiobook::id)
                        if (shown.isEmpty()) item { SectionNote("No downloads yet. Open a book to save audio for offline listening.") }
                        items(shown, key = Audiobook::id) { book ->
                            BookRow(book, workLabel(viewModel.activeWork(book, work)) ?: "Offline audio", { selectedId = book.id })
                        }
                    }
                    "History" -> {
                        if (progress.isEmpty()) item { SectionNote("Books you play appear here.") }
                        items(progress, key = BookProgress::bookId) { saved ->
                            books.firstOrNull { it.id == saved.bookId }?.let { book ->
                                BookRow(book, book.sectionTitle(saved.section.coerceIn(0, book.sectionCount - 1)), { selectedId = book.id })
                            }
                        }
                    }
                    else -> {
                        val pdfs = visibleBooks.filter(Audiobook::isPdf)
                        item { SectionTitle("My PDFs") }
                        if (pdfs.isEmpty()) {
                            item {
                                SectionNote(if (resultQuery.isBlank()) "No PDFs yet." else "No PDFs match your search.")
                                if (resultQuery.isBlank()) TextButton(
                                    onClick = { pickerId = null; pickPdf.launch(arrayOf("application/pdf")) },
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                ) { Text("Add PDF") }
                            }
                        }
                        items(pdfs, key = Audiobook::id) { book -> BookRow(book, "PDF narration", { selectedId = book.id }) }
                        item { SectionTitle("LibriVox Classics") }
                        if (catalog.isNotBlank()) item {
                            SectionNote(catalog)
                            if (online && !catalog.startsWith("Loading")) TextButton(
                                onClick = { viewModel.refresh(force = true) },
                                modifier = Modifier.padding(horizontal = 12.dp),
                            ) { Text("Retry") }
                        }
                        if (catalog.isBlank() && catalogBooks.isEmpty()) {
                            item { SectionNote(if (online) "No editions available." else "Connect to load the catalog.") }
                        } else if (visibleBooks.none { !it.isPdf } && resultQuery.isNotBlank()) {
                            item { SectionNote("No LibriVox titles match your search.") }
                        }
                        items(visibleBooks.filterNot(Audiobook::isPdf), key = Audiobook::id) { book ->
                            BookRow(book, "LibriVox recording", { selectedId = book.id })
                        }
                    }
                }
                item { Spacer(Modifier.height(bottom + 24.dp)) }
            }
        }
    }

    if (draft != null) {
        EditBookSheet(
            draft = requireNotNull(draft), busy = busy,
            onDismiss = viewModel::closeDraft,
            onCover = { pickerEditsDraft = true; pickCover.launch(arrayOf("image/*")) },
            onCoverLookup = viewModel::findCovers,
            onScan = viewModel::setupScanning,
            onSave = { book, play -> viewModel.saveDraft(book, play) { selectedId = it.id } },
            voicePreview = viewModel::preview,
            listVoices = viewModel.library::voices,
        )
    }
    if (covers.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = viewModel::clearCovers,
            title = { Text("Choose an Open Library cover") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    covers.forEach { choice ->
                        TextButton(onClick = { viewModel.useCover(choice) }) {
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                AsyncImage(
                                    model = choice.url.toString(),
                                    contentDescription = null,
                                    modifier = Modifier.size(46.dp, 64.dp),
                                )
                                Text(listOf(choice.title, choice.author).filter(String::isNotBlank).joinToString(" · "))
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = viewModel::clearCovers) { Text("Keep current cover") } },
        )
    }
    if (busy && draft == null) {
        AlertDialog(
            onDismissRequest = viewModel::cancel,
            title = { Text("Working on your book") },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth()) },
            confirmButton = { TextButton(onClick = viewModel::cancel) { Text("Cancel") } },
        )
    }
    (message ?: playbackError)?.let { text ->
        AlertDialog(
            onDismissRequest = viewModel::dismissMessage,
            title = { Text("Audiobooks") },
            text = { Text(text) },
            confirmButton = { TextButton(onClick = viewModel::dismissMessage) { Text("OK") } },
        )
    }
    if (confirm != null && detail != null) {
        val imported = confirm == "import"
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (imported) "Remove imported book?" else "Remove offline audio?") },
            text = { Text(if (imported) "This removes the book and its progress from Melodify. Your original PDF stays where it is."
                else "This frees storage and keeps your bookmarks and listening progress.") },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    if (imported) viewModel.delete(detail) { selectedId = null } else viewModel.removeOffline(detail)
                }) { Text("Remove") }
            },
        )
    }
}

@Composable
private fun ContinueCard(book: Audiobook, saved: BookProgress, resume: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.extraLarge,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Continue Listening", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                BookCover(book, Modifier.width(76.dp).aspectRatio(.71f))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(book.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (book.author.isNotBlank()) Text(book.author, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${languageName(book.listenVariant(saved).first)} · ${book.sectionTitle(saved.section.coerceIn(0, book.sectionCount - 1))}",
                        style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (saved.durationMs > 0) LinearProgressIndicator(
                        progress = { (saved.positionMs.toFloat() / saved.durationMs).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            Button(onClick = resume, modifier = Modifier.align(Alignment.End)) { Text("Resume") }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BookDetails(
    vm: AudiobooksViewModel,
    book: Audiobook,
    saved: BookProgress?,
    bookmarks: List<BookBookmark>,
    work: List<WorkInfo>,
    online: Boolean,
    preparing: Boolean,
    modifier: Modifier = Modifier,
) {
    var downloadIndex by rememberSaveable(book.id) { mutableStateOf<Int?>(null) }
    var askDownload by rememberSaveable(book.id) { mutableStateOf(false) }
    var languageDialog by rememberSaveable(book.id) { mutableStateOf(false) }
    var pageDialog by rememberSaveable(book.id) { mutableStateOf(false) }
    val (language, voice) = book.listenVariant(saved)
    val active = vm.activeWork(book, work)
    val failed = work.firstOrNull { book.id in it.tags && it.state == WorkInfo.State.FAILED }
    val start = (saved?.section ?: book.firstReadablePage).coerceIn(0, book.sectionCount - 1)
    val visible = if (book.isPdf) {
        (book.headings.map { it.page } + listOf(0, start)).distinct().sorted()
    } else (0 until book.sectionCount).toList()
    val bottom = LocalMiniPlayerScrollClearance.current
    LazyColumn(modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BookCover(book, Modifier.width(132.dp).aspectRatio(.71f))
                Text(book.title, style = MaterialTheme.typography.headlineSmall)
                if (book.author.isNotBlank()) Text(book.author, style = MaterialTheme.typography.titleMedium)
                Text(if (book.isPdf) "PDF narration · ${languageName(language)}"
                    else "LibriVox recording · ${languageName(language)}", style = MaterialTheme.typography.labelLarge)
                if (book.isPdf && language != book.language) {
                    Text("Automatically translated by Google Translate", style = MaterialTheme.typography.bodySmall)
                }
                val readers = book.sections.map { it.reader }.filter(String::isNotBlank).distinct()
                if (!book.isPdf && readers.size == 1) Text("Read by ${readers.single()}")
                if (book.isPdf) Text("${book.pages} pages · ${voiceLabel(voice)}")
                book.durationMs?.let { Text(bookTime(it)) }
                if (saved != null) Text("Last played ${book.sectionTitle(start)} · ${bookTime(saved.positionMs)}", style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !preparing && (book.isPdf || online || vm.library.downloaded(book, start)),
                        onClick = { vm.playback.play(book) },
                    ) { Text(if (saved == null) "Play" else "Resume") }
                    TextButton(enabled = active == null && (book.isPdf || online),
                        onClick = { downloadIndex = null; askDownload = true },
                    ) { Text(if (book.isPdf) "Prepare offline" else "Download recording") }
                }
                if (book.isPdf) TextButton(onClick = { languageDialog = true }) { Text("Narration language and voice") }
            }
        }
        if (preparing) item { PreparationStatus("Preparing narration…", vm.playback::cancelPreparation) }
        if (active != null) item { PreparationStatus(workLabel(active).orEmpty(), { vm.cancelOffline(book) }) }
        if (failed != null && active == null) item {
            SectionNote(failed.outputData.getString("error") ?: "Offline preparation needs attention.")
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                SectionTitle(if (book.isPdf) "Pages" else "Chapters")
                if (book.isPdf) TextButton(onClick = { pageDialog = true }) { Text("Go to page") }
            }
        }
        items(visible, key = { it }) { index ->
            val downloaded = vm.library.downloaded(book, index, language, voice)
            val section = book.sections.getOrNull(index)
            val detail = listOfNotNull(
                section?.reader?.takeIf(String::isNotBlank), section?.durationMs?.let(::bookTime),
                "Offline".takeIf { downloaded },
            ).joinToString(" · ")
            ListItem(
                headlineContent = { Text(book.sectionTitle(index)) },
                supportingContent = detail.takeIf(String::isNotBlank)?.let { { Text(it) } },
                modifier = Modifier.clickable(enabled = book.isPdf || online || downloaded) { vm.playback.play(book, chapter = index) },
                trailingContent = if (!book.isPdf && online && !downloaded && active == null) {
                    { TextButton(onClick = { downloadIndex = index; askDownload = true }) { Text("Download") } }
                } else null,
            )
        }
        item { SectionTitle("Bookmarks") }
        if (bookmarks.isEmpty()) item { SectionNote("Add a bookmark from the audiobook player.") }
        items(bookmarks, key = BookBookmark::id) { bookmark ->
            val sameVoice = bookmark.variant == vm.library.variant(language, voice)
            ListItem(
                headlineContent = { Text(book.sectionTitle(bookmark.section)) },
                supportingContent = { Text(bookTime(bookmark.positionMs)) },
                modifier = Modifier.clickable(enabled = book.isPdf || online || vm.library.downloaded(book, bookmark.section)) {
                    vm.playback.play(book, chapter = bookmark.section,
                        position = bookmark.positionMs.takeIf { sameVoice || !book.isPdf },
                        paragraph = bookmark.paragraph.takeIf { book.isPdf && !sameVoice })
                },
                trailingContent = { TextButton(onClick = { vm.removeBookmark(bookmark) }) { Text("Remove") } },
            )
        }
        item { Spacer(Modifier.height(bottom + 24.dp)) }
    }
    if (pageDialog) PageDialog(book.pages, start + 1, { pageDialog = false }) {
        pageDialog = false
        vm.playback.play(book, chapter = it)
    }
    if (languageDialog) {
        BookLanguageDialog(vm, book, language, voice, { languageDialog = false }) { target, selectedVoice ->
            languageDialog = false
            vm.playback.play(book, language = target, voice = selectedVoice)
        }
    }
    if (askDownload) {
        OfflineDialog(book, online, { askDownload = false }) { wifi, charging ->
            askDownload = false
            vm.download(book, downloadIndex, language, voice, wifi, charging)
        }
    }
}

@Composable
internal fun BookCover(book: Audiobook, modifier: Modifier = Modifier) {
    Surface(modifier = modifier.clip(MaterialTheme.shapes.medium), color = MaterialTheme.colorScheme.secondaryContainer) {
        if (book.cover != null) {
            AsyncImage(
                model = book.cover, contentDescription = null,
                contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(Modifier.fillMaxSize().padding(8.dp), contentAlignment = Alignment.Center) {
                Text(book.title, style = MaterialTheme.typography.labelMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun BookRow(book: Audiobook, source: String, onClick: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        headlineContent = { Text(book.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(listOf(book.author, source).filter(String::isNotBlank).joinToString(" · "), maxLines = 2) },
        leadingContent = { BookCover(book, Modifier.size(48.dp, 68.dp)) },
    )
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp), style = MaterialTheme.typography.titleLarge)
}

@Composable
private fun SectionNote(text: String) {
    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun PreparationStatus(text: String, cancel: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        Text(text, Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = cancel) { Text("Cancel") }
    }
}

private fun workLabel(info: WorkInfo?): String? {
    if (info == null) return null
    val progress = info.progress
    val total = progress.getInt("total", 0)
    val done = progress.getInt("done", 0)
    val bytes = progress.getLong("bytes", 0)
    val bytesTotal = progress.getLong("chapterBytes", -1)
    val page = progress.getInt("page", 0)
    return when {
        info.state == WorkInfo.State.ENQUEUED -> "Waiting for download or preparation conditions"
        total == 0 -> "Preparing offline audio…"
        bytesTotal > 0 -> "$done / $total sections · ${bytes * 100 / bytesTotal}% of this chapter"
        bytes > 0 -> "$done / $total sections · ${bytes / 1024} KB of this chapter"
        else -> "$done / $total sections · Preparing section $page"
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun EditBookSheet(
    draft: BookDraft,
    busy: Boolean,
    onDismiss: () -> Unit,
    onCover: () -> Unit,
    onCoverLookup: (Audiobook) -> Unit,
    onScan: (Audiobook) -> Unit,
    onSave: (Audiobook, Boolean) -> Unit,
    voicePreview: (String, Voice?) -> Unit,
    listVoices: suspend (String) -> List<Voice>,
) {
    val book = draft.book
    var title by rememberSaveable(book.id) { mutableStateOf(book.title) }
    var author by rememberSaveable(book.id) { mutableStateOf(book.author) }
    var source by rememberSaveable(book.id) { mutableStateOf(book.language) }
    var isbn by rememberSaveable(book.id) { mutableStateOf(book.isbn) }
    var voiceName by rememberSaveable(book.id) { mutableStateOf(book.voice) }
    val voices = rememberVoices(source, listVoices)
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(if (draft.existing) "Edit book details" else "Read My PDF", style = MaterialTheme.typography.headlineSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                BookCover(book.copy(title = title), Modifier.size(55.dp, 78.dp))
                TextButton(onClick = onCover, enabled = !busy) { Text("Change cover") }
            }
            if (book.isPdf) {
                TextButton(
                    onClick = { onCoverLookup(book.copy(title = title, author = author, isbn = isbn)) },
                    enabled = !busy,
                ) { Text("Find cover online") }
                Text("Sends only the title and author or ISBN to Open Library. Your PDF stays on this device.",
                    style = MaterialTheme.typography.bodySmall)
            }
            OutlinedTextField(title, { title = it.take(180) }, label = { Text("Title") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(author, { author = it.take(180) }, label = { Text("Author") }, modifier = Modifier.fillMaxWidth())
            if (book.isPdf) {
                Text("${book.pages} pages", style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(isbn, { isbn = it.take(24) }, label = { Text("ISBN (optional)") }, modifier = Modifier.fillMaxWidth())
                Text("Original language", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (tag in listOf("en", "hi", "bn")) {
                        FilterChip(source == tag, { source = tag; voiceName = null }, label = { Text(languageName(tag)) })
                    }
                }
                OutlinedTextField(
                    source, { source = it.take(20); voiceName = null }, singleLine = true,
                    label = { Text("Language code") }, supportingText = { Text("For example, en, hi, bn, or fr.") },
                )
                VoicePicker(voices, voiceName, { voiceName = it }, { voicePreview(source, it) })
                if (source.trim().lowercase().substringBefore("-") in listOf("en", "hi", "bn")) {
                    TextButton(onClick = { onScan(book.copy(language = source.trim())) }, enabled = !busy) {
                        Text("Set up PDF scanning")
                    }
                    Text("Downloads the scan pack once. Text recognition runs on this device.",
                        style = MaterialTheme.typography.bodySmall)
                }
                if (!draft.existing) {
                    if (draft.preview.isBlank()) Text("No selectable text found in the first pages. Pick the original language and set up PDF scanning, or start from another page.")
                    else {
                        Text("Text preview", style = MaterialTheme.typography.titleSmall)
                        Text(draft.preview, style = MaterialTheme.typography.bodySmall, maxLines = 6, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !busy, onClick = {
                    onSave(book.copy(title = title, author = author, language = source, isbn = isbn, voice = voiceName), false)
                }) { Text("Save book") }
                if (!draft.existing) TextButton(enabled = !busy && voices.isNotEmpty(), onClick = {
                    onSave(book.copy(
                        title = title, author = author, language = source, isbn = isbn,
                        voice = voiceName ?: voices.firstOrNull()?.name,
                    ), true)
                }) { Text("Start reading") }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BookLanguageDialog(
    vm: AudiobooksViewModel,
    book: Audiobook,
    currentLanguage: String,
    currentVoice: String?,
    dismiss: () -> Unit,
    play: (String, String?) -> Unit,
) {
    var target by rememberSaveable(book.id) { mutableStateOf(currentLanguage) }
    var chosen by rememberSaveable(book.id) { mutableStateOf(currentVoice) }
    var wifiOnly by rememberSaveable { mutableStateOf(true) }
    val busy by vm.busy.collectAsStateWithLifecycle()
    val voices = rememberVoices(target, vm.library::voices)
    AlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text("Narration language") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(target == book.language, { target = book.language; chosen = book.voice }, label = { Text("Original") })
                    for (tag in listOf("en", "hi", "bn").filter { it != book.language }) {
                        FilterChip(target == tag, { target = tag; chosen = null }, label = { Text(languageName(tag)) })
                    }
                }
                VoicePicker(voices, chosen, { chosen = it }, { vm.preview(target, it) })
                if (target != book.language) {
                    Text("Google Translate runs on your device. A language pack may need a download of around 30 MB per language.")
                    ToggleLine("Download packs on Wi-Fi only", wifiOnly) { wifiOnly = it }
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        },
        dismissButton = { TextButton(onClick = { if (busy) vm.cancel() else dismiss() }) { Text("Cancel") } },
        confirmButton = {
            TextButton(enabled = !busy && voices.isNotEmpty(), onClick = {
                val voice = chosen ?: voices.firstOrNull()?.name
                if (target == book.language) play(target, voice)
                else vm.models(book, target, wifiOnly) { play(target, voice) }
            }) { Text(if (target == book.language) "Use voice" else "Translate with Google") }
        },
    )
}

@Composable
internal fun rememberVoices(language: String, list: suspend (String) -> List<Voice>): List<Voice> {
    var voices by remember(language) { mutableStateOf(emptyList<Voice>()) }
    LaunchedEffect(language) {
        if (language.isNotBlank()) {
            voices = try { list(language) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { emptyList() }
        }
    }
    return voices
}

internal fun voiceLabel(voice: String?): String = voice?.takeIf(String::isNotBlank) ?: "Installed offline voice"

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VoicePicker(voices: List<Voice>, selection: String?, onSelect: (String?) -> Unit, preview: (Voice?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val selected = if (selection == null) voices.firstOrNull() else voices.firstOrNull { it.name == selection }
    val context = androidx.compose.ui.platform.LocalContext.current
    if (selected == null) {
        Text("No matching offline voice is installed.")
        TextButton(onClick = {
            val intent = android.content.Intent("com.android.settings.TTS_SETTINGS")
            try {
                context.startActivity(intent)
            } catch (_: android.content.ActivityNotFoundException) {
                context.startActivity(android.content.Intent(android.provider.Settings.ACTION_SETTINGS))
            }
        }) { Text("Open voice settings") }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box {
            TextButton(onClick = { open = true }, enabled = voices.isNotEmpty()) {
                Text(selected?.locale?.getDisplayName(Locale.getDefault()) ?: "Choose voice")
            }
            DropdownMenu(open, { open = false }) {
                voices.forEach { voice ->
                    DropdownMenuItem(
                        text = { Text("${voice.locale.getDisplayName(Locale.getDefault())} · ${voice.name}") },
                        onClick = { onSelect(voice.name); open = false },
                    )
                }
            }
        }
        TextButton(enabled = selected != null, onClick = { preview(selected) }) { Text("Preview voice") }
    }
}

@Composable
internal fun PageDialog(pages: Int, initial: Int, dismiss: () -> Unit, onPage: (Int) -> Unit) {
    var page by rememberSaveable { mutableStateOf(initial.toString()) }
    val target = page.toIntOrNull()?.takeIf { it in 1..pages }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Go to page") },
        text = { OutlinedTextField(page, { page = it.filter(Char::isDigit).take(5) }, singleLine = true, label = { Text("Page 1–$pages") }) },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
        confirmButton = { TextButton(enabled = target != null, onClick = { target?.let { onPage(it - 1) } }) { Text("Go") } },
    )
}

@Composable
private fun OfflineDialog(book: Audiobook, online: Boolean, dismiss: () -> Unit, download: (Boolean, Boolean) -> Unit) {
    var wifi by rememberSaveable { mutableStateOf(true) }
    var charging by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(if (book.isPdf) "Prepare offline narration" else "Download audio") },
        text = {
            Column {
                Text(if (book.isPdf) "Melodify prepares the selected narration language and keeps finished pages on this device."
                    else if (online) "Finished chapters stay available offline." else "The download will wait for a connection.")
                if (!book.isPdf) ToggleLine("Wi-Fi only", wifi) { wifi = it }
                ToggleLine("Only while charging", charging) { charging = it }
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
        confirmButton = { TextButton(onClick = { download(wifi, charging) }) { Text("Start") } },
    )
}

@Composable
internal fun ToggleLine(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
