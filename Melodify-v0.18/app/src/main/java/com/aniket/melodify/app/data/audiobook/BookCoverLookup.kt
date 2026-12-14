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

    fun requestUrl(title: String, author: String, rawIsbn: String): HttpUrl {
        val isbn = rawIsbn.trim().replace(Regex("[\\s-]"), "").uppercase(Locale.ROOT)
        val byIsbn = isbn.matches(Regex("(?:[0-9]{13}|[0-9]{9}[0-9X])"))
        if (!byIsbn && (title.isBlank() || author.isBlank())) {
            throw BookException("Enter a title and author, or a valid-looking ISBN, to search for covers.")
        }
        return API.toHttpUrl().newBuilder().apply {
            if (byIsbn) addQueryParameter("q", "isbn:$isbn")
            else {
                addQueryParameter("title", title.trim().take(180))
                addQueryParameter("author", author.trim().take(180))
            }
            addQueryParameter("fields", "title,author_name,cover_i")
            addQueryParameter("limit", "5")
        }.build()
    }

    suspend fun choices(book: Audiobook): List<CoverChoice> {
        val query = requestUrl(book.title, book.author, book.isbn)
        if (query.queryParameter("q") != null) {
            val isbn = query.queryParameter("q")!!.substringAfter(':')
            val url = "$COVERS/b/isbn/$isbn-M.jpg?default=false".toHttpUrl()
            bookLookupHttp.newCall(Request.Builder().url(url).head().build()).awaitBookResponse().use {
                if (it.isSuccessful && it.header("Content-Type").orEmpty().startsWith("image/")) {
                    return listOf(CoverChoice(book.title, "ISBN $isbn", url))
                }
            }
        }
        val search = if (query.queryParameter("q") != null && book.title.isNotBlank() && book.author.isNotBlank()) {
            requestUrl(book.title, book.author, "")
        } else query
        return searchLock.withLock {
            previousSearchNanos?.let {
                delay((1_100 - (System.nanoTime() - it) / 1_000_000).coerceAtLeast(0))
            }
            previousSearchNanos = System.nanoTime()
            bookLookupHttp.newCall(Request.Builder().url(search).build()).awaitBookResponse().use {
                if (!it.isSuccessful) throw BookException("Cover lookup is unavailable. Try again later or choose an image.")
                val body = it.body ?: return@use emptyList()
                val json = JSONObject(body.byteStream().readBounded(128 * 1024).decodeToString())
                val docs = json.optJSONArray("docs") ?: return@use emptyList()
                (0 until minOf(docs.length(), 5)).mapNotNull { index ->
                    val doc = docs.optJSONObject(index) ?: return@mapNotNull null
                    val id = doc.optLong("cover_i")
                    val title = doc.optString("title").take(180)
                    if (id <= 0 || title.isBlank()) return@mapNotNull null
                    CoverChoice(title, doc.optJSONArray("author_name")?.optString(0).orEmpty().take(180),
                        "$COVERS/b/id/$id-M.jpg?default=false".toHttpUrl())
                }.distinctBy { candidate -> candidate.url }
            }
        }
    }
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
