package com.aniket.melodify.app.ui.audiobook

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.aniket.melodify.app.data.audiobook.Audiobook
import com.aniket.melodify.app.data.audiobook.AuthorCatalogue
import com.aniket.melodify.app.data.audiobook.AuthorWork
import com.aniket.melodify.app.data.audiobook.CatalogEdition
import com.aniket.melodify.app.data.audiobook.LibriVox
import com.aniket.melodify.app.data.audiobook.PublicAuthorLookup
import com.aniket.melodify.app.data.audiobook.hasAuthorName
import com.aniket.melodify.app.data.audiobook.relatedByAuthor
import com.aniket.melodify.app.ui.common.ExpressiveHeader
import com.aniket.melodify.app.ui.common.GlassHeaderLayout
import com.aniket.melodify.app.ui.feed.FeedSectionHeader
import kotlinx.coroutines.CancellationException

@Composable
internal fun BookAuthorScreen(
    book: Audiobook, books: List<Audiobook>, onDismiss: () -> Unit, onOpenBook: (String) -> Unit,
    vm: AudiobooksViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    var allowLookup by rememberSaveable(book.id, book.author) { mutableStateOf(vm.library.authorLookupAllowed(book)) }
    var retry by remember { mutableStateOf(0) }
    var browserUnavailable by remember { mutableStateOf(false) }
    var opening by remember { mutableStateOf<CatalogEdition?>(null) }
    val online by vm.online.collectAsStateWithLifecycle()
    val result by produceState<Result<AuthorCatalogue?>?>(null, book, allowLookup, online, retry) {
        val local = PublicAuthorLookup.cached(book.author, book.title).takeIf { allowLookup }
        value = local?.let { Result.success(it) }
        if (allowLookup && online && hasAuthorName(book.author)) {
            value = try { Result.success(PublicAuthorLookup.fetch(book.author, book.title)) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { local?.let { Result.success(it) } ?: Result.failure(e) }
        }
    }
    val catalog by produceState<Result<List<CatalogEdition>>?>(null, book, allowLookup, online, retry) {
        value = null
        if (allowLookup && hasAuthorName(book.author)) {
            value = try { Result.success(vm.library.authorEditions(book, fetchOnline = online)) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { Result.failure(e) }
        }
    }
    val public = result?.getOrNull()
    val local = remember(book, books) { relatedByAuthor(book, books) }
    fun view(uri: Uri) {
        browserUnavailable = runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }.isFailure
    }
    fun search(title: String?) {
        val query = listOfNotNull(title, book.author.takeIf(String::isNotBlank),
            if (title == null) "author bibliography" else "Internet Archive borrow audiobook ebook").joinToString(" ")
        view(Uri.parse("https://www.google.com/search").buildUpon().appendQueryParameter("q", query).build())
    }
    androidx.compose.runtime.LaunchedEffect(opening) {
        val edition = opening ?: return@LaunchedEffect
        try {
            val opened = vm.library.openCatalogEdition(edition)
            onOpenBook(opened.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            view(Uri.parse(edition.url))
        } finally {
            opening = null
        }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize()) {
            GlassHeaderLayout(Modifier.fillMaxSize().safeDrawingPadding(),
                header = { modifier, backdrop ->
                    ExpressiveHeader(modifier = modifier, backdrop = backdrop, title = "About the author", onBack = onDismiss)
                },
            ) { inset ->
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = inset, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    item(key = "author_hero") {
                        val palette = MaterialTheme.colorScheme
                        Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(palette.secondaryContainer, palette.background)))
                            .padding(horizontal = 20.dp, vertical = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            val initials = book.author.trim().split(Regex("\\s+")).take(2)
                                .mapNotNull(String::firstOrNull).joinToString("").uppercase()
                            Box(Modifier.fillMaxWidth().heightIn(max = 300.dp).aspectRatio(1.35f)
                                .clip(RoundedCornerShape(24.dp)).background(palette.tertiaryContainer),
                                contentAlignment = Alignment.Center) {
                                Text(initials.ifBlank { "?" }, style = MaterialTheme.typography.displayMedium,
                                    color = palette.onTertiaryContainer)
                                public?.portrait?.let { portrait ->
                                    AsyncImage(portrait, "Portrait of ${book.author}", Modifier.matchParentSize(),
                                        contentScale = ContentScale.Crop)
                                    Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                                        listOf(androidx.compose.ui.graphics.Color.Transparent, palette.background.copy(alpha = .42f)),
                                    )))
                                }
                            }
                            Text(book.author, style = MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                            public?.years?.let { Text(it, color = palette.onSurfaceVariant) }
                            public?.bio?.let { Text(it, color = palette.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium) }
                            if (public != null) TextButton(onClick = { view(Uri.parse("https://openlibrary.org/authors/${public.key}")) }) {
                                Text("Profile source: Open Library")
                            }
                            if (!hasAuthorName(book.author)) {
                                Text("Add an author in Edit book details to look up this profile.")
                            } else if (!allowLookup) {
                                Text("Look up public books using the author name only. The PDF stays on your phone.", textAlign = TextAlign.Center)
                                Button(onClick = { vm.library.allowAuthorLookup(book); allowLookup = true }) {
                                    Text("Look up author online")
                                }
                            } else if (!online && public == null) Text("You’re offline. Showing saved books.")
                            else if (result == null) Text("Looking up public author details…")
                            else if (result?.isFailure == true || catalog?.isFailure == true) {
                                Text("Some author details couldn’t load.")
                                TextButton(onClick = { retry++ }) { Text("Retry") }
                            } else if (public == null) Text("No verified author profile was found.", textAlign = TextAlign.Center)
                            TextButton(onClick = { search(null) }) { Text("Search author on the web") }
                            if (browserUnavailable) Text("No browser could open this link.")
                        }
                    }
                    if (local.isNotEmpty()) item(key = "local_works") {
                        Column {
                            FeedSectionHeader(if (book.isPdf) "From My PDFs" else "On LibriVox")
                            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                items(local, key = Audiobook::id) { entry ->
                                    Column(Modifier.width(114.dp).clickable { onOpenBook(entry.id) }) {
                                        AudiobookBrowseCover(entry, Modifier.fillMaxWidth().aspectRatio(2f / 3f))
                                        Text(entry.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                    val recordings = catalog?.getOrNull().orEmpty().filter { edition ->
                        local.none { PublicAuthorLookup.sameWork(it.title, edition.title) }
                    }
                    if (recordings.isNotEmpty()) item(key = "recordings") {
                        Column {
                            FeedSectionHeader(if (book.isPdf) "On LibriVox" else "More on LibriVox")
                            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                items(recordings, key = CatalogEdition::id) { edition ->
                                    val stub = Audiobook("lv-${edition.id}", edition.title, edition.author, edition.language,
                                        cover = LibriVox.coverUrl("lv-${edition.id}") ?: edition.cover ?: public?.works?.firstOrNull {
                                            PublicAuthorLookup.sameWork(it.title, edition.title)
                                        }?.cover)
                                    Column(Modifier.width(114.dp).clickable(enabled = opening == null) {
                                        if (edition.playableInApp) opening = edition else view(Uri.parse(edition.url))
                                    }) {
                                        AudiobookBrowseCover(stub, Modifier.fillMaxWidth().aspectRatio(2f / 3f))
                                        Text(edition.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text(if (edition.playableInApp) "In Melodify" else "On LibriVox",
                                            style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    }
                    val shown = local.map { it.title } + recordings.map { it.title }
                    val other = public?.works.orEmpty().filter { work ->
                        shown.none { PublicAuthorLookup.sameWork(work.title, it) }
                    }
                    if (other.isNotEmpty()) item(key = "public_works") {
                        Column {
                            FeedSectionHeader("Other books", subtitle = "Public catalog · availability varies")
                            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                items(other, key = AuthorWork::key) { work ->
                                    val existing = books.firstOrNull {
                                        PublicAuthorLookup.key(it.title) == PublicAuthorLookup.key(work.title) &&
                                            PublicAuthorLookup.key(it.author) == PublicAuthorLookup.key(book.author)
                                    }
                                    Column(Modifier.width(114.dp).clickable {
                                        if (existing != null) onOpenBook(existing.id) else view(Uri.parse("https://openlibrary.org${work.key}"))
                                    }) {
                                        val stub = Audiobook(work.key, work.title, book.author, "en", cover = work.cover)
                                        AudiobookBrowseCover(stub, Modifier.fillMaxWidth().aspectRatio(2f / 3f))
                                        Text(work.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text(work.year?.let { "$it · Check availability" } ?: "Check availability",
                                            style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
