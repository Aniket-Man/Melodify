package com.aniket.melodify.app.ui.feed

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aniket.melodify.app.data.audiobook.Audiobook
import com.aniket.melodify.app.data.audiobook.LibriVox
import com.aniket.melodify.app.data.audiobook.AudiobookRecommendations
import com.aniket.melodify.app.data.audiobook.recommendAudiobooks
import com.aniket.melodify.app.ui.audiobook.AudiobooksViewModel
import com.aniket.melodify.app.ui.audiobook.AudiobookBrowseCover
import com.aniket.melodify.app.ui.shell.FloatingNavDefaults

private val BookCoverShape = RoundedCornerShape(16.dp)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AudiobookHomeFeed(
    listState: LazyListState,
    topInset: Dp,
    onOpenBook: (String?) -> Unit,
    onImportPdf: () -> Unit,
    onBrowseAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val vm: AudiobooksViewModel = hiltViewModel()
    val books by vm.books.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
    val catalog by vm.catalog.collectAsStateWithLifecycle()
    val online by vm.online.collectAsStateWithLifecycle()
    LaunchedEffect(online) { vm.refresh(fetchOnline = online) }

    val booksById = remember(books) { books.associateBy(Audiobook::id) }
    val continueListening = remember(booksById, progress) {
        progress.mapNotNull { saved ->
            booksById[saved.bookId]?.takeIf {
                saved.positionMs > 0L || saved.section > it.firstReadablePage
            }
        }.distinctBy(Audiobook::id)
    }
    val pdfs = remember(books) { books.filter(Audiobook::isPdf) }
    val classics = remember(books) { books.filter { !it.isPdf && it.id.removePrefix("lv-") in LibriVox.starterIds } }
    val bottomInset = FloatingNavDefaults.contentBottomPadding()
    val loading = catalog == "Loading LibriVox…"
    PullToRefreshBox(
        isRefreshing = loading,
        onRefresh = { if (online && !loading) vm.refresh(force = true) },
        modifier = modifier,
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = topInset + 12.dp, bottom = bottomInset),
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            if (continueListening.isNotEmpty()) {
                item(key = "books_continue", contentType = "books_shelf") {
                    BookShelf("Continue listening", continueListening, onOpenBook)
                }
            }
            item(key = "books_classics", contentType = "books_shelf") {
                if (classics.isNotEmpty()) {
                    BookShelf("LibriVox Classics", classics, onOpenBook)
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FeedSectionHeader("LibriVox Classics")
                        Text(
                            when {
                                !online -> "Connect to load LibriVox books."
                                loading -> "Loading public-domain audiobooks…"
                                else -> "No LibriVox books are available yet."
                            },
                            modifier = Modifier.padding(horizontal = 16.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (online && !loading) TextButton(onClick = { vm.refresh(force = true) }) { Text("Retry") }
                    }
                }
            }
            item(key = "books_catalog") {
                TextButton(onClick = onBrowseAll, modifier = Modifier.padding(horizontal = 8.dp)) {
                    Text("Browse all LibriVox")
                }
            }
            item(key = "books_pdfs", contentType = "books_shelf") {
                Column {
                    if (pdfs.isNotEmpty()) {
                        BookShelf("My PDFs", pdfs, onOpenBook)
                    } else {
                        FeedSectionHeader("My PDFs")
                        Text(
                            "Your imported books appear here.",
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = onImportPdf, modifier = Modifier.padding(horizontal = 8.dp)) {
                        Text("Import PDF")
                    }
                    TextButton(onClick = { onOpenBook(null) }, modifier = Modifier.padding(horizontal = 8.dp)) {
                        Text("Manage audiobooks")
                    }
                }
            }
        }
    }
}

@Composable
internal fun BookShelf(
    title: String,
    books: List<Audiobook>,
    onOpenBook: (String) -> Unit,
    subtitle: String? = null,
    onActionClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FeedSectionHeader(title, subtitle = subtitle, onActionClick = onActionClick, onLongClick = onLongClick)
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(books, key = Audiobook::id, contentType = { "book_cover" }) { book ->
                BookTile(book, onClick = { onOpenBook(book.id) })
            }
        }
    }
}

@Composable
private fun BookTile(book: Audiobook, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.96f else 1f, label = "book-press")
    Column(
        modifier = Modifier
            .width(136.dp)
            .scale(scale)
            .clip(BookCoverShape)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        AudiobookBrowseCover(book, Modifier.fillMaxWidth().aspectRatio(2f / 3f))
        Text(book.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (book.author.isNotBlank()) {
            Text(
                book.author,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}


/** Seed only local metadata for Home. The Audiobooks tab owns catalog refresh/network. */
@Composable
internal fun rememberHomeAudiobookRecommendations(enabled: Boolean, freezeOrder: Boolean): AudiobookRecommendations {
    if (!enabled) return AudiobookRecommendations()
    val vm: AudiobooksViewModel = hiltViewModel()
    val books by vm.books.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
    LaunchedEffect(vm) { vm.library.seedCatalog() }
    val day = System.currentTimeMillis() / 86_400_000L
    val pending = remember(books, progress, day) { recommendAudiobooks(books, progress, day) }
    var shown by remember { androidx.compose.runtime.mutableStateOf(pending) }
    LaunchedEffect(pending, freezeOrder) {
        if (!freezeOrder || shown.books.isEmpty()) shown = pending
    }
    return shown
}
