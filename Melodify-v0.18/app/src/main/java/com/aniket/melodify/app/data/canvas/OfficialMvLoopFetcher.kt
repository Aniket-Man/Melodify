package com.aniket.melodify.app.data.canvas

import android.content.Context
import android.net.Uri
import android.util.Log
import com.aniket.melodify.app.data.download.ByteRange
import com.aniket.melodify.app.data.download.MAX_SONG_LOOP_SOURCE_BYTES
import com.aniket.melodify.app.data.download.YOUTUBE_RANGE_BYTES
import com.aniket.melodify.app.data.download.parseByteRange
import com.aniket.melodify.app.data.download.parseFmp4StreamIndex
import com.aniket.melodify.app.data.download.patchFmp4Clip
import com.aniket.melodify.app.data.download.planFmp4Clip
import com.aniket.melodify.app.data.hybrid.bestpart.BestPartLyric
import com.aniket.melodify.app.data.hybrid.bestpart.BestParts
import com.aniket.melodify.app.data.hybrid.bestpart.Heatmap
import com.aniket.melodify.app.data.music.YouTubeVideoStream
import com.aniket.melodify.app.data.video.SyncedVideoRepository
import com.aniket.melodify.app.playback.PlayableTrack
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

private const val TAG = "OfficialMvLoopFetcher"

/**
 * Builds a song loop from a verified official music video when no Spotify Canvas
 * exists. Only the init/index boxes and the bounded DASH fragments around the best
 * part are downloaded; [BestPartClipStore] then trims and transcodes the silent loop.
 */
@Singleton
class OfficialMvLoopFetcher @Inject constructor(
    private val syncedVideoRepository: SyncedVideoRepository,
    private val http: OkHttpClient,
    @ApplicationContext private val appContext: Context,
) {
    private val clips by lazy { BestPartClipStore(appContext) }

    /** Returns a local cached clip built and transcoded from the official video, or null. */
    internal suspend fun fetch(trackKey: String, track: PlayableTrack, lyrics: List<BestPartLyric>,
        options: LoopFetchOptions = LoopFetchOptions()): Uri? {
        if (trackKey.isBlank()) return null
        return try {
            withContext(Dispatchers.IO) {
                val cacheKey = options.cacheKey(trackKey)
                clips.cached(cacheKey)?.let { return@withContext it }
                val bundle = syncedVideoRepository.resolveVideo(
                    trackTitle = track.title,
                    trackArtist = track.artist,
                    videoId = track.videoId,
                    expectedDurationMs = track.durationMs?.takeIf { it > 0L },
                ).getOrNull() ?: return@withContext null
                currentCoroutineContext().ensureActive()
                val heat = BestParts.heatmapFor(appContext, bundle.videoId)
                currentCoroutineContext().ensureActive()
                val candidates = loopVideoCandidates(bundle, maxQuality = options.quality)
                for (stream in candidates) {
                    currentCoroutineContext().ensureActive()
                    val loop = try {
                        buildClip(cacheKey, bundle.introOffsetMs, stream, heat, lyrics, options.durationMs)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        Log.w(TAG, "Could not build loop from ${stream.itag}/${stream.height}p: ${error.message}")
                        null
                    }
                    if (loop != null) return@withContext loop
                }
                null
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Could not fetch official MV loop for ${track.title}: ${error.message}")
            null
        }
    }

    private suspend fun buildClip(
        trackKey: String,
        introOffsetMs: Long,
        stream: YouTubeVideoStream,
        heat: Heatmap?,
        lyrics: List<BestPartLyric>,
        durationMs: Long,
    ): Uri? {
        if (stream.expiresAtEpochMs?.let { it <= System.currentTimeMillis() } == true) return null
        val initRange = parseByteRange(stream.initRange) ?: return null
        val indexRange = parseByteRange(stream.indexRange) ?: return null
        val initBytes = fetchBytes(stream, initRange) ?: return null
        currentCoroutineContext().ensureActive()
        val indexBytes = fetchBytes(stream, indexRange) ?: return null
        currentCoroutineContext().ensureActive()
        val index = parseFmp4StreamIndex(initBytes, indexBytes, indexRange.start) ?: return null
        val anchor = chooseLoopAnchor(heat, lyrics, index.totalDurationMs, introOffsetMs, durationMs) ?: return null
        // Try the audio-selected anchor first. Keep a usable candidate when a
        // nearby alternative scores worse or fails, rather than discarding it.
        val alternatives = listOf(anchor, (anchor + durationMs / 2).coerceAtMost(index.totalDurationMs - durationMs)).distinct()
        val candidates = mutableListOf<ClipCandidate>()
        try {
            for (candidate in alternatives) {
                currentCoroutineContext().ensureActive()
                val result = downloadCandidate(stream, initBytes, index, candidate, durationMs) ?: continue
                candidates += result
                if ((result.analysis?.score ?: 1f) >= .62f) break
            }
            for (candidate in candidates.sortedByDescending { it.analysis?.score ?: .55f }) {
                val uri = clips.prepareAuthorized(trackKey, Uri.fromFile(candidate.file), candidate.startMs, durationMs)
                if (uri != null) {
                    candidate.analysis?.let { plan -> uri.path?.let { LoopSceneAnalyzer.save(File(it), plan) } }
                    return uri
                }
            }
            return null
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { candidates.forEach { it.file.delete() } }
        }
    }

    private data class ClipCandidate(val file: File, val startMs: Long, val analysis: LoopFramingPlan?)

    private suspend fun downloadCandidate(
        stream: YouTubeVideoStream,
        initBytes: ByteArray,
        index: com.aniket.melodify.app.data.download.Fmp4StreamIndex,
        anchor: Long,
        durationMs: Long,
    ): ClipCandidate? {
        val plan = planFmp4Clip(index, anchor, durationMs) ?: return null
        val fragments = fetchBytes(stream, plan.selectedRange) ?: return null
        currentCoroutineContext().ensureActive()
        val output = patchFmp4Clip(fragments, plan) ?: return null
        val temp = File.createTempFile("official-mv-loop-", ".mp4", appContext.cacheDir)
        var keep = false
        try {
            FileOutputStream(temp).use { out ->
                out.write(initBytes)
                out.write(output.sidxBytes)
                out.write(output.fragmentBytes)
            }
            currentCoroutineContext().ensureActive()
            val analysis = LoopSceneAnalyzer.analyze(temp, output.clipStartMs, durationMs)
            if (analysis?.usable == false) return null
            keep = true
            return ClipCandidate(temp, output.clipStartMs, analysis)
        } finally {
            if (!keep) withContext(NonCancellable + Dispatchers.IO) { temp.delete() }
        }
    }

    private suspend fun fetchBytes(stream: YouTubeVideoStream, range: ByteRange): ByteArray? {
        val length = range.length
        if (length <= 0L || length > MAX_SONG_LOOP_SOURCE_BYTES || length > Int.MAX_VALUE.toLong()) return null
        val out = ByteArray(length.toInt())
        var next = range.start
        var offset = 0
        while (next <= range.endInclusive) {
            currentCoroutineContext().ensureActive()
            val chunkEnd = minOf(range.endInclusive, next + YOUTUBE_RANGE_BYTES - 1L)
            val chunkLength = (chunkEnd - next + 1L).toInt()
            val chunk = fetchRange(stream, next, chunkEnd, chunkLength) ?: return null
            if (chunk.size != chunkLength) return null
            System.arraycopy(chunk, 0, out, offset, chunkLength)
            offset += chunkLength
            next = chunkEnd + 1L
        }
        return if (offset == out.size) out else null
    }

    private suspend fun fetchRange(
        stream: YouTubeVideoStream,
        start: Long,
        endInclusive: Long,
        length: Int,
    ): ByteArray? {
        if (length <= 0 || length.toLong() > YOUTUBE_RANGE_BYTES) return null
        val builder = Request.Builder().url(stream.url)
        for ((name, value) in stream.requestHeaders) builder.header(name, value)
        val request = builder
            .header("Accept", "*/*")
            .header("Accept-Encoding", "identity")
            .header("Range", "bytes=$start-$endInclusive")
            .build()
        return try {
            http.newCall(request).readRange(length, start)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: IOException) {
            Log.w(TAG, "Range $start-$endInclusive failed for ${stream.itag}: ${error.message}")
            null
        }
    }

    private suspend fun Call.readRange(length: Int, expectedStart: Long): ByteArray =
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { cancel() }
            enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use {
                            if (it.code != 206) throw IOException("HTTP ${it.code} for range $expectedStart")
                            it.header("Content-Range")?.let { contentRange ->
                                val start = contentRange.substringBefore('-')
                                    .removePrefix("bytes ")
                                    .trim()
                                    .toLongOrNull()
                                if (start != null && start != expectedStart) {
                                    throw IOException("Range started at $start instead of $expectedStart")
                                }
                            }
                            val body = it.body?.byteStream() ?: throw IOException("Missing range body")
                            val data = ByteArray(length)
                            var count = 0
                            while (count < length) {
                                val read = body.read(data, count, length - count)
                                if (read <= 0) break
                                count += read
                            }
                            if (count != length) throw IOException("Short range $count/$length")
                            data
                        }
                    }
                    if (continuation.isActive) continuation.resumeWith(result)
                }
            })
        }
}
