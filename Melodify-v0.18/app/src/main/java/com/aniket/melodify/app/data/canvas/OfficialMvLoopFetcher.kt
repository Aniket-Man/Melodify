package com.aniket.melodify.app.data.canvas

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import com.aniket.melodify.app.playback.automix.analysis.AnalysisInput
import com.aniket.melodify.app.playback.automix.analysis.PcmWindowDecoder
import com.aniket.melodify.app.playback.automix.analysis.TrackAnalyzer
import com.aniket.melodify.app.data.download.ByteRange
import com.aniket.melodify.app.data.download.Fmp4StreamIndex
import com.aniket.melodify.app.data.download.Fmp4ClipPlan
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
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
                val streams = loopVideoCandidates(bundle, maxQuality = if (options.sourceQualityBoost) 2160 else options.quality)
                if (streams.isEmpty()) return@withContext null
                val decisionKey = options.analysisKey(trackKey, bundle.videoId)
                val cached = cachedDecision(decisionKey, options.durationMs)
                val selected = if (cached != null) cached else {
                    val heat = BestParts.heatmapFor(appContext, bundle.videoId)
                    currentCoroutineContext().ensureActive()
                    // Probe with a low resolution rendition only; never download five HD clips.
                    val preview = loopVideoCandidates(bundle, maxQuality = minOf(360, options.quality)).firstOrNull()
                        ?: loopVideoCandidates(bundle, maxQuality = minOf(480, options.quality)).firstOrNull()
                    val previewCtx = preview?.let { readStream(it) }
                    if (previewCtx != null) {
                        selectPreview(previewCtx, bundle.introOffsetMs, heat, lyrics, options, track)
                    } else {
                        // A compatible low-res stream may not exist. Keep one bounded candidate.
                        val info = readStream(streams.first()) ?: return@withContext null
                        val anchor = chooseLoopAnchor(heat, lyrics, info.index.totalDurationMs,
                            bundle.introOffsetMs, options.durationMs) ?: return@withContext null
                        LoopCandidateDecision(anchor, options.durationMs, 0f)
                    }
                } ?: return@withContext null
                // One winning timestamp, tried at the requested resolution then lower compatible resolutions.
                for (stream in streams) {
                    currentCoroutineContext().ensureActive()
                    val loop = try {
                        val ctx = readStream(stream) ?: continue
                        val outputKey = if (options.engine == LoopEngineMode.CLASSIC || selected.aiRanked) cacheKey
                            else options.legacyCacheKey(trackKey)
                        buildWinner(outputKey, ctx, selected, options)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        Log.w(TAG, "Could not build loop from ${stream.itag}/${stream.height}p: ${error.message}")
                        null
                    }
                    if (loop != null) {
                        if (selected.score > 0f && (options.engine == LoopEngineMode.CLASSIC || selected.aiRanked))
                            storeDecision(decisionKey, selected)
                        return@withContext loop
                    }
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

    private data class StreamContext(val stream: YouTubeVideoStream, val init: ByteArray, val index: Fmp4StreamIndex)
    private data class DownloadedClip(val file: File, val startMs: Long)

    private suspend fun readStream(stream: YouTubeVideoStream): StreamContext? {
        if (stream.expiresAtEpochMs?.let { it <= System.currentTimeMillis() } == true) return null
        val initRange = parseByteRange(stream.initRange) ?: return null
        val indexRange = parseByteRange(stream.indexRange) ?: return null
        val (init,indexBytes) = coroutineScope {
            val a = async { fetchBytes(stream,initRange) }
            val b = async { fetchBytes(stream,indexRange) }
            a.await() to b.await()
        }
        if (init == null || indexBytes == null) return null
        currentCoroutineContext().ensureActive()
        val index = parseFmp4StreamIndex(init, indexBytes, indexRange.start) ?: return null
        return StreamContext(stream, init, index)
    }

    private suspend fun selectPreview(
        ctx: StreamContext, introOffsetMs: Long, heat: Heatmap?, lyrics: List<BestPartLyric>,
        options: LoopFetchOptions, track: PlayableTrack,
    ): LoopCandidateDecision? {
        val initial = chooseLoopAnchors(heat, lyrics, ctx.index.totalDurationMs, introOffsetMs,
            options.durationMs, options.searchMode)
        val beat = initial.firstOrNull()?.takeIf { options.searchMode != LoopSearchMode.FAST && options.beatAware }
            ?.let { localBeatHint(track, it.startMs - introOffsetMs) }
        val anchors = initial.map { anchor ->
            val snapped = beat?.nearest(anchor.startMs - introOffsetMs)?.plus(introOffsetMs)
            anchor.copy(startMs = (snapped ?: anchor.startMs).coerceIn(0L, ctx.index.totalDurationMs-options.durationMs))
        }.distinctBy { it.startMs }
        // Keep a bounded shortlist of already-downloaded low-resolution previews.
        val ai = options.engine != LoopEngineMode.CLASSIC
        val shortlist = if (ai && options.searchMode == LoopSearchMode.CINEMATIC) 3 else 2
        val budget = when (options.searchMode) {
            LoopSearchMode.FAST -> 8L
            LoopSearchMode.BALANCED -> 16L
            LoopSearchMode.CINEMATIC -> 24L
        } * 1024 * 1024
        var remaining = budget
        var winner: LoopCandidateDecision? = null
        var evaluated = 0
        data class Finalist(val clip: DownloadedClip, val anchor: LoopAnchor, val coarse: LoopCandidateDecision)
        val finalists = mutableListOf<Finalist>()
        fun evaluate(anchor: LoopAnchor, analysis: LoopSceneAnalyzer.Inspection): LoopCandidateDecision? {
            if (!analysis.framing.usable) return null
            val seam = analysis.boundary
            if (seam.durationMs !in (options.durationMs - 800L)..options.durationMs) return null
            val start = anchor.startMs + seam.offsetMs
            val timing = beat?.score(start-introOffsetMs)
            val relevance = if (timing == null) anchor.relevance else .7f*anchor.relevance+.3f*timing
            return LoopCandidateDecision(start, seam.durationMs, analysis.metrics.rank(relevance),
                aiRanked = analysis.framing.analysisMode in setOf("hybrid", "advanced"))
        }
        try {
            val screeningMs = when (options.searchMode) {
                LoopSearchMode.FAST -> 15_000L
                LoopSearchMode.BALANCED -> 30_000L
                LoopSearchMode.CINEMATIC -> 45_000L
            }
            withTimeoutOrNull(screeningMs) {
                for (anchor in anchors) {
                    currentCoroutineContext().ensureActive()
                    val plan = planFmp4Clip(ctx.index, anchor.startMs, options.durationMs) ?: continue
                    if (plan.selectedRange.length > remaining) continue
                    remaining -= plan.selectedRange.length
                    val clip = downloadWindow(ctx, plan) ?: continue
                    var retained = false
                    try {
                        val analysis = LoopSceneAnalyzer.inspect(clip.file, clip.startMs, options.durationMs,
                            options.seamless, deep = false, context = appContext, useAi = false) ?: continue
                        evaluated++
                        val decision = evaluate(anchor, analysis) ?: continue
                        if (decision.score > (winner?.score ?: -1f)) winner = decision
                        if (ai || options.searchMode != LoopSearchMode.FAST) {
                            finalists += Finalist(clip,anchor,decision)
                            finalists.sortByDescending { it.coarse.score }
                            retained = true
                            if (finalists.size > shortlist) finalists.removeAt(finalists.lastIndex).clip.file.delete()
                        }
                    } finally {
                        if (!retained) withContext(NonCancellable + Dispatchers.IO) { clip.file.delete() }
                    }
                }
            }
            // Compare like-for-like AI-scored finalists. On a timeout or model
            // failure retain the coarse winner instead of biasing toward the first clip.
            val refined = mutableListOf<LoopCandidateDecision>()
            var inspected = 0
            val sampleLimit = when (options.searchMode) {
                LoopSearchMode.FAST -> 10
                LoopSearchMode.BALANCED -> 14
                LoopSearchMode.CINEMATIC -> 18
            }
            val refinementBudget = if (ai) 24_000L else 15_000L
            withTimeoutOrNull(refinementBudget) {
                for (candidate in finalists) {
                    currentCoroutineContext().ensureActive()
                    val analysis = LoopSceneAnalyzer.inspect(candidate.clip.file, candidate.clip.startMs,
                        options.durationMs, options.seamless, deep = true, context = appContext,
                        useAi = ai, usePose = options.engine == LoopEngineMode.ADVANCED,
                        aiSampleLimit = sampleLimit) ?: continue
                    if (ai && analysis.framing.analysisMode !in setOf("hybrid", "advanced")) continue
                    inspected++
                    val decision = evaluate(candidate.anchor, analysis) ?: continue
                    refined += decision
                }
            }
            return selectRankedLoop(winner, refined, inspected, finalists.size, ai) ?: anchors.firstOrNull()?.takeIf { evaluated == 0 }
                ?.let { LoopCandidateDecision(it.startMs, options.durationMs, 0f) }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { finalists.forEach { it.clip.file.delete() } }
        }
    }

    /** Reuse the application's existing FFT/tempo analyzer only for a local audio
     * file/content URI. No extra streaming audio request or playback decoder changes. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private suspend fun localBeatHint(track: PlayableTrack, aroundMs: Long): LoopBeatHint? {
        val uri = track.playbackUrl?.let(Uri::parse) ?: return null
        if (uri.scheme !in listOf("file","content")) return null
        return try {
            withTimeoutOrNull(4_000L) {
                PcmWindowDecoder(AnalysisInput(DefaultDataSource.Factory(appContext), DataSpec(uri))).use { decoder ->
                    val start = (aroundMs-2_000L).coerceAtLeast(0L)
                    val window = decoder.decode(start,24_000L) ?: return@withTimeoutOrNull null
                    val analysis = TrackAnalyzer.analyze(window.pcm,window.sampleRate,window.startMs)
                    val grid = analysis.grid?.takeIf { it.confidence >= .55f } ?: return@withTimeoutOrNull null
                    LoopBeatHint(analysis.startMs,analysis.endMs,grid.beatMs,grid.downbeatMs)
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
    }

    private suspend fun buildWinner(trackKey: String, ctx: StreamContext, decision: LoopCandidateDecision, options: LoopFetchOptions): Uri? {
        if (decision.startMs < 0L || decision.startMs > ctx.index.totalDurationMs - decision.durationMs) return null
        val plan = planFmp4Clip(ctx.index, decision.startMs, decision.durationMs, sourceBudget(ctx.stream)) ?: return null
        val clip = downloadWindow(ctx, plan) ?: return null
        try {
            val framing = LoopSceneAnalyzer.analyze(clip.file, clip.startMs, decision.durationMs, context = appContext,
                useAi = options.engine != LoopEngineMode.CLASSIC, usePose = options.engine == LoopEngineMode.ADVANCED)
            if (framing?.usable != true) return null
            if (framing.durationMs + 200L < decision.durationMs) return null
            val uri = clips.prepareAuthorized(trackKey, Uri.fromFile(clip.file), clip.startMs, decision.durationMs,
                preserveSourceCodec = true)
                ?: return null
            val exported = uri.path?.let(::File) ?: return null
            val shortSide = minOf(ctx.stream.width ?: 0, ctx.stream.height ?: 0)
            if (shortSide > 0 && !keepsResolution(exported,shortSide)) {
                exported.delete()
                return null
            }
            LoopSceneAnalyzer.save(exported, framing, context = appContext,
                useAi = options.engine != LoopEngineMode.CLASSIC, usePose = options.engine == LoopEngineMode.ADVANCED)
            return uri
        } finally { withContext(NonCancellable + Dispatchers.IO) { clip.file.delete() } }
    }

    private fun keepsResolution(file: File, shortSide: Int): Boolean {
        val reader = android.media.MediaMetadataRetriever()
        return try {
            reader.setDataSource(file.absolutePath)
            val w = reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = reader.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            minOf(w,h) >= shortSide
        } catch (_: Exception) { false }
        finally { runCatching { reader.release() } }
    }

    private suspend fun downloadWindow(ctx: StreamContext, plan: Fmp4ClipPlan): DownloadedClip? {
        val fragments = fetchBytes(ctx.stream, plan.selectedRange) ?: return null
        currentCoroutineContext().ensureActive()
        val output = patchFmp4Clip(fragments, plan) ?: return null
        val temp = File.createTempFile("official-mv-loop-", ".mp4", appContext.cacheDir)
        var keep = false
        try {
            FileOutputStream(temp).use { out ->
                out.write(ctx.init)
                out.write(output.sidxBytes)
                out.write(output.fragmentBytes)
            }
            currentCoroutineContext().ensureActive()
            keep = true
            return DownloadedClip(temp, output.clipStartMs)
        } finally {
            if (!keep) withContext(NonCancellable + Dispatchers.IO) { temp.delete() }
        }
    }

    private fun decisionFile(key: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return File(File(appContext.cacheDir, "loop-decisions-v2"), "$hash.txt")
    }

    private fun cachedDecision(key: String, requestedMs: Long): LoopCandidateDecision? = runCatching {
        val file = decisionFile(key)
        if (!file.isFile || file.length() !in 1L..128L) return null
        val values = file.readText().trim().split('|')
        LoopCandidateDecision(values[0].toLong(), values[1].toLong(), values[2].toFloat(),
            values.getOrNull(3)?.toBooleanStrictOrNull() ?: false).takeIf {
            it.startMs >= 0L && it.durationMs in (requestedMs - 800)..requestedMs &&
                it.score.isFinite() && it.score in 0f..1f
        }?.also { file.setLastModified(System.currentTimeMillis()) }
    }.getOrNull()

    private fun storeDecision(key: String, decision: LoopCandidateDecision) {
        runCatching {
            val file = decisionFile(key)
            val folder = file.parentFile ?: return
            if (!folder.isDirectory && !folder.mkdirs()) return
            val temp = File.createTempFile("decision-", ".tmp", folder)
            try {
                temp.writeText("${decision.startMs}|${decision.durationMs}|${decision.score}|${decision.aiRanked}")
                temp.renameTo(file)
            } finally { temp.delete() }
            folder.listFiles { f -> f.extension == "txt" }?.sortedByDescending { it.lastModified() }
                ?.drop(128)?.forEach { it.delete() }
        }
    }

    private fun sourceBudget(stream: YouTubeVideoStream): Long =
        if (minOf(stream.width ?: 0,stream.height ?: 0) > 1080) 64L*1024*1024 else MAX_SONG_LOOP_SOURCE_BYTES

    private suspend fun fetchBytes(stream: YouTubeVideoStream, range: ByteRange): ByteArray? {
        val length = range.length
        if (length <= 0L || length > sourceBudget(stream) || length > Int.MAX_VALUE.toLong()) return null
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

