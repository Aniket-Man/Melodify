package com.aniket.melodify.app.data.audiobook

import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl
import okhttp3.Response
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject

internal val bookLookupHttp = OkHttpClient.Builder()
    .callTimeout(25, TimeUnit.SECONDS)
    .followRedirects(false)
    .addNetworkInterceptor { chain ->
        val request = chain.request()
        if (!request.url.isHttps || request.url.host !in setOf("openlibrary.org", "covers.openlibrary.org", "raw.githubusercontent.com")) {
            throw IOException("The book service redirected to an unapproved server.")
        }
        chain.proceed(request)
    }
    .build()

@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun Call.awaitBookResponse(): Response = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) { continuation.resumeWithException(e) }
        override fun onResponse(call: Call, response: Response) {
            continuation.resume(response) { response.close() }
        }
    })
}

internal data class CoverChoice(val title: String, val author: String, val url: HttpUrl)

internal object BookCoverLookup {
    private val searchLock = Mutex()
    private var previousSearchNanos: Long? = null
    private const val API = "https://openlibrary.org/search.json"
    private const val COVERS = "https://covers.openlibrary.org"

    private fun isbn(value: String): String? {
        val clean = value.trim().replace(Regex("[\\s-]"), "").uppercase(Locale.ROOT)
        val valid = when {
            clean.matches(Regex("[0-9]{13}")) -> clean.mapIndexed { i, c -> c.digitToInt() * if (i % 2 == 0) 1 else 3 }.sum() % 10 == 0
            clean.matches(Regex("[0-9]{9}[0-9X]")) ->
                clean.mapIndexed { i, c -> (if (c == 'X') 10 else c.digitToInt()) * (10 - i) }.sum() % 11 == 0
            else -> false
        }
        return clean.takeIf { valid }
    }

    fun requestUrl(title: String, author: String, rawIsbn: String): HttpUrl {
        val code = isbn(rawIsbn)
        if (rawIsbn.isNotBlank() && code == null) throw BookException("Enter a valid ISBN or clear it to search by title and author.")
        if (code == null && (title.isBlank() || author.isBlank())) {
            throw BookException("Enter a title and author, or an ISBN, to search for covers.")
        }
        return API.toHttpUrl().newBuilder().apply {
            if (code != null) addQueryParameter("q", "isbn:$code")
            else {
                addQueryParameter("title", title.trim().take(180))
                addQueryParameter("author", author.trim().take(180))
            }
            addQueryParameter("fields", "title,author_name,cover_i,isbn")
            addQueryParameter("limit", "5")
        }.build()
    }

    fun consentDescription(title: String, author: String, rawIsbn: String): String {
        val url = requestUrl(title, author, rawIsbn)
        val code = url.queryParameter("q")?.substringAfter(':')
        return if (code != null) "Send ISBN $code to Open Library?"
        else "Send “${url.queryParameter("title")}” by ${url.queryParameter("author")} to Open Library?"
    }

    suspend fun choices(book: Audiobook): List<CoverChoice> = searchLock.withLock {
        val query = requestUrl(book.title, book.author, book.isbn)
        previousSearchNanos?.let {
            delay((1_100 - (System.nanoTime() - it) / 1_000_000).coerceAtLeast(0))
        }
        previousSearchNanos = System.nanoTime()
        bookLookupHttp.newCall(Request.Builder().url(query).build()).awaitBookResponse().use {
            if (!it.isSuccessful) throw BookException("Cover lookup is unavailable. Try again later or choose an image.")
            val body = it.body ?: return@use emptyList()
            matches(book, body.byteStream().readBounded(128 * 1024).decodeToString())
        }
    }

    internal fun matches(book: Audiobook, payload: String): List<CoverChoice> {
        val code = isbn(book.isbn)
        val docs = JSONObject(payload).optJSONArray("docs") ?: return emptyList()
        return (0 until minOf(docs.length(), 5)).mapNotNull { index ->
            val doc = docs.optJSONObject(index) ?: return@mapNotNull null
            val title = doc.optString("title").take(180)
            val authors = doc.optJSONArray("author_name")
            val authorList = (0 until (authors?.length() ?: 0)).map { authors?.optString(it).orEmpty().take(180) }
            if (title.isBlank()) return@mapNotNull null
            val path = if (code != null) {
                val isbns = doc.optJSONArray("isbn") ?: return@mapNotNull null
                if ((0 until isbns.length()).none { isbns.optString(it) == code }) return@mapNotNull null
                "isbn/$code"
            } else {
                val id = doc.optLong("cover_i")
                if (id <= 0 || normalizedBookSearch(title) != normalizedBookSearch(book.title) ||
                    authorList.none { authorTokens(it) == authorTokens(book.author) }
                ) return@mapNotNull null
                "id/$id"
            }
            CoverChoice(title, authorList.firstOrNull().orEmpty(), "$COVERS/b/$path-M.jpg?default=false".toHttpUrl())
        }.distinctBy(CoverChoice::url)
    }

    private fun authorTokens(name: String): List<String> = normalizedBookSearch(name)
        .split(Regex("[^\\p{L}\\p{M}0-9]+")).filter(String::isNotBlank).sorted()

}

internal fun java.io.InputStream.readBounded(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val read = read(buffer)
        if (read < 0) return out.toByteArray()
        if (out.size() + read > limit) throw BookException("The cover service returned too much data.")
        out.write(buffer, 0, read)
    }
}
