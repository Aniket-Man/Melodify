package com.aniket.melodify.app.data.audiobook

import android.os.SystemClock
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

internal enum class CatalogField { BROWSE, TITLE, AUTHOR }

internal data class CatalogEdition(val id: String, val title: String, val author: String, val language: String, val url: String, val cover: String? = null) {
    val playableInApp: Boolean get() = LibriVox.approvedEdition(id)
}
internal data class CatalogPage(val editions: List<CatalogEdition>, val next: Int?, val cached: Boolean)

internal fun normalizedBookSearch(value: String): String =
    Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(Regex("(?<=\\p{IsLatin})\\p{M}+"), "")
        .let { Normalizer.normalize(it, Normalizer.Form.NFC) }
        .trim().replace(Regex("\\s+"), " ")

internal fun matchesPrivateBook(book: Audiobook, normalized: String): Boolean =
    book.isPdf && normalized.isNotBlank() &&
        (normalizedBookSearch(book.title).contains(normalized) || normalizedBookSearch(book.author).contains(normalized))

internal class CatalogSource(private val directory: File, private val http: OkHttpClient) {
    private val gate = Mutex()
    private var nextRequest = 0L

    suspend fun page(
        field: CatalogField, query: String, offset: Int, fetchOnline: Boolean = true,
    ): CatalogPage = withContext(Dispatchers.IO) {
        val url = LibriVox.browseEndpoint(offset, PAGE_SIZE, field, Normalizer.normalize(query, Normalizer.Form.NFC))
        val file = File(directory, digest(url.toString()))
        val saved = try {
            file.takeIf(File::isFile)?.readText()?.let(LibriVox::parseListing)
        } catch (_: Exception) { null }
        if (!fetchOnline) return@withContext saved?.let { pageFrom(it, offset, true) }
            ?: CatalogPage(emptyList(), null, true)
        if (saved != null && System.currentTimeMillis() - file.lastModified() < FRESH_MS) {
            return@withContext pageFrom(saved, offset, false)
        }
        try {
            val payload = request(url, 600_000, emptyOnNotFound = true)
            val parsed = LibriVox.parseListing(payload)
            runCatching { save(file, payload) }
            pageFrom(parsed, offset, false)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (saved == null) throw failure
            pageFrom(saved, offset, true)
        }
    }

    suspend fun edition(id: String): Audiobook = withContext(Dispatchers.IO) {
        if (!LibriVox.approvedEdition(id)) throw BookException("Open the official LibriVox project for this edition.")
        LibriVox.parse(id, request(LibriVox.endpoint(id), 3_000_000))
    }

    private fun pageFrom(result: Pair<List<CatalogEdition>, Int>, offset: Int, cached: Boolean) =
        CatalogPage(result.first, (offset + result.second).takeIf { result.second >= PAGE_SIZE }, cached)

    private suspend fun request(url: HttpUrl, limit: Int, emptyOnNotFound: Boolean = false): String = gate.withLock {
        val wait = nextRequest - SystemClock.elapsedRealtime()
        if (wait > MIN_REQUEST_DELAY_MS) throw BookException("LibriVox is limiting requests. Try again shortly.")
        if (wait > 0) delay(wait)
        nextRequest = SystemClock.elapsedRealtime() + MIN_REQUEST_DELAY_MS
        http.newCall(Request.Builder().url(url).build()).awaitBookResponse().use { response ->
            if (!response.request.url.isHttps || response.request.url.host != "librivox.org") {
                throw BookException("LibriVox returned an unexpected response.")
            }
            if (response.code == 429) {
                val seconds = response.header("Retry-After")?.toLongOrNull()?.coerceIn(1L, 600L) ?: 30L
                nextRequest = SystemClock.elapsedRealtime() + seconds * 1000L
                throw BookException("LibriVox is limiting requests. Try again in about $seconds seconds.")
            }
            if (emptyOnNotFound && response.code == 404) return@withLock "{\"books\":[]}"
            if (!response.isSuccessful) throw BookException("LibriVox is unavailable. Try again when connected.")
            val source = response.body?.source() ?: throw IOException("Empty catalog response")
            if (source.request(limit.toLong() + 1)) throw BookException("This catalog response was too large.")
            source.readUtf8()
        }
    }

    private fun save(file: File, payload: String) {
        directory.mkdirs()
        val temp = File.createTempFile("catalog-", ".tmp", directory)
        try {
            temp.writeText(payload)
            temp.renameTo(file)
        } finally { temp.delete() }
        directory.listFiles().orEmpty().filter { it.isFile && !it.name.endsWith(".tmp") }
            .sortedByDescending(File::lastModified).drop(64).forEach(File::delete)
    }

    private fun digest(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        const val PAGE_SIZE = 24
        const val FRESH_MS = 6 * 60 * 60 * 1000L
        const val MIN_REQUEST_DELAY_MS = 500L
    }
}
