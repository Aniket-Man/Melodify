package com.aniket.melodify.app.data.audiobook

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal data class AuthorWork(val key: String, val title: String, val year: String?, val cover: String?)
internal data class AuthorCatalogue(val key: String, val bio: String?, val years: String?, val portrait: String?, val works: List<AuthorWork>)

internal object PublicAuthorLookup {
    private val client = OkHttpClient.Builder().callTimeout(8, TimeUnit.SECONDS)
        .followRedirects(false).build()
    private val authorId = Regex("OL[0-9]+A")
    private val workId = Regex("/works/OL[0-9]+W")
    private data class Cached(val value: AuthorCatalogue?, val at: Long)
    private val cache = android.util.LruCache<String, Cached>(24)
    // Both the player and the open profile share one lookup, including when a tap races preload.
    private val requestGate = Mutex()
    private var lastRequest: Long? = null

    private fun cacheKey(name: String, title: String) = bookAuthorKey(name) + "|" + key(title)

    fun cached(name: String, title: String): AuthorCatalogue? = cache.get(cacheKey(name, title))?.value

    private suspend fun read(path: List<String>, query: Map<String, String> = emptyMap()): JSONObject {
        val url = HttpUrl.Builder().scheme("https").host("openlibrary.org").apply {
            path.forEach(::addPathSegment)
            query.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build()
        lastRequest?.let { previous ->
            delay((1_100L - (android.os.SystemClock.elapsedRealtime() - previous)).coerceAtLeast(0L))
        }
        lastRequest = android.os.SystemClock.elapsedRealtime()
        val req = Request.Builder().url(url).header("User-Agent", "Melodify author catalogue").build()
        return client.newCall(req).awaitBookResponse().use { response ->
            check(response.isSuccessful)
            val source = checkNotNull(response.body).source()
            check(!source.request(200_001L))
            JSONObject(source.readUtf8())
        }
    }

    suspend fun fetch(name: String, bookTitle: String): AuthorCatalogue? = withContext(Dispatchers.IO) {
        if (!hasAuthorName(name)) return@withContext null
        requestGate.withLock {
            val cacheKey = cacheKey(name, bookTitle)
            cache.get(cacheKey)?.takeIf {
                android.os.SystemClock.elapsedRealtime() - it.at < (if (it.value == null) 60_000L else 3_600_000L)
            }?.let { return@withLock it.value }
            lookup(name, bookTitle).also { cache.put(cacheKey, Cached(it, android.os.SystemClock.elapsedRealtime())) }
        }
    }

    private suspend fun lookup(name: String, bookTitle: String): AuthorCatalogue? {
        val fields = "key,title,author_name,author_key,first_publish_year,edition_count,cover_i"
        val results = read(listOf("search.json"), mapOf("author" to name.trim().replace(Regex("^(Sir|Dame) ", RegexOption.IGNORE_CASE), "").take(100), "fields" to fields, "limit" to "30"))
            .optJSONArray("docs").objects()
        val named = results.mapNotNull { doc ->
            val names = doc.optJSONArray("author_name") ?: return@mapNotNull null
            val ids = doc.optJSONArray("author_key") ?: return@mapNotNull null
            if (names.length() != ids.length()) return@mapNotNull null
            val matched = (0 until names.length()).filter { bookAuthorKey(names.optString(it)) == bookAuthorKey(name) }
                .map { ids.optString(it) }.distinct()
            matched.singleOrNull()?.takeIf(authorId::matches)?.let { it to doc }
        }
        // A matching work disambiguates authors with identical names without sending the PDF title.
        val anchor = named.filter { key(it.second.optString("title")).removePrefix("the ") == key(bookTitle.substringBefore(':')).removePrefix("the ") }.map { it.first }.distinct()
        val identity = selectAuthorIdentity(anchor, named.map { it.first }) ?: return null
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
                val id = item.optString("key").let { if (it.startsWith("OL")) "/works/$it" else it }.takeIf(workId::matches) ?: return@mapNotNull null
                val title = item.optString("title").trim().take(140).takeIf(String::isNotBlank) ?: return@mapNotNull null
                if (sameWork(title, bookTitle)) return@mapNotNull null
                AuthorWork(id, title, item.optInt("first_publish_year").takeIf { it > 0 }?.toString(),
                    item.optInt("cover_i").takeIf { it > 0 }?.let { "https://covers.openlibrary.org/b/id/$it-M.jpg?default=false" })
            }.distinctBy { key(it.title) }.take(16)
        val photo = details?.optJSONArray("photos")?.let { photos ->
            (0 until photos.length()).asSequence().map { photos.optInt(it) }.firstOrNull { it > 0 }
        }
        return AuthorCatalogue(identity, bio, years,
            photo?.let { "https://covers.openlibrary.org/a/id/$it-M.jpg?default=false" }
                ?: "https://covers.openlibrary.org/a/olid/$identity-M.jpg?default=false".takeIf { identity in anchor },
            works)
    }

    // Omit obvious alternate/misspelled editions of the book that is open.
    fun sameWork(title: String, current: String): Boolean {
        val a = key(title).removePrefix("the ")
        val b = key(current).removePrefix("the ")
        if (a.isBlank() || b.isBlank()) return false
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
    fun key(value: String): String = normalizedBookSearch(value)
        .replace(Regex("[^\\p{L}\\p{N}\\p{M}]+"), " ").trim()
}
