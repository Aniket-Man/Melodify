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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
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
import com.aniket.melodify.app.data.audiobook.relatedByAuthor
import com.aniket.melodify.app.ui.common.ExpressiveHeader
import com.aniket.melodify.app.ui.common.GlassHeaderLayout
import com.aniket.melodify.app.ui.feed.FeedSectionHeader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

internal data class AuthorWork(val key: String, val title: String, val year: String?, val cover: String?)
internal data class AuthorCatalogue(val key: String, val bio: String?, val years: String?, val portrait: String?, val works: List<AuthorWork>)

private object PublicAuthorLookup {
    private val client = OkHttpClient.Builder().callTimeout(8, TimeUnit.SECONDS)
        .followRedirects(false).build()
    private val authorId = Regex("OL[0-9]+A")
    private val workId = Regex("/works/OL[0-9]+W")
    private val cache = android.util.LruCache<String, AuthorCatalogue>(12)

    private fun read(path: List<String>, query: Map<String, String> = emptyMap()): JSONObject {
        val url = HttpUrl.Builder().scheme("https").host("openlibrary.org").apply {
            path.forEach(::addPathSegment)
            query.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build()
        val req = Request.Builder().url(url).header("User-Agent", "Melodify author catalogue").build()
        return client.newCall(req).execute().use { response ->
            check(response.isSuccessful)
            val stream = checkNotNull(response.body).byteStream()
            val cap = 200_000
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (true) {
                val length = stream.read(buffer)
                if (length < 0) break
                check(out.size() + length <= cap)
                out.write(buffer, 0, length)
            }
            JSONObject(out.toString("UTF-8"))
        }
    }

    suspend fun fetch(name: String, bookTitle: String): AuthorCatalogue? = withContext(Dispatchers.IO) {
        val cacheKey = key(name) + "|" + key(bookTitle)
        cache.get(cacheKey)?.let { return@withContext it }
        val fields = "key,title,author_name,author_key,first_publish_year,edition_count,cover_i"
        val results = read(listOf("search.json"), mapOf("author" to name.take(100), "fields" to fields, "limit" to "30"))
            .optJSONArray("docs").objects()
        val named = results.mapNotNull { doc ->
            val names = doc.optJSONArray("author_name") ?: return@mapNotNull null
            val ids = doc.optJSONArray("author_key") ?: return@mapNotNull null
            if (names.length() != ids.length()) return@mapNotNull null
            val matched = (0 until names.length()).filter { key(names.optString(it)) == key(name) }
                .map { ids.optString(it) }.distinct()
            matched.singleOrNull()?.takeIf(authorId::matches)?.let { it to doc }
        }
        // A matching work disambiguates authors with identical names without sending the PDF title.
        val anchor = named.filter { key(it.second.optString("title")) == key(bookTitle) }.map { it.first }.distinct()
        val identity = anchor.singleOrNull() ?: named.map { it.first }.distinct().singleOrNull()
            ?: return@withContext null
        val details = try { read(listOf("authors", "$identity.json")) }
            catch (_: java.io.IOException) { null }
            catch (_: IllegalStateException) { null }
            catch (_: org.json.JSONException) { null }
        val rawBio = when (val b = details?.opt("bio")) {
            is JSONObject -> b.optString("value")
            is String -> b
            else -> ""
        }
        val bio = rawBio.replace(Regex("<[^>]*>"), " ").replace(Regex("\\s+"), " ")
            .trim().take(900).takeIf(String::isNotBlank)
        val years = listOfNotNull(details?.optString("birth_date")?.takeIf(String::isNotBlank),
            details?.optString("death_date")?.takeIf(String::isNotBlank)).joinToString(" – ").ifBlank { null }
        val works = named.filter { it.first == identity }.map { it.second }
            .sortedByDescending { it.optInt("edition_count") }
            .mapNotNull { item ->
                val id = item.optString("key").takeIf(workId::matches) ?: return@mapNotNull null
                val title = item.optString("title").trim().take(140).takeIf(String::isNotBlank) ?: return@mapNotNull null
                if (sameWork(title, bookTitle) || item.optInt("edition_count") < 2) return@mapNotNull null
                AuthorWork(id, title, item.optInt("first_publish_year").takeIf { it > 0 }?.toString(),
                    item.optInt("cover_i").takeIf { it > 0 }?.let { "https://covers.openlibrary.org/b/id/$it-M.jpg?default=false" })
            }.distinctBy { key(it.title) }.take(16)
        AuthorCatalogue(identity, bio, years,
            "https://covers.openlibrary.org/a/olid/$identity-M.jpg?default=false".takeIf { anchor.contains(identity) },
            works).also { cache.put(cacheKey, it) }
    }

    // Omit obvious alternate/misspelled editions of the book that is open.
    private fun sameWork(title: String, current: String): Boolean {
        val a = key(title).removePrefix("the ")
        val b = key(current).removePrefix("the ")
        if (b.isBlank()) return false
        if (a == b || a.startsWith("$b ") || b.startsWith("$a ")) return true
        val edits = levenshtein(a, b)
        return minOf(a.length, b.length) >= 9 && edits <= 2
    }

    private fun levenshtein(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for ((i, letter) in a.withIndex()) {
            val next = IntArray(b.length + 1)
            next[0] = i + 1
            for ((j, other) in b.withIndex()) {
                next[j + 1] = minOf(next[j] + 1, prev[j + 1] + 1, prev[j] + if (letter == other) 0 else 1)
            }
            prev = next
        }
        return prev.last()
    }

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)
    fun key(value: String): String = value.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
}

@Composable
internal fun BookAuthorScreen(
    book: Audiobook, books: List<Audiobook>, onDismiss: () -> Unit, onOpenBook: (String) -> Unit,
) {
    val context = LocalContext.current
    var allowLookup by rememberSaveable(book.id) { mutableStateOf(!book.isPdf) }
    var browserUnavailable by remember { mutableStateOf(false) }
    val result by produceState<Result<AuthorCatalogue?>?>(null, book.id, book.author, allowLookup) {
        value = null
        if (allowLookup && book.author.isNotBlank()) {
            value = try { Result.success(PublicAuthorLookup.fetch(book.author, book.title)) }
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
                            val initials = book.author.trim().split(Regex("\\s+")).take(2).mapNotNull(String::firstOrNull).joinToString("").uppercase()
                            Box(Modifier.width(122.dp).aspectRatio(1f).clip(CircleShape).background(palette.tertiaryContainer),
                                contentAlignment = Alignment.Center) {
                                Text(initials.ifBlank { "?" }, style = MaterialTheme.typography.headlineMedium,
                                    color = palette.onTertiaryContainer)
                                public?.portrait?.let { AsyncImage(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                            }
                            Text(book.author, style = MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                            public?.years?.let { Text(it, color = palette.onSurfaceVariant) }
                            public?.bio?.let { Text(it, color = palette.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium) }
                            if (public != null) TextButton(onClick = { view(Uri.parse("https://openlibrary.org/authors/${public.key}")) }) {
                                Text("Profile source: Open Library")
                            }
                            if (!allowLookup) {
                                Text("Look up public books using the author name only. The PDF stays on your phone.", textAlign = TextAlign.Center)
                                Button(onClick = { allowLookup = true }) { Text("Look up author online") }
                            } else if (result == null) Text("Looking up public author details…")
                            else if (public == null) Text("No verified catalog match. You can search the web instead.", textAlign = TextAlign.Center)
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
                    val localTitles = local.map { PublicAuthorLookup.key(it.title) }.toSet()
                    val other = public?.works.orEmpty().filter { PublicAuthorLookup.key(it.title) !in localTitles }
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
                                        if (existing != null) onOpenBook(existing.id) else search(work.title)
                                    }) {
                                        val stub = Audiobook(work.key, work.title, book.author, "en", cover = work.cover)
                                        AudiobookBrowseCover(stub, Modifier.fillMaxWidth().aspectRatio(2f / 3f))
                                        Text(work.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        work.year?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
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
