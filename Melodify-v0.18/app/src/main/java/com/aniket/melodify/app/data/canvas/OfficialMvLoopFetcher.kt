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
import com.aniket.melodify.app.data.music.SyncedVideoStreamBundle
import com.aniket.melodify.app.data.video.AudioEnvelopeReader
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
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private val generationGate = Mutex()

    /** Returns a local cached clip built and transcoded from the official video, or null. */
    internal suspend fun fetch(trackKey: String, track: PlayableTrack, lyrics: List<BestPartLyric>,
        options: LoopFetchOptions = LoopFetchOptions()): Uri? {
        if (trackKey.isBlank()) return null
        return try {
            generationGate.withLock { withContext(Dispatchers.IO) {
                val cacheKey = options.cacheKey(trackKey) + "|official-v8"
                clips.cached(cacheKey)?.let { return@withContext it }
                val visionSession = LoopVisionSession(appContext)
                try {
                    val bundle = syncedVideoRepository.officialLoop(
                        track.title, track.artist, track.videoId, track.durationMs,
                    ) ?: return@withContext null
                    currentCoroutineContext().ensureActive()
                    val streams = loopVideoCandidates(bundle, maxQuality = if (options.sourceQualityBoost) 2160 else options.quality)
                    if (streams.isEmpty()) { Log.i(TAG, "No compatible indexed MP4 rendition"); return@withContext null }
                    val streamContexts = mutableMapOf<YouTubeVideoStream, StreamContext>()
                    suspend fun contextFor(stream: YouTubeVideoStream): StreamContext? {
                        if (stream.expiresAtEpochMs?.let { it <= System.currentTimeMillis() } == true) return null
                        return streamContexts[stream] ?: readStream(stream)?.also { streamContexts[stream] = it }
                    }
                    val decisionKey = options.analysisKey(trackKey, bundle.videoId) + "|offset=" + bundle.introOffsetMs
                    val editKey = "timeline-v1|$decisionKey"
                    var shots = readTimeline(editKey,options.durationMs)
                    var reason = if (options.engine == LoopEngineMode.CLASSIC) "Classic mode" else "No usable preview"
                    var smaller = (5 downTo 2).filter { it < shots.size }.map { readTimeline("$editKey-$it",options.durationMs) }.filter { it.isNotEmpty() }
                    var alternate = readTimeline("$editKey-alt",options.durationMs)
                    val started = android.os.SystemClock.elapsedRealtime()
                    val cached = cachedDecision(decisionKey, options.durationMs)
                    val selections = if (cached != null && (shots.isNotEmpty() || options.engine == LoopEngineMode.CLASSIC)) listOf(cached) else {
                        // Probe with a low resolution rendition only; never download five HD clips.
                        val preview = loopVideoCandidates(bundle, maxQuality = minOf(360, options.quality)).firstOrNull()
                            ?: loopVideoCandidates(bundle, maxQuality = minOf(480, options.quality)).firstOrNull()
                        coroutineScope {
                            val heatJob = async { BestParts.heatmapFor(appContext, bundle.videoId) }
                            val musicJob = async { musicHints(track, bundle, options.durationMs) }
                            val previewCtx = preview?.let { contextFor(it) }
                            val heat = heatJob.await()
                            val music = musicJob.await()
                            val ranked = if (previewCtx == null) emptyList() else {
                                selectPreview(previewCtx, bundle.introOffsetMs, heat, lyrics, options, track, music, visionSession) { directed, backup, retries, status ->
                                    reason = status
                                    smaller = retries
                                    alternate = backup
                                    shots = directed
                                    if (directed.isNotEmpty()) {
                                        saveTimeline(editKey,directed)
                                        saveTimeline("$editKey-alt",backup)
                                        for (n in 2 until directed.size) saveTimeline("$editKey-$n", retries.firstOrNull { it.size == n }.orEmpty())
                                    }
                                }
                            }
                            if (ranked.isNotEmpty()) return@coroutineScope ranked
                            // A failed preview is not evidence that the requested rendition is unusable.
                            // buildWinner still validates the source, framing, seam and final export.
                            Log.i(TAG, "No ranked preview, checking verified source directly")
                            val info = streams.firstNotNullOfOrNull { contextFor(it) }
                                ?: return@coroutineScope emptyList<LoopCandidateDecision>()
                            directLoopCandidates(heat, lyrics, info.index.totalDurationMs,
                                bundle.introOffsetMs, options, music)
                        }
                    }
                    if (shots.isNotEmpty()) {
                        selections.firstOrNull()?.let { storeDecision(decisionKey,it) }
                        val plans = (listOf(shots) + smaller + listOf(alternate)).filter { it.isNotEmpty() }.distinct()
                        val attempts = plans.map { streams.first() to it }.toMutableList()
                        streams.drop(1).firstOrNull { it.height != streams.first().height }?.let {
                            attempts.add(it to (smaller.lastOrNull() ?: shots))
                        }
                        val editingStarted = android.os.SystemClock.elapsedRealtime()
                        val ranges = LoopPreviewRangeCache(8*1024*1024)
                        val lowerRanges by lazy { LoopPreviewRangeCache(8*1024*1024) }
                        for ((stream,plan) in attempts) {
                            val timeLeft = 90000L-(android.os.SystemClock.elapsedRealtime()-editingStarted)
                            if (timeLeft <= 0L) {
                                reason = "Edit time limit"
                                break
                            }
                            reason = "Export or source unavailable"
                            currentCoroutineContext().ensureActive()
                            val edited = try {
                                withTimeoutOrNull(timeLeft) {
                                    contextFor(stream)?.let {
                                        buildEdit(cacheKey,it,plan,options,visionSession,
                                            if (stream==streams.first()) ranges else lowerRanges) { failure -> reason = failure }
                                    }
                                }
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) { Log.w(TAG,"Edit failed at ${stream.height}p",e); null }
                            if (edited != null) {
                                Log.i(TAG,"Merged ${plan.size} shots in ${android.os.SystemClock.elapsedRealtime()-started} ms")
                                edited.path?.let { writeStudio(File(it), "Automatic edit", plan) }
                                saveTimeline(editKey,plan)
                                return@withContext edited
                            }
                            Log.i(TAG,"Rejected ${plan.size} shots at ${stream.height}p: $reason")
                        }
                    }
                    // Prefer requested source resolution, and try one independently
                    // ranked alternative if the first cannot pass final validation.
                    for (selected in selections.take(2)) for (stream in streams) {
                        currentCoroutineContext().ensureActive()
                        val loop = try {
                            val ctx = contextFor(stream) ?: continue
                            val outputKey = if (options.engine == LoopEngineMode.CLASSIC) cacheKey
                                else options.cacheKey(trackKey) + "|continuous-v1|official-v8"
                            buildWinner(outputKey, ctx, selected, options, visionSession)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            Log.w(TAG, "Could not build loop from ${stream.itag}/${stream.height}p: ${error.message}")
                            null
                        }
                        if (loop != null) {
                            if (selected.score > 0f && (options.engine == LoopEngineMode.CLASSIC || selected.aiRanked))
                                storeDecision(decisionKey, selected)
                            loop.path?.let { writeStudio(File(it),reason,listOf(EditShot(selected.startMs,selected.durationMs))) }
                            Log.i(TAG,"Single clip: $reason")
                            return@withContext loop
                        }
                    }
                    Log.i(TAG, "Loop generation stopped after preview or export validation, candidates=${selections.size}")
                    null
                } finally { visionSession.close() }
            } }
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
        options: LoopFetchOptions, track: PlayableTrack, music: List<LoopMusicHint>, visionSession: LoopVisionSession,
        onTimeline: (List<EditShot>, List<EditShot>, List<List<EditShot>>, String) -> Unit,
    ): List<LoopCandidateDecision> {
        val previewRanges = LoopPreviewRangeCache()
        val initial = chooseLoopAnchors(heat, lyrics, ctx.index.totalDurationMs, introOffsetMs,
            options.durationMs, options.searchMode, music)
        val beat = initial.firstOrNull()?.takeIf { options.searchMode != LoopSearchMode.FAST && options.beatAware }
            ?.let { localBeatHint(track, it.startMs - introOffsetMs) }
        val anchors = initial.map { anchor ->
            val snapped = beat?.nearest(anchor.startMs - introOffsetMs)?.plus(introOffsetMs)
            anchor.copy(startMs = (snapped ?: anchor.startMs).coerceIn(0L, ctx.index.totalDurationMs-options.durationMs))
        }.distinctBy { it.startMs }
        // Keep a bounded shortlist of already-downloaded low-resolution previews.
        val ai = options.engine != LoopEngineMode.CLASSIC
        val shortlist = if (!ai || options.searchMode == LoopSearchMode.FAST) 2
            else if (options.searchMode == LoopSearchMode.CINEMATIC) 4 else 3
        val budget = when (options.searchMode) {
            LoopSearchMode.FAST -> 8L
            LoopSearchMode.BALANCED -> 16L
            LoopSearchMode.CINEMATIC -> 24L
        } * 1024 * 1024
        var remaining = budget
        var winner: LoopCandidateDecision? = null
        data class Finalist(val clip: DownloadedClip, val anchor: LoopAnchor, val coarse: LoopCandidateDecision,
            val early: LoopCandidateDecision)
        val finalists = mutableListOf<Finalist>()
        fun evaluate(anchor: LoopAnchor, analysis: LoopSceneAnalyzer.Inspection, useEvidence: Boolean = true): LoopCandidateDecision? {
            if (!analysis.framing.usable) return null
            val seam = analysis.boundary
            if (seam.durationMs !in (options.durationMs - 800L)..options.durationMs) return null
            val start = anchor.startMs + seam.offsetMs
            val timing = beat?.score(start-introOffsetMs)
            val relevance = if (timing == null) anchor.relevance else .7f*anchor.relevance+.3f*timing
            val metrics = if (useEvidence) analysis.metrics else analysis.metrics.copy(aiEvidence = null)
            return LoopCandidateDecision(start, seam.durationMs, metrics.rank(relevance),
                aiRanked = useEvidence && analysis.framing.analysisMode in setOf("hybrid", "advanced"))
        }
        try {
            val screeningMs = when (options.searchMode) {
                LoopSearchMode.FAST -> 15_000L
                LoopSearchMode.BALANCED -> 30_000L
                LoopSearchMode.CINEMATIC -> 45_000L
            }
            // Rendezvous delivery lets the next range download overlap inference without
            // parallel mutation of the range cache or accumulation of queued files.
            val staged = java.util.concurrent.ConcurrentHashMap.newKeySet<File>()
            try {
                withTimeoutOrNull(screeningMs) {
                    flow {
                        for (anchor in anchors) {
                            currentCoroutineContext().ensureActive()
                            val plan = planFmp4Clip(ctx.index,anchor.startMs,options.durationMs) ?: continue
                            if (plan.selectedRange.length > remaining) continue
                            remaining -= plan.selectedRange.length
                            val clip = downloadWindow(ctx,plan,previewRanges) ?: continue
                            staged.add(clip.file)
                            emit(anchor to clip)
                        }
                    }.buffer(0).collect { (anchor,clip) ->
                        try {
                            val analysis = LoopSceneAnalyzer.inspect(clip.file,clip.startMs,options.durationMs,
                                options.seamless,deep=false,context=appContext,useAi=ai,
                                aiSampleLimit=10,visionSession=visionSession,hardwarePreview=options.experimentalHardwareAnalysis)
                                ?: return@collect
                            val decision = evaluate(anchor,analysis,useEvidence=false) ?: return@collect
                            val early = evaluate(anchor,analysis) ?: return@collect
                            if (decision.score > (winner?.score ?: -1f)) winner = decision
                            if (ai || options.searchMode != LoopSearchMode.FAST) {
                                finalists += Finalist(clip,anchor,decision,early)
                                staged.remove(clip.file)
                            }
                        } finally { if (staged.remove(clip.file)) clip.file.delete() }
                    }
                }
            } finally { staged.forEach { it.delete() } }
            // Let AI vote before shortlist exclusion, but never mix failed model
            // scores with successful inference scores. Files remain bounded by preview bytes.
            val completeEarlyAi = ai && finalists.isNotEmpty() && finalists.all { it.early.aiRanked }
            finalists.sortByDescending { if (completeEarlyAi) it.early.score else it.coarse.score }
            while(finalists.size > shortlist) finalists.removeAt(finalists.lastIndex).clip.file.delete()
            if (completeEarlyAi) winner = finalists.firstOrNull()?.early ?: winner
            // Compare like-for-like deep finalists; if incomplete retain the comparable early winner.
            val refined = mutableListOf<LoopCandidateDecision>()
            val inputs = mutableMapOf<Long,DirectorSource>()
            val semanticSets = mutableMapOf<Long,List<MobileClipFrame>>()
            val useSemantic = ai && options.searchMode != LoopSearchMode.FAST && finalists.size >= 2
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
                    val representatives = mutableListOf<MobileClipFrame>()
                    val capture: ((android.graphics.Bitmap) -> Unit)? = if (useSemantic) { bitmap ->
                        try { representatives.add(MobileClipFrame.capture(bitmap)) }
                        catch (_: Exception) { /* Missing semantic evidence is neutral. */ }
                        Unit
                    } else null
                    val analysis = LoopSceneAnalyzer.inspect(candidate.clip.file, candidate.clip.startMs,
                        options.durationMs, options.seamless, deep = true, context = appContext,
                        useAi = ai, usePose = options.engine == LoopEngineMode.ADVANCED,
                        aiSampleLimit = sampleLimit, visionSession = visionSession, hardwarePreview = options.experimentalHardwareAnalysis,
                        captureSemantic = capture) ?: continue
                    if (ai && analysis.framing.analysisMode !in setOf("hybrid", "advanced")) continue
                    inspected++
                    val decision = evaluate(candidate.anchor, analysis) ?: continue
                    refined += decision
                    val targets = analysis.framing.samples
                    val offset = decision.startMs-candidate.anchor.startMs
                    inputs[decision.startMs] = DirectorSource(candidate.clip.file,candidate.clip.startMs+offset,
                        decision.startMs,decision.durationMs,decision.score,List(100) { i ->
                            val t = offset + i*(decision.durationMs-1)/99
                            val sample = targets.minByOrNull { kotlin.math.abs(it.timeMs-t) }
                            sample?.primary ?: sample?.subject ?: LoopRegion()
                        })
                    if (representatives.size == 3) semanticSets[decision.startMs] = representatives
                }
            }
            val fullyCompared = finalists.isNotEmpty() && inspected == finalists.size

            // Apply semantic evidence only once all comparable finalists have passed existing geometry/seam checks.
            // An independent budget cannot steal earlier candidate-analysis time; incomplete inference is neutral.
            val semanticStarted = android.os.SystemClock.elapsedRealtime()
            val semanticScores = if (useSemantic && fullyCompared && needsLoopSemanticComparison(refined) &&
                refined.all { semanticSets[it.startMs]?.size == 3 }) {
                try {
                    withTimeoutOrNull(6_000L) {
                        MobileClipLoopScorer.open(appContext).use { scorer ->
                            refined.associate { decision ->
                                val scores = semanticSets.getValue(decision.startMs).map { frame ->
                                    currentCoroutineContext().ensureActive()
                                    scorer.score(frame)
                                }
                                decision.startMs to scores.average().toFloat()
                            }
                        }
                    }.orEmpty()
                } catch (e: CancellationException) { throw e }
                  catch (e: Exception) { Log.w("LoopVision","MobileCLIP unavailable; retaining baseline rank",e); emptyMap() }
                  catch (e: LinkageError) { Log.w("LoopVision","MobileCLIP runtime unavailable",e); emptyMap() }
            } else emptyMap()
            if (useSemantic) Log.d("LoopVision", "semantic compared=${semanticScores.size}/${refined.size} elapsedMs=${android.os.SystemClock.elapsedRealtime()-semanticStarted}")
            val ranked = applyLoopSemanticScores(refined, semanticScores)
            val primary = selectRankedLoop(winner, ranked, inspected, finalists.size, ai)
            val comparable = if (fullyCompared) ranked else finalists.map {
                if (completeEarlyAi) it.early else it.coarse
            }
            val ordered = (listOfNotNull(primary) + comparable.sortedByDescending { it.score })
                .distinctBy { it.startMs }.take(2)
            if (ai) {
                // Keep the rank comparisons homogeneous even if deep analysis ran out of time.
                val early = finalists.filter { it.early.aiRanked }.sortedByDescending { it.early.score }.map {
                    DirectorSource(it.clip.file,it.clip.startMs,it.anchor.startMs,options.durationMs,it.early.score)
                }
                val deep = ranked.sortedByDescending { it.score }.mapNotNull { inputs[it.startMs]?.copy(score=it.score) }
                var sources = (deep + early).distinctBy { it.file }.take(shortlist)
                var expanded: DownloadedClip? = null
                try {
                    val single = sources.singleOrNull()
                    if (single != null) {
                        val length = minOf(ctx.index.totalDurationMs,options.durationMs*3/2)
                        val start = single.start.coerceAtMost(ctx.index.totalDurationMs-length)
                        if (length >= options.durationMs+600) {
                            val plan = planFmp4Clip(ctx.index,start,length)
                            if (plan != null && plan.selectedRange.length <= budget) {
                                val extra = downloadWindow(ctx,plan,previewRanges)
                                expanded = extra
                                if (extra != null) sources = listOf(DirectorSource(extra.file,extra.startMs,start,length,single.score))
                            }
                        }
                    }
                    if (sources.isNotEmpty() && (sources.size>1 || sources.first().length>options.durationMs)) {
                        visionSession.close()
                        val interval = beat?.takeIf { it.nearest(sources.first().start-introOffsetMs)!=null }?.beatMs?.toLong() ?: 0L
                        var backup = emptyList<EditShot>()
                        var retries = emptyList<List<EditShot>>()
                        val cuts = LoopEditWorker.runEdit(appContext,sources,options.durationMs,interval,
                            onSmaller={ retries=it },onAlternate={ backup=it })
                        onTimeline(cuts.orEmpty(),backup,retries,when {
                            cuts == null -> "Analysis failed or timed out"
                            cuts.isEmpty() -> "No safe combination of shots"
                            else -> "Edit unavailable"
                        })
                    } else {
                        onTimeline(emptyList(),emptyList(),emptyList(),"Insufficient preview footage")
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { Log.w(TAG,"Director unavailable",e)
                    onTimeline(emptyList(),emptyList(),emptyList(),"Scene analysis unavailable") }
                finally { expanded?.file?.delete() }
            }
            return ordered
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { finalists.forEach { it.clip.file.delete() } }
        }
    }

    /** Analyze a bounded, already resolved MV audio rendition in its own
     * timeline. Do not reopen playback streams or mint unsupported IOS audio. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private suspend fun musicHints(track: PlayableTrack, bundle: SyncedVideoStreamBundle,
        durationMs: Long): List<LoopMusicHint> {
        suspend fun analyze(uri: Uri, maxMs: Long): List<LoopMusicHint> =
            PcmWindowDecoder(AnalysisInput(DefaultDataSource.Factory(appContext), DataSpec(uri))).use { decoder ->
                val length = decoder.durationMs.takeIf { it > 0 }?.coerceAtMost(maxMs) ?: maxMs
                if (length < durationMs * 2) return@use emptyList()
                val window = decoder.decode(0L,length) ?: return@use emptyList()
                val job = currentCoroutineContext()
                val frames = TrackAnalyzer.loopMusicFrames(window.pcm,window.sampleRate,window.startMs) { job.ensureActive() }
                repeatedMusicHints(frames,durationMs) { job.ensureActive() }
            }
        return try {
            withTimeoutOrNull(12_000L) {
                val local = track.playbackUrl?.let(Uri::parse)?.takeIf { it.scheme in listOf("file","content") }
                if (local != null) return@withTimeoutOrNull analyze(local,360_000L)
                val url = bundle.pairedAudioStreamUrl ?: return@withTimeoutOrNull emptyList()
                if (bundle.clientName == null || bundle.clientName.startsWith("IOS",ignoreCase=true))
                    return@withTimeoutOrNull emptyList()
                val seconds = ((bundle.defaultStream.durationMs ?: 240_000L)/1000L).coerceIn(1L,360L).toInt()
                AudioEnvelopeReader(http,appContext.cacheDir).open(url,bundle.pairedAudioHeaders,
                    bundle.pairedAudioBitrate?.takeIf { it>0 } ?: 160_000).use { source ->
                    val audio = source.downloadForAnalysis(seconds, 8L*1024*1024)
                    // The ranker accepts song time; translate the MV observations back
                    // exactly once before candidate generation adds the intro offset.
                    analyze(Uri.fromFile(audio),seconds*1000L).map {
                        it.copy(timeMs=it.timeMs-bundle.introOffsetMs)
                    }.filter { it.timeMs>=0L }
                }
            } ?: emptyList()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { emptyList() }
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

    private fun readTimeline(key: String, duration: Long): List<EditShot> = runCatching {
        val file = decisionFile(key)
        if (file.length() !in 1L..512L) return emptyList()
        file.readLines().map { line ->
            val (start,length) = line.split('|').map { it.toLong() }
            require(start in 0L..28800000L && length in 1000L..duration)
            EditShot(start,length)
        }.also { require(it.size in 2..6 && it.sumOf { shot -> shot.length } == duration) }
    }.getOrDefault(emptyList())

    private fun saveTimeline(key: String, shots: List<EditShot>) {
        runCatching {
            val file = decisionFile(key)
            file.parentFile?.mkdirs()
            val temp = File.createTempFile("timeline-", ".tmp",file.parentFile)
            try {
                temp.writeText(shots.joinToString("\n") { "${it.start}|${it.length}" })
                temp.renameTo(file)
            } finally { temp.delete() }
            file.parentFile?.listFiles { f -> f.extension == "txt" }?.sortedByDescending { it.lastModified() }
                ?.drop(128)?.forEach { it.delete() }
        }
    }

    private fun writeStudio(file: File, reason: String, shots: List<EditShot>) {
        runCatching {
            File(file.path+".studio").writeText(reason+"\n"+shots.joinToString("\n") { "${it.start}|${it.length}" })
        }.onFailure { Log.w(TAG,"Failed to save editing notes",it) }
    }

    private suspend fun buildEdit(key: String, ctx: StreamContext, shots: List<EditShot>,
        options: LoopFetchOptions, session: LoopVisionSession,
        cache: LoopPreviewRangeCache, report: (String) -> Unit): Uri? {
        val budget = sourceBudget(ctx.stream)
        val plans = shots.map { shot ->
            if (shot.start+shot.length > ctx.index.totalDurationMs) return null
            planFmp4Clip(ctx.index,shot.start,shot.length,budget) ?: return null
        }
        val orderedRanges = plans.map { it.selectedRange }.sortedBy { it.start }
        var covered = -1L
        var required = 0L
        for (range in orderedRanges) {
            required += (range.endInclusive-maxOf(covered,range.start-1)).coerceAtLeast(0L)
            covered = maxOf(covered,range.endInclusive)
        }
        if (required > budget) {
            report("Source exceeds data budget")
            return null
        }
        val parts = mutableListOf<DirectorSource>()
        try {
            // Adjacent GOPs often overlap. Read in byte order, then restore the creative order.
            val files = mutableMapOf<ByteRange,DirectorSource>()
            for (index in plans.indices.sortedBy { plans[it].selectedRange.start }) {
                val plan = plans[index]
                val shot = shots[index]
                val existing = files[plan.selectedRange]
                val clip = if (existing == null) downloadWindow(ctx,plan,cache) ?: return null
                    else DownloadedClip(existing.file,existing.offset+shot.start-existing.start)

                parts += DirectorSource(clip.file,clip.startMs,shot.start,shot.length,1f)
                files[plan.selectedRange] = parts.last()
            }
            parts.sortBy { part -> shots.indexOfFirst { it.start == part.start } }
            val side = minOf(ctx.stream.width ?: 0,ctx.stream.height ?: 0)
            val advanced = options.engine == LoopEngineMode.ADVANCED
            var accepted: LoopFramingPlan? = null
            val joins = shots.dropLast(1).runningFold(0L) { time,shot -> time+shot.length }.drop(1)
            val uri = clips.prepareAuthorized(key,Uri.fromFile(parts.first().file),0,options.durationMs,
                edit=parts,validateStaged={ file ->
                    report("Resolution changed")
                    if (side>0 && !keepsResolution(file,side)) return@prepareAuthorized false
                    report("Final scene analysis failed")
                    val result = LoopSceneAnalyzer.inspect(file,0,options.durationMs,false,context=appContext,
                        useAi=true,usePose=advanced,visionSession=session,editCuts=joins) ?: return@prepareAuthorized false
                    val path = result.framing
                    report("Framing, visibility or seam rejected")
                    if (!path.usable || path.analysisMode !in setOf("advanced","hybrid") ||
                        result.metrics.visibleRatio < .90f || path.durationMs+200 < options.durationMs ||
                        (options.seamless && (!result.boundary.motionMeasured || result.metrics.seam < .15f))) return@prepareAuthorized false
                    report("Final playback check failed")
                    if (!LoopSceneAnalyzer.validateExport(file,path,options.seamless,joins,appContext)) return@prepareAuthorized false
                    accepted = path
                    true
                }, onPublished={ file ->
                    LoopSceneAnalyzer.save(file,requireNotNull(accepted),context=appContext,useAi=true,usePose=advanced)
                }) ?: return null
            clips.confirmGenerated(key,File(requireNotNull(uri.path)))
            return uri
        } finally { parts.forEach { it.file.delete() } }
    }

    private suspend fun buildWinner(trackKey: String, ctx: StreamContext, decision: LoopCandidateDecision, options: LoopFetchOptions, visionSession: LoopVisionSession): Uri? {
        if (decision.startMs < 0L || decision.startMs > ctx.index.totalDurationMs - decision.durationMs) return null
        val plan = planFmp4Clip(ctx.index, decision.startMs, decision.durationMs, sourceBudget(ctx.stream)) ?: return null
        val clip = downloadWindow(ctx, plan) ?: return null
        try {
            val validated = LoopSceneAnalyzer.inspect(clip.file, clip.startMs, decision.durationMs,
                optimize=false, context=appContext, useAi=options.engine != LoopEngineMode.CLASSIC,
                usePose=options.engine == LoopEngineMode.ADVANCED, visionSession=visionSession) ?: return null
            val framing=validated.framing
            if (!framing.usable) return null
            // Reject an extreme discontinuity instead of silently accepting a
            // preview whose final framing is fundamentally different.
            if (options.seamless && (!validated.boundary.motionMeasured || validated.metrics.seam < .15f)) return null
            if (framing.durationMs + 200L < decision.durationMs) return null
            val shortSide = minOf(ctx.stream.width ?: 0, ctx.stream.height ?: 0)
            val uri = clips.prepareAuthorized(trackKey, Uri.fromFile(clip.file), clip.startMs, decision.durationMs,
                preserveSourceCodec = true,
                validateStaged = { file ->
                    (shortSide <= 0 || keepsResolution(file,shortSide)) &&
                        LoopSceneAnalyzer.validateExport(file,framing,options.seamless,context=appContext)
                },
                onPublished = { file ->
                    LoopSceneAnalyzer.save(file, framing, context = appContext,
                        useAi = options.engine != LoopEngineMode.CLASSIC, usePose = options.engine == LoopEngineMode.ADVANCED)
                }) ?: return null
            val exported = uri.path?.let(::File) ?: return null
            clips.confirmGenerated(trackKey, exported)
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

    private suspend fun downloadWindow(ctx: StreamContext, plan: Fmp4ClipPlan, cache: LoopPreviewRangeCache? = null): DownloadedClip? {
        val fragments = fetchBytes(ctx.stream, plan.selectedRange, cache) ?: return null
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

    private suspend fun fetchBytes(stream: YouTubeVideoStream, range: ByteRange, cache: LoopPreviewRangeCache? = null): ByteArray? {
        val length = range.length
        if (length <= 0L || length > sourceBudget(stream) || length > Int.MAX_VALUE.toLong()) return null
        val out = ByteArray(length.toInt())
        var next = range.start
        var offset = 0
        while (next <= range.endInclusive) {
            currentCoroutineContext().ensureActive()
            val reused = cache?.copyPrefix(next,out,offset) ?: 0
            if (reused > 0) { next += reused; offset += reused; continue }
            val chunkEnd = minOf(range.endInclusive, next + YOUTUBE_RANGE_BYTES - 1L, (cache?.nextStart(next) ?: Long.MAX_VALUE)-1L)
            val chunkLength = (chunkEnd - next + 1L).toInt()
            val chunk = fetchRange(stream, next, chunkEnd, chunkLength) ?: return null
            if (chunk.size != chunkLength) return null
            cache?.put(next,chunk)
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

