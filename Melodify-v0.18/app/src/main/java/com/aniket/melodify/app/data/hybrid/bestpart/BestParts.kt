package com.aniket.melodify.app.data.hybrid.bestpart

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * Adapted from the supplied BitChord ZIP's BestParts.kt and Innertube.webNext.
 * Store the curve, not a seek position: the current recording and corrected lyrics
 * are checked again in the player. Failed network calls do not become cached misses.
 */
internal object BestParts {
    private const val VERSION = "2.20260708.00.00"
    private const val TIMEOUT_MS = 8_000L
    private const val DAY_MS = 86_400_000L
    private const val MAX_ENTRIES = 500
    private const val MAX_RESPONSE = 1_500_000L
    private const val MAX_CACHE_BYTES = 4_000_000L
    private val videoId = Regex("[A-Za-z0-9_-]{11}")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val cacheLock = Mutex()
    private val requestScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = ConcurrentHashMap<String, Deferred<Heatmap?>>()
    private val stored = LinkedHashMap<String, StoredHeat>()
    private var loaded = false

    // A read-only, anonymous metadata lookup. Do not share YouTube account cookies.
    private val client by lazy {
        OkHttpClient.Builder()
            .cookieJar(CookieJar.NO_COOKIES)
            .followRedirects(false)
            .followSslRedirects(false)
            .callTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }

    suspend fun heatmapFor(context: Context, id: String): Heatmap? {
        if (!videoId.matches(id)) return null
        val request = synchronized(inFlight) {
            inFlight[id] ?: requestScope.async { loadHeatmap(context, id) }.also { deferred ->
                inFlight[id] = deferred
                deferred.invokeOnCompletion { inFlight.remove(id, deferred) }
            }
        }
        return request.await()
    }

    private suspend fun loadHeatmap(context: Context, id: String): Heatmap? {
        return withContext(Dispatchers.IO) {
            val file = AtomicFile(File(context.applicationContext.cacheDir, "replay_heatmaps.json"))
            val cached = cacheLock.withLock {
                if (!loaded) {
                    try {
                        if (file.baseFile.length() in 1..MAX_CACHE_BYTES) {
                            val read = json.decodeFromString(Stored.serializer(), file.readFully().decodeToString())
                            if (read.version == 1) stored.putAll(read.heats)
                        }
                    } catch (_: Exception) {
                        file.delete()
                    }
                    loaded = true
                }
                stored[id]
            }
            val now = System.currentTimeMillis()
            val cachedHeat = cached?.asHeatmap()
            val lifetime = if (cachedHeat != null) 30 * DAY_MS else 7 * DAY_MS
            if (cached != null && now - cached.fetchedAt in 0 until lifetime) return@withContext cachedHeat

            val answer = withTimeoutOrNull(TIMEOUT_MS) {
                try {
                    webNext(id)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            } ?: return@withContext cachedHeat

            // Do not cache auth/age gates, error objects, or changed envelopes as
            // permanent misses. A normal watch response can genuinely have no curve.
            val heat = BestPart.parseHeatmap(answer)?.takeIf {
                it.segmentMs in 1..60_000L && it.intensity.size in 10..512 && it.intensity.all(Float::isFinite)
            }
            if (heat != null || answer.containsKey("contents")) {
                cacheLock.withLock {
                    stored[id] = StoredHeat(heat?.segmentMs ?: 0L, heat?.intensity.orEmpty(), now)
                    if (stored.size > MAX_ENTRIES) {
                        val keep = stored.entries.sortedByDescending { it.value.fetchedAt }.take(MAX_ENTRIES)
                            .associate { it.key to it.value }
                        stored.clear()
                        stored.putAll(keep)
                    }
                    try {
                        val stream = file.startWrite()
                        try {
                            stream.write(json.encodeToString(Stored.serializer(), Stored(heats = stored)).encodeToByteArray())
                            file.finishWrite(stream)
                        } catch (failure: IOException) {
                            file.failWrite(stream)
                            throw failure
                        }
                    } catch (_: IOException) {
                        // The in-memory result is still usable.
                    }
                }
            }
            heat
        }
    }

    private suspend fun webNext(id: String): JsonObject? {
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "WEB")
                    put("clientVersion", VERSION)
                }
            }
            put("videoId", id)
        }
        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/next?prettyPrint=false")
            .header("Origin", "https://www.youtube.com")
            .header("Referer", "https://www.youtube.com/")
            .header("X-YouTube-Client-Name", "1")
            .header("X-YouTube-Client-Version", VERSION)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val body = suspendCancellableCoroutine<String?> { continuation ->
            val call = client.newCall(req)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }
                override fun onResponse(call: Call, response: Response) {
                    try {
                        val text = response.use {
                            val source = it.body?.source()
                            if (!it.isSuccessful || source == null || source.request(MAX_RESPONSE + 1)) null
                            else source.readUtf8()
                        }
                        if (continuation.isActive) continuation.resume(text)
                    } catch (e: IOException) {
                        if (continuation.isActive) continuation.resumeWithException(e)
                    }
                }
            })
        } ?: return null
        return json.parseToJsonElement(body) as? JsonObject
    }

    @Serializable
    private data class Stored(val version: Int = 1, val heats: Map<String, StoredHeat> = emptyMap())

    @Serializable
    private data class StoredHeat(val segmentMs: Long, val intensity: List<Float>, val fetchedAt: Long) {
        fun asHeatmap() = if (segmentMs > 0 && intensity.isNotEmpty()) Heatmap(segmentMs, intensity) else null
    }
}
