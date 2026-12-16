package com.aniket.melodify.app.ui.audiobook

import com.aniket.melodify.app.data.audiobook.BookOfflinePlan
import com.aniket.melodify.app.data.audiobook.OfflinePhase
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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.background
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import coil.compose.AsyncImage
import com.aniket.melodify.app.data.audiobook.savedPassagePiece
import com.aniket.melodify.app.data.audiobook.savedBookVariant
import com.aniket.melodify.app.data.audiobook.Audiobook
import com.aniket.melodify.app.data.audiobook.BookBookmark
import com.aniket.melodify.app.data.audiobook.BookProgress
import com.aniket.melodify.app.data.audiobook.LibriVox
import com.aniket.melodify.app.data.audiobook.relatedByAuthor
import com.aniket.melodify.app.ui.common.ExpressiveHeader
import com.aniket.melodify.app.ui.common.GlassHeaderLayout
import com.aniket.melodify.app.ui.theme.isLiquidGlassBackdropSupported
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
    onSearch: () -> Unit = {},
    onBrowse: () -> Unit = {},
    initialPane: String = "Library",
    initialBookId: String? = null,
    viewModel: AudiobooksViewModel = hiltViewModel(),
) {
    val books by viewModel.books.collectAsStateWithLifecycle()
    val progress by viewModel.progress.collectAsStateWithLifecycle()
    val work by viewModel.work.collectAsStateWithLifecycle()
    val plans by viewModel.offlinePlans.collectAsStateWithLifecycle()
    val online by viewModel.online.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val copyProgress by viewModel.copyProgress.collectAsStateWithLifecycle()
    val preparing by viewModel.playback.preparing.collectAsStateWithLifecycle()
    val catalog by viewModel.catalog.collectAsStateWithLifecycle()
    val covers by viewModel.covers.collectAsStateWithLifecycle()
    val draft by viewModel.draft.collectAsStateWithLifecycle()
    val pdfStart by viewModel.pdfStart.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val playbackError by viewModel.playback.error.collectAsStateWithLifecycle()

    var selectedId by rememberSaveable { mutableStateOf(initialBookId) }
    val openedFromHome = initialBookId != null
    var bookTrail by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val detailScrollState = rememberSaveableStateHolder()
    var importOpened by rememberSaveable { mutableStateOf(false) }
    var pane by rememberSaveable { mutableStateOf(initialPane.takeIf { it == "Downloads" } ?: "Library") }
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
    val libraryActions: @Composable () -> Unit = {
        IconButton(onClick = onSearch) {
            Icon(Icons.Rounded.Search, "Search audiobooks")
        }
    }
    val importPdf = {
        pickerId = null
        pickPdf.launch(arrayOf("application/pdf"))
    }
    LaunchedEffect(initialPane) {
        if (initialPane == "Import" && !importOpened) {
            importOpened = true
            importPdf()
        }
    }
    val back: () -> Unit = {
        when {
            bookTrail.isNotEmpty() -> {
                selectedId = bookTrail.last()
                bookTrail = ArrayList(bookTrail.dropLast(1))
            }
            openedFromHome -> onBack()
            detail != null -> selectedId = null
            pane != "Library" -> pane = "Library"
            else -> onBack()
        }
    }
    BackHandler(detail != null || openedFromHome || pane != "Library", onBack = back)
    LaunchedEffect(online, initialBookId) { if (initialBookId == null) viewModel.refresh(fetchOnline = online) }

    GlassHeaderLayout(
        modifier = Modifier.fillMaxSize(),
        header = { headerModifier, backdrop ->
            ExpressiveHeader(
                modifier = headerModifier,
                backdrop = backdrop,
                title = detail?.title ?: if (pane != "Library") pane else "Audiobooks",
                subtitle = detail?.author?.takeIf(String::isNotBlank),
                onBack = back,
                actions = {
                    if (detail == null) {
                        libraryActions()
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
    ) { headerInset ->
        if (detail != null) {
            val related = remember(detail, books) { relatedByAuthor(detail, books) }
            detailScrollState.SaveableStateProvider(detail.id) {
                BookDetails(
                    viewModel, detail, progressById[detail.id], bookmarks, work, online, preparing,
                    headerInset = headerInset,
                    related = related,
                    allBooks = books,
                    onOpenRelated = { next ->
                        if (next != detail.id) {
                            bookTrail = ArrayList(bookTrail + detail.id)
                            selectedId = next
                        }
                    },
                )
            }
        } else {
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
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = headerInset), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!online) item { SectionNote("You’re offline. Your PDFs and downloaded chapters are available here.") }
                if (preparing) item { PreparationStatus("Preparing narration…", viewModel.playback::cancelPreparation) }
                if (pane == "Library") {
                    if (continueBook != null) {
                        item {
                            ContinueCard(continueBook.first, continueBook.second) {
                                viewModel.startReading(continueBook.first)
                            }
                        }
                    }
                    item {
                        FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(false, onBrowse, label = { Text("Browse LibriVox") })
                            FilterChip(false, { pane = "Downloads" }, label = { Text("Downloads") })
                            FilterChip(false, { pane = "History" }, label = { Text("History") })
                        }
                    }
                }
                when (pane) {
                    "Downloads" -> {
                        val shown = (downloaded + books.filter { viewModel.activeWork(it, work) != null || it.id in plans }).distinctBy(Audiobook::id)
                        if (shown.isEmpty()) item { SectionNote("No downloads yet. Open a book to save audio for offline listening.") }
                        items(shown, key = Audiobook::id) { book ->
                            BookRow(book, offlineLabel(plans[book.id], work) ?: workLabel(viewModel.activeWork(book, work)) ?: "Offline audio",
                                { selectedId = book.id })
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
                        val pdfs = books.filter(Audiobook::isPdf)
                        item {
                            Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.weight(1f)) { SectionTitle("My PDFs") }
                                TextButton(onClick = importPdf) { Text("Import PDF") }
                            }
                        }
                        if (pdfs.isEmpty()) {
                            item {
                                SectionNote("No PDFs yet.")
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
                        }
                        items(books.filterNot(Audiobook::isPdf), key = Audiobook::id) { book ->
                            BookRow(book, "LibriVox recording", { selectedId = book.id })
                        }
                    }
                }
                item { Spacer(Modifier.height(bottom + 24.dp)) }
            }
        }
    }

    pdfStart?.let { request ->
        androidx.compose.runtime.key(request.book.id) {
            PdfStartDialog(request.book, viewModel::dismissPdfStart, viewModel::confirmPdfStart)
        }
    }
    if (draft != null) {
        EditBookSheet(
            vm = viewModel,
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
            title = { Text(if (copyProgress != null) "Copying PDF to this device" else "Working on your book") },
            text = {
                val progress = copyProgress
                Column {
                    val total = progress?.total
                    if (progress != null && total != null) {
                        LinearProgressIndicator(progress = { (progress.bytes.toFloat() / total).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth())
                    } else LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (progress != null) Text(android.text.format.Formatter.formatShortFileSize(
                        androidx.compose.ui.platform.LocalContext.current, progress.bytes,
                    ) + " copied")
                }
            },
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
                AudiobookBrowseCover(book, Modifier.width(76.dp).aspectRatio(.71f))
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
    headerInset: Dp,
    related: List<Audiobook>,
    allBooks: List<Audiobook>,
    onOpenRelated: (String) -> Unit,
) {
    var showAuthor by rememberSaveable(book.id) { mutableStateOf(false) }
    if (showAuthor) {
        BookAuthorScreen(book, allBooks, onDismiss = { showAuthor = false }, onOpenBook = {
            showAuthor = false
            onOpenRelated(it)
        }, vm = vm)
    }
    var downloadIndex by rememberSaveable(book.id) { mutableStateOf<Int?>(null) }
    var askDownload by rememberSaveable(book.id) { mutableStateOf(false) }
    var languageDialog by rememberSaveable(book.id) { mutableStateOf(false) }
    var pageDialog by rememberSaveable(book.id) { mutableStateOf(false) }
    val (language, voice) = book.listenVariant(saved)
    val active = vm.activeWork(book, work)
    val plans by vm.offlinePlans.collectAsStateWithLifecycle()
    val plan = plans[book.id]
    val offlinePhase = plan?.let { current ->
        val matching = work.firstOrNull { current.token in it.tags }
        when {
            current.phase == OfflinePhase.PAUSED || current.phase == OfflinePhase.CANCELLED -> current.phase
            matching?.state == WorkInfo.State.CANCELLED -> OfflinePhase.CANCELLED
            matching?.state == WorkInfo.State.FAILED -> OfflinePhase.BLOCKED
            else -> current.phase
        }
    }
    val estimate by androidx.compose.runtime.produceState<Long?>(null, askDownload, book.id, language, voice) {
        if (askDownload && book.isPdf && downloadIndex == null) value = vm.library.offlineEstimate(book, language, voice)
    }

    val failed = if (plan == null) work.firstOrNull { book.id in it.tags && it.state == WorkInfo.State.FAILED } else null
    val start = (saved?.section ?: book.firstReadablePage).coerceIn(0, book.sectionCount - 1)
    val visible = if (book.isPdf) {
        (book.headings.map { it.page } + listOf(0, start)).distinct().sorted()
    } else (0 until book.sectionCount).toList()
    val bottom = LocalMiniPlayerScrollClearance.current
    val listState = rememberLazyListState()
    val glass = isLiquidGlassBackdropSupported()
    val hasProgress = saved != null && (saved.positionMs > 0L || saved.section > book.firstReadablePage)
    val cached by androidx.compose.runtime.produceState(emptySet<Int>(), book, online) {
        value = if (book.isPdf || online) emptySet() else vm.playback.player.cachedBookSections(book)
    }
    val canPlay = !preparing && (book.isPdf || online || start in cached || vm.library.downloaded(book, start, language, voice))
    Box(Modifier.fillMaxSize()) {
        BookSpotlightBackdrop(book, glass) {
            if (listState.firstVisibleItemIndex > 0) Float.MAX_VALUE
            else listState.firstVisibleItemScrollOffset.toFloat()
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = headerInset),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
        item(key = "cover_spotlight") {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                val coverKey = book.cover ?: LibriVox.coverUrl(book.id)
                var coverAspect by remember(book.id, coverKey) { mutableStateOf(2f / 3f) }
                val coverWidth = minOf(158.dp, 237.dp * coverAspect)
                AudiobookBrowseCover(
                    book,
                    Modifier.size(coverWidth, coverWidth / coverAspect),
                    onAspect = { coverAspect = it },
                )
                Text(if (book.isPdf) "MY PDF" else "LIBRIVOX AUDIOBOOK",
                    color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold)
                Text(book.title, style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                if (book.author.isNotBlank()) TextButton(onClick = { showAuthor = true }) {
                    Text(book.author, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
                }
                val readers = remember(book.sections) { book.sections.map { it.reader }.filter(String::isNotBlank).distinct() }
                if (!book.isPdf && readers.isNotEmpty()) Text(
                    if (readers.size == 1) "Read by ${readers.first()}" else "Read by ${readers.size} narrators",
                    textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
                val format = if (book.isPdf) "${book.pages} pages" else "${book.sectionCount} chapters"
                val facts = listOfNotNull(format, book.durationMs?.takeIf { !book.isPdf }?.let(::bookTime),
                    languageName(language)).joinToString(" · ")
                Text(facts, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
                if (hasProgress && saved != null) {
                    if (saved.durationMs > 0) LinearProgressIndicator(
                        progress = { (saved.positionMs.toFloat() / saved.durationMs).coerceIn(0f, 1f) },
                        modifier = Modifier.width(144.dp),
                    )
                    Text("Continue · ${book.sectionTitle(start)}", textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Button(
                    enabled = canPlay,
                    onClick = { vm.startReading(book) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (hasProgress) "Resume" else "Play") }
                if (!canPlay && !preparing) Text("Connect to play this recording.", style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled = active == null && (book.isPdf || online) &&
                        offlinePhase !in setOf(OfflinePhase.PAUSED, OfflinePhase.BLOCKED, OfflinePhase.CANCELLED),
                        onClick = { downloadIndex = null; askDownload = true },
                    ) { Text(if (book.isPdf) "Prepare whole book" else "Download") }
                    if (book.isPdf) TextButton(onClick = { languageDialog = true }) { Text("Language and voice") }
                }
            }
        }
        book.synopsis?.takeIf { !book.isPdf && it.isNotBlank() }?.let { about ->
            item(key = "book_synopsis") {
                var expanded by rememberSaveable { mutableStateOf(false) }
                Column {
                    SectionTitle("About this audiobook")
                    Text(about, modifier = Modifier.padding(horizontal = 16.dp),
                        style = MaterialTheme.typography.bodyMedium, maxLines = if (expanded) Int.MAX_VALUE else 4,
                        overflow = TextOverflow.Ellipsis)
                    if (about.length > 168) TextButton(onClick = { expanded = !expanded }) {
                        Text(if (expanded) "Show less" else "Read more")
                    }
                }
            }
        }
        if (preparing) item { PreparationStatus("Preparing narration…", vm.playback::cancelPreparation) }
        if (plan != null) item(key = "offline_preparation") {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Text(offlineLabel(plan, work).orEmpty(), style = MaterialTheme.typography.bodyMedium)
                plan.problem?.takeIf { offlinePhase == OfflinePhase.BLOCKED }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (plan.total > 0) LinearProgressIndicator(
                    progress = { (plan.done.toFloat() / plan.total).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                )
                Row {
                    if (active != null) {
                        TextButton(onClick = { vm.cancelOffline(book, pause = true) }) { Text("Pause") }
                        TextButton(onClick = { vm.cancelOffline(book) }) { Text("Cancel") }
                    } else if (offlinePhase in setOf(OfflinePhase.PAUSED, OfflinePhase.BLOCKED, OfflinePhase.CANCELLED)) {
                        TextButton(onClick = { vm.resumeOffline(book) }) { Text("Resume preparation") }
                    }
                }
            }
        } else if (active != null) item { PreparationStatus(workLabel(active).orEmpty(), { vm.cancelOffline(book) }) }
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
                "Partly cached".takeIf { !downloaded && index in cached },
            ).joinToString(" · ")
            ListItem(
                headlineContent = { Text(book.sectionTitle(index)) },
                supportingContent = detail.takeIf(String::isNotBlank)?.let { { Text(it) } },
                modifier = Modifier.clickable(enabled = book.isPdf || online || downloaded || index in cached) { vm.playback.play(book, chapter = index) },
                trailingContent = if (!book.isPdf && online && !downloaded && active == null) {
                    { TextButton(onClick = { downloadIndex = index; askDownload = true }) { Text("Download") } }
                } else null,
            )
        }
        if (related.isNotEmpty()) item(key = "same_author") {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                SectionTitle("More by ${book.author}")
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(related, key = Audiobook::id) { suggestion ->
                        Column(
                            Modifier.width(116.dp).clip(MaterialTheme.shapes.medium)
                                .clickable { onOpenRelated(suggestion.id) },
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            AudiobookBrowseCover(suggestion, Modifier.fillMaxWidth().aspectRatio(2f / 3f))
                            Text(suggestion.title, style = MaterialTheme.typography.titleSmall,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        item { SectionTitle("Bookmarks") }
        if (bookmarks.isEmpty()) item { SectionNote("Add a bookmark from the audiobook player.") }
        items(bookmarks, key = BookBookmark::id) { bookmark ->
            val sameVoice = savedBookVariant(bookmark.variant) == vm.library.variant(language, voice)
            val piece = savedPassagePiece(bookmark.variant)
            ListItem(
                headlineContent = { Text(book.sectionTitle(bookmark.section)) },
                supportingContent = { Text(bookTime(bookmark.positionMs)) },
                modifier = Modifier.clickable(enabled = book.isPdf || online || bookmark.section in cached || vm.library.downloaded(book, bookmark.section)) {
                    vm.playback.play(book, chapter = bookmark.section,
                        position = bookmark.positionMs.takeIf { sameVoice || !book.isPdf },
                        paragraph = bookmark.paragraph.takeIf { book.isPdf && (!sameVoice || piece != null) },
                        restorePiece = piece.takeIf { sameVoice })
                },
                trailingContent = { TextButton(onClick = { vm.removeBookmark(bookmark) }) { Text("Remove") } },
            )
        }
        item { Spacer(Modifier.height(bottom + 24.dp)) }
        }
    }
    if (pageDialog) PageDialog(book.pages, start + 1, { pageDialog = false }) {
        pageDialog = false
        vm.playback.play(book, chapter = it)
    }
    if (languageDialog) {
        BookLanguageDialog(vm, book, language, voice, { languageDialog = false }) { target, selectedVoice ->
            languageDialog = false
            vm.startReading(book, language = target, voice = selectedVoice)
        }
    }
    if (askDownload) {
        OfflineDialog(book, online, { askDownload = false }, estimate) { wifi, charging ->
            askDownload = false
            vm.download(book, downloadIndex, language, voice, wifi, charging)
        }
    }
}

@Composable
private fun BookSpotlightBackdrop(book: Audiobook, glass: Boolean, scrollY: () -> Float) {
    val colors = MaterialTheme.colorScheme
    val artwork = book.cover?.takeIf(String::isNotBlank) ?: LibriVox.coverUrl(book.id)
    Box(
        Modifier.fillMaxWidth().height(440.dp).clipToBounds().graphicsLayer {
            val distance = (scrollY() * .65f).coerceIn(0f, size.height)
            translationY = -distance
            alpha = (1f - distance / size.height.coerceAtLeast(1f)).coerceIn(0f, 1f)
        }.background(Brush.verticalGradient(listOf(colors.secondaryContainer, colors.background))),
    ) {
        if (glass && artwork != null) AsyncImage(
            model = artwork, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = 1.12f; scaleY = 1.12f }.blur(24.dp),
        )
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
            0f to colors.background.copy(alpha = .48f),
            .48f to colors.background.copy(alpha = .60f),
            .83f to colors.background.copy(alpha = .94f),
            1f to colors.background,
        )))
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
internal fun AudiobookBrowseCover(
    book: Audiobook,
    modifier: Modifier = Modifier,
    onAspect: ((Float) -> Unit)? = null,
) {
    val artwork = book.cover?.takeIf(String::isNotBlank) ?: LibriVox.coverUrl(book.id)
    var fallback by remember(artwork) { mutableStateOf(true) }
    val theme = MaterialTheme.colorScheme
    val accent = if ((book.id.hashCode() and 1) == 0) theme.primaryContainer else theme.tertiaryContainer
    val coverBrush = remember(theme.surfaceContainerHigh, accent) {
        Brush.verticalGradient(listOf(theme.surfaceContainerHigh, accent))
    }
    Box(
        modifier.clip(MaterialTheme.shapes.medium).background(theme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        if (fallback) {
            Box(Modifier.fillMaxSize().background(coverBrush).padding(8.dp), contentAlignment = Alignment.Center) {
                Text(book.title, style = MaterialTheme.typography.labelMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
        }
        if (artwork != null) {
            AsyncImage(
                model = artwork, contentDescription = null,
                contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize(),
                onLoading = { fallback = true },
                onSuccess = { success ->
                    fallback = false
                    val drawable = success.result.drawable
                    if (drawable.intrinsicWidth > 0 && drawable.intrinsicHeight > 0) {
                        onAspect?.invoke((drawable.intrinsicWidth.toFloat() / drawable.intrinsicHeight).coerceIn(.25f, 4f))
                    }
                },
                onError = { fallback = true },
            )
        }
    }
}

@Composable
private fun BookRow(book: Audiobook, source: String, onClick: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        headlineContent = { Text(book.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(listOf(book.author, source).filter(String::isNotBlank).joinToString(" · "), maxLines = 2) },
        leadingContent = { AudiobookBrowseCover(book, Modifier.size(48.dp, 68.dp)) },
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

private fun offlineLabel(plan: BookOfflinePlan?, work: List<WorkInfo>): String? {
    if (plan == null) return null
    val matching = work.firstOrNull { plan.token in it.tags }
    val status = when {
        plan.phase == OfflinePhase.PAUSED -> "Offline preparation paused"
        plan.phase == OfflinePhase.CANCELLED || matching?.state == WorkInfo.State.CANCELLED -> "Offline preparation cancelled"
        plan.phase == OfflinePhase.BLOCKED || matching?.state == WorkInfo.State.FAILED -> "Offline preparation blocked"
        plan.phase == OfflinePhase.COMPLETED -> "Whole book ready offline"
        matching?.state == WorkInfo.State.ENQUEUED -> "Offline preparation queued"
        plan.phase == OfflinePhase.WAITING -> "Waiting for PDF playback to pause"
        plan.phase == OfflinePhase.PREPARING -> "Preparing offline narration"
        else -> "Offline preparation queued"
    }
    return if (plan.total == 0) status else "$status · ${plan.done} / ${plan.total} pages"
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
    vm: AudiobooksViewModel,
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
    val narrationDefaults by vm.library.readerSettings.collectAsStateWithLifecycle()
    val book = draft.book
    var title by rememberSaveable(book.id) { mutableStateOf(book.title) }
    var author by rememberSaveable(book.id) { mutableStateOf(book.author) }
    var source by rememberSaveable(book.id) { mutableStateOf(book.language) }
    var isbn by rememberSaveable(book.id) { mutableStateOf(book.isbn) }
    var voiceName by rememberSaveable(book.id) { mutableStateOf(book.voice) }
    var coverConsent by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(if (draft.existing) "Edit book details" else "Read My PDF", style = MaterialTheme.typography.headlineSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                AudiobookBrowseCover(book.copy(title = title), Modifier.size(55.dp, 78.dp))
                TextButton(onClick = onCover, enabled = !busy) { Text("Change cover") }
            }
            if (book.isPdf) {
                TextButton(
                    onClick = { coverConsent = true },
                    enabled = !busy,
                ) { Text("Find cover online") }
                Text("Sends only the title and author or ISBN to Open Library. Your PDF stays on this device.",
                    style = MaterialTheme.typography.bodySmall)
            }
            OutlinedTextField(title, { title = it.take(180) }, label = { Text("Title") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(author, { author = it.take(180) }, label = { Text("Author") }, modifier = Modifier.fillMaxWidth())
            var playableVoice: String? = null
            if (book.isPdf) {
                Text("${book.pages} pages", style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(isbn, { isbn = it.take(24) }, label = { Text("ISBN (optional)") }, modifier = Modifier.fillMaxWidth())
                BookLanguagePicker("Original language", source) { source = it; voiceName = null }
                OutlinedTextField(
                    source, { source = it.take(20); voiceName = null }, singleLine = true,
                    label = { Text("Language code") }, supportingText = { Text("For example, en, hi, bn, or fr.") },
                )
                if (source.isNotBlank()) playableVoice = NarrationVoiceSetup(source, voiceName, listVoices,
                    { voiceName = it }, { voicePreview(source, it) })
                if (source.isNotBlank()) {
                    ScanAccessStatus(vm, source)
                    val target = narrationDefaults.language.ifBlank { source }
                    if (target != source) Text("Default narration · ${languageName(target)}")
                    TranslationPackSetup(vm, source, target, showOriginalNote = true, showDownload = false)
                    if (target != source) VoiceAvailability(target, listVoices)
                }
                if (com.aniket.melodify.app.data.audiobook.scanPack(source) != null) {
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
                if (!draft.existing) TextButton(enabled = !busy && source.isNotBlank(), onClick = {
                    onSave(book.copy(
                        title = title, author = author, language = source, isbn = isbn,
                        voice = playableVoice ?: voiceName,
                    ), true)
                }) { Text("Choose starting page") }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
    if (coverConsent) {
        val metadata = book.copy(title = title, author = author, isbn = isbn)
        val request = runCatching {
            com.aniket.melodify.app.data.audiobook.BookCoverLookup.consentDescription(title, author, isbn)
        }
        AlertDialog(
            onDismissRequest = { coverConsent = false },
            title = { Text("Look up a cover") },
            text = { Text(request.getOrNull() ?: request.exceptionOrNull()?.message.orEmpty()) },
            dismissButton = { TextButton(onClick = { coverConsent = false }) { Text("Close") } },
            confirmButton = {
                if (request.isSuccess) TextButton(onClick = { coverConsent = false; onCoverLookup(metadata) }) { Text("Search") }
            },
        )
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
    val rendition = remember(currentVoice) { com.aniket.melodify.app.data.audiobook.PdfRendition.parse(currentVoice) }
    var chosen by rememberSaveable(book.id) { mutableStateOf(rendition.voice.takeUnless { rendition.mithi }) }
    var indic by rememberSaveable(book.id) { mutableStateOf(rendition.indic) }
    var mithi by rememberSaveable(book.id) { mutableStateOf(rendition.mithi) }
    var speaker by rememberSaveable(book.id) { mutableStateOf(rendition.voice.takeIf {
        rendition.mithi
    } ?: if (currentLanguage.startsWith("bn")) "charvi" else "anirban") }
    val reader by vm.library.readerSettings.collectAsStateWithLifecycle()
    val nativeOptions = com.aniket.melodify.app.BuildConfig.NATIVE_AUDIOBOOK_ENGINES
    val indicSupported = com.aniket.melodify.app.data.audiobook.PdfRendition.indicSupports(book.language, target)
    val mithiSupported = com.aniket.melodify.app.data.audiobook.PdfRendition.mithiSupports(target)
    val busy by vm.busy.collectAsStateWithLifecycle()
    val notice by vm.message.collectAsStateWithLifecycle()
    LaunchedEffect(target) { vm.dismissMessage() }
    AlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text("Language and voice") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val languages = (listOf(book.language) +
                    com.aniket.melodify.app.data.audiobook.audiobookLanguageTags).filter(String::isNotBlank).distinct()
                BookLanguagePicker("Read in", target, languages, subtitle = { tag ->
                    when {
                        tag == book.language -> "Original · no translation needed"
                        vm.library.supportsTranslation(book.language, tag) -> "ML Kit translation available"
                        else -> "No ML Kit translation pack"
                    }
                }) { tag ->
                    target = tag
                    chosen = if (tag == book.language) book.voice else null
                    if (!com.aniket.melodify.app.data.audiobook.PdfRendition.indicSupports(book.language, tag)) indic = false
                    if (!com.aniket.melodify.app.data.audiobook.PdfRendition.mithiSupports(tag)) mithi = false
                }
                ScanAccessStatus(vm, book.language)
                if (nativeOptions) {
                    Text("Translation engine", style = MaterialTheme.typography.titleMedium)
                    FilterChip(!indic, { indic = false }, label = { Text("ML Kit") })
                    FilterChip(indic, { indic = true }, enabled = indicSupported, label = { Text("IndicTrans2") })
                    if (!indicSupported) Text("IndicTrans2: English to Hindi or Bengali.",
                        style = MaterialTheme.typography.bodySmall)
                }
                val translationReady = if (nativeOptions && indic && indicSupported) {
                    NativeModelPackControl(com.aniket.melodify.app.data.audiobook.PdfNativeModelInstaller.Pack.TRANSLATION,
                        allowMobile = !reader.wifiOnlyTranslation)
                } else {
                    val readiness = TranslationPackSetup(vm, book.language, target, showOriginalNote = true)
                    readiness == PackReadiness.ORIGINAL || readiness == PackReadiness.INSTALLED
                }
                notice?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (nativeOptions) {
                    Text("Reading voice engine", style = MaterialTheme.typography.titleMedium)
                    FilterChip(!mithi, { mithi = false }, label = { Text("Android voice") })
                    FilterChip(mithi, { mithi = true }, enabled = mithiSupported, label = { Text("Mithi Edge") })
                    if (!mithiSupported) Text("Mithi Edge: Hindi and Bengali.",
                        style = MaterialTheme.typography.bodySmall)
                    if (indic || mithi) ToggleLine("Download packs on Wi-Fi only", reader.wifiOnlyTranslation,
                        vm.library::setTranslationWifiOnly)
                }
                val voiceName = if (nativeOptions && mithi && mithiSupported) {
                    val installed = NativeModelPackControl(com.aniket.melodify.app.data.audiobook.PdfNativeModelInstaller.Pack.VOICE,
                        allowMobile = !reader.wifiOnlyTranslation)
                    if (installed) {
                        var open by remember { mutableStateOf(false) }
                        Box {
                            TextButton(onClick = { open = true }) { Text("Voice · ${speaker.replaceFirstChar { it.uppercase() }}") }
                            DropdownMenu(open, { open = false }) {
                                com.aniket.melodify.app.data.audiobook.PdfRendition.mithiVoices.forEach { name ->
                                    DropdownMenuItem(
                                        text = { Text(name.replaceFirstChar { it.uppercase() }) },
                                        onClick = { speaker = name; open = false },
                                    )
                                }
                            }
                        }
                        speaker
                    } else null
                } else NarrationVoiceSetup(target, chosen, vm.library::voices, { chosen = it }, { vm.preview(target, it) })
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Button(
                    enabled = !busy && voiceName != null && translationReady,
                    modifier = Modifier.fillMaxWidth(), onClick = {
                        val selected = com.aniket.melodify.app.data.audiobook.PdfRendition(
                            nativeOptions && indic && indicSupported, nativeOptions && mithi && mithiSupported, voiceName,
                        )
                        play(target, selected.voiceKey())
                    },
                ) { Text(if (target == book.language) "Use voice" else "Play translation") }
            }
        },
        dismissButton = { TextButton(onClick = { if (busy) vm.cancel() else dismiss() }) { Text("Cancel") } },
        confirmButton = {},
    )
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
internal fun PdfStartDialog(book: Audiobook, dismiss: () -> Unit, onStart: (Int) -> Unit) {
    val recommended = remember(book.id, book.pages, book.headings) {
        com.aniket.melodify.app.data.audiobook.pdfNarrationStart(book)
    }
    val headings = remember(book.headings, book.pages) {
        book.headings.filter { it.page in 0 until book.pages && it.title.isNotBlank() }
            .distinctBy { it.page }.sortedBy { it.page }
    }
    var enteredPage by rememberSaveable(book.id) { mutableStateOf((recommended + 1).toString()) }
    val target = enteredPage.toIntOrNull()?.takeIf { it in 1..book.pages }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Where should narration start?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (headings.isEmpty()) "This PDF has no linked contents. Choose any page."
                    else "Choose from the PDF contents or enter a page number.")
                TextButton(onClick = { enteredPage = (recommended + 1).toString() }) {
                    Text("Recommended · Page ${recommended + 1}")
                }
                if (headings.isNotEmpty()) {
                    LazyColumn(Modifier.fillMaxWidth().then(Modifier.height(
                        (headings.size * 54).coerceIn(54, 216).dp
                    ))) {
                        items(headings, key = { it.page }) { heading ->
                            FilterChip(selected = target == heading.page + 1,
                                onClick = { enteredPage = (heading.page + 1).toString() },
                                label = {
                                    Text("${heading.title} · Page ${heading.page + 1}",
                                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                                })
                        }
                    }
                }
                OutlinedTextField(enteredPage, { enteredPage = it.filter(Char::isDigit).take(10) },
                    singleLine = true, label = { Text("Page 1–${book.pages}") },
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth())
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Not now") } },
        confirmButton = {
            Button(enabled = target != null, onClick = { target?.let { onStart(it - 1) } }) {
                Text("Start from page ${target ?: "…"}")
            }
        },
    )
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
internal fun OfflineDialog(
    book: Audiobook, online: Boolean, dismiss: () -> Unit, estimatedBytes: Long? = null,
    download: (Boolean, Boolean) -> Unit,
) {
    var wifi by rememberSaveable { mutableStateOf(true) }
    var charging by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(if (book.isPdf) "Prepare offline narration" else "Download audio") },
        text = {
            Column {
                Text(if (book.isPdf) "Melodify prepares the selected narration language and keeps finished pages on this device."
                    else if (online) "Finished chapters stay available offline." else "The download will wait for a connection.")
                if (book.isPdf && estimatedBytes != null) Text("About ${android.text.format.Formatter.formatShortFileSize(
                androidx.compose.ui.platform.LocalContext.current, estimatedBytes,
            )} more for this voice")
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
