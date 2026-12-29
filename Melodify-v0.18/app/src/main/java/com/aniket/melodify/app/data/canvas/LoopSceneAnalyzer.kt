package com.aniket.melodify.app.data.canvas

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PointF
import android.media.FaceDetector
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/** Bounded offline frame analysis using one shared decode for vision and framing. */
internal object LoopSceneAnalyzer {
    @Volatile private var measuredAspect = 0f
    fun reportViewport(width: Int,height: Int) {
        if (width>0 && height>0) measuredAspect = width.toFloat()/height
    }
    private fun viewport(context: Context?): Float {
        val metrics = context?.resources?.displayMetrics
        return measuredAspect.takeIf { it>0 } ?: metrics?.takeIf { it.heightPixels>0 && it.widthPixels>0 }
            ?.let { it.widthPixels.toFloat()/it.heightPixels } ?: (9f/16f)
    }
    private const val MAX_SAMPLES = 10
    private const val SIZE = 80
    private const val CACHE_VERSION = 9
    private val analysisGate = Mutex()
    private fun mode(context: Context?, useAi: Boolean, usePose: Boolean) =
        if (context == null || !useAi) "classic" else if (usePose) "advanced" else "hybrid"
    private fun cacheFile(file: File, mode: String) = File(file.path + ".frame-v$CACHE_VERSION-$mode")

    data class Inspection(val framing: LoopFramingPlan, val boundary: LoopBoundary, val metrics: LoopVisualMetrics)

    suspend fun analyze(file: File, startMs: Long = 0, requestedDuration: Long? = null,
        context: Context? = null, useAi: Boolean = true, usePose: Boolean = false,
        reusePublishedFraming: Boolean = false): LoopFramingPlan? =
        withContext(Dispatchers.IO) {
            val requestedMode = mode(context, useAi, usePose)
            val cacheable = startMs == 0L && requestedDuration == null
            if (cacheable) {
                read(cacheFile(file, requestedMode), file, requestedMode)?.let { return@withContext it }
                if (reusePublishedFraming) publishedFraming(file, requestedMode)?.let { return@withContext it }
            }
            val plan = inspect(file, startMs, requestedDuration, false, context = context,
                useAi = useAi, usePose = usePose)?.framing
            if (cacheable && plan != null) save(file, plan)
            plan
        }

    /** These versions share the framing format. Only reuse on an already validated official export,
     * never on a preview or new candidate. The file identity check still applies to every sidecar. */
    internal fun publishedFraming(file: File, preferred: String): LoopFramingPlan? {
        val modes = listOf(preferred, "hybrid", "advanced", "classic", "fallback").distinct()
        for (version in listOf(CACHE_VERSION, 8, 7)) for (actual in modes) {
            read(File(file.path + ".frame-v$version-$actual"), file, actual)?.let { return it }
        }
        return null
    }

    /** Read small thumbnails only. Motion probes are required at fixed endpoints too. */
    suspend fun inspect(file: File, startMs: Long, requestedDuration: Long?, optimize: Boolean, deep: Boolean = true,
        context: Context? = null, useAi: Boolean = true, usePose: Boolean = false,
        aiSampleLimit: Int? = null, visionSession: LoopVisionSession? = null, hardwarePreview: Boolean = false,
        editCuts: List<Long> = emptyList(),
        captureSemantic: ((Bitmap) -> Unit)? = null): Inspection? =
        analysisGate.withLock { withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            val masks = if (useAi && usePose && deep && context != null) LoopMaskTracker(context) else null
            val appearance = if (useAi && usePose && context != null) LoopAppearance(context) else null
            var vision: LocalLoopVision? = null
            var hardware: LoopHardwarePreview? = null
            var actualMode = mode(context, useAi, usePose)
            try {
                retriever.setDataSource(file.absolutePath)
                val total = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return@withContext null
                val duration = minOf(requestedDuration ?: total, total - startMs)
                if (duration <= 0L) return@withContext null
                val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return@withContext null
                val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return@withContext null
                if (width <= 0 || height <= 0) return@withContext null
                val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                val w = if (rotation % 180 == 0) width else height
                val h = if (rotation % 180 == 0) height else width
                val scale = (if (deep) 384f else if (useAi && context != null) 256f else 160f) / maxOf(w, h)
                val dw = ((w * scale).roundToInt().coerceAtLeast(8) / 2) * 2
                val dh = (h * scale).roundToInt().coerceAtLeast(8)
                val tracker = LoopSubjectTracker()
                val evidence = LoopAiEvidence(w.toFloat()/h, usePose)
                if (actualMode != "classic" && context != null) {
                    try { vision = visionSession?.acquire(usePose) ?: LocalLoopVision.open(context.applicationContext, usePose) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (e: Exception) {
                        Log.w("LoopVision", "Model unavailable; using classical analysis", e)
                        actualMode = "fallback"
                    } catch (e: LinkageError) {
                        Log.w("LoopVision", "Runtime unavailable; using classical analysis", e)
                        actualMode = "fallback"
                    }
                }
                val bounds = mutableListOf<LoopRegion>()
                fun frame(time: Long): Bitmap? =
                    if (Build.VERSION.SDK_INT >= 27) {
                        retriever.getScaledFrameAtTime((startMs + time) * 1000, MediaMetadataRetriever.OPTION_CLOSEST, dw, dh)
                    } else {
                        val raw = retriever.getFrameAtTime((startMs + time) * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
                        raw?.let { Bitmap.createScaledBitmap(it, dw, dh, true).also { scaled -> if (scaled !== it) it.recycle() } }
                    }
                val samples = mutableListOf<LoopFocusSample>()
                val signatures = mutableMapOf<Long, FloatArray>()
                val histograms = mutableMapOf<Long, FloatArray>()
                val thumbnails = mutableMapOf<Long, VisionFrame>()
                val changes = mutableListOf<Float>()
                var valid = 0
                var frames = 0
                var qualitySum = 0f
                var compositionSum = 0f
                var cropSum = 0f
                var motionSum = 0f
                var previous: VisionFrame? = null
                var previousMeasure: VisionMeasure? = null
                var previousFocus = LoopFocus()
                val count = if (vision != null) {
                    val fps = if (usePose) 4 else 3
                    ((minOf(duration, 20_000L)*fps/1000).toInt()+1).coerceIn(10, aiSampleLimit?.coerceIn(10,81) ?: 81)
                } else if (deep) 16 else MAX_SAMPLES
                val sampleTimes = ((0 until count).map { (duration - 1) * it / (count - 1) } + editCuts.flatMap { listOf(it-50,it) }).filter { it in 0 until duration }.toSet()
                val semanticTimes = if (captureSemantic != null) listOf(count/4,count/2,count*3/4)
                    .map { (duration-1)*it/(count-1) }.toSet() else emptySet()
                val (startTimes, endTimes) = loopBoundaryTimes(duration, optimize, deep)
                val probes = startTimes.mapNotNull { inwardLoopNeighbor(it,duration,true) } +
                    endTimes.mapNotNull { inwardLoopNeighbor(it,duration,false) }
                val times = (sampleTimes + startTimes + endTimes + probes).sorted()
                val started = android.os.SystemClock.elapsedRealtime()
                if (hardwarePreview) {
                    hardware = LoopHardwarePreview.read(file, startMs, times, dw, dh)
                    val candidate = hardware
                    if (candidate != null) {
                        val matches = runCatching { listOf(times.first(), times[times.size/2], times.last()).distinct().all { time ->
                            val reference = frame(time)
                            val alternate = candidate.frame(time)
                            try { reference != null && alternate != null && loopPreviewMatches(reference, alternate) }
                            finally { reference?.recycle(); alternate?.recycle() }
                        } }.getOrDefault(false)
                        if (!matches) { candidate.close(); hardware = null }
                    }
                }
                // One chronological schedule shares frames across scoring and endpoint
                // checks. Extra seam probes use only classical descriptors, not inference.
                for (time in times) {
                    currentCoroutineContext().ensureActive()
                    val bitmap = hardware?.frame(time) ?: frame(time) ?: continue
                    if (time !in sampleTimes) {
                        val f = try { thumbnail(bitmap) } finally { bitmap.recycle() }
                        val measured = measureVision(f,null,previousFocus)
                        thumbnails[time] = f
                        signatures[time] = measured.signature
                        histograms[time] = measured.histogram
                        continue
                    }
                    try {
                        if (time in semanticTimes) captureSemantic?.invoke(bitmap)
                        val observations = if (vision == null) detectSubjects(bitmap) else {
                            try { visionSession?.detect(bitmap,usePose) ?: vision!!.detect(bitmap) }
                            catch (cancelled: CancellationException) { throw cancelled }
                            catch (e: Exception) {
                                Log.w("LoopVision", "Inference unavailable; using classical analysis", e)
                                if (visionSession != null) visionSession.invalidate(usePose) else runCatching { vision?.close() }
                                vision = null; actualMode = "fallback"
                                detectSubjects(bitmap)
                            } catch (e: LinkageError) {
                                Log.w("LoopVision", "Runtime unavailable; using classical analysis", e)
                                if (visionSession != null) visionSession.invalidate(usePose) else runCatching { vision?.close() }
                                vision = null; actualMode = "fallback"
                                detectSubjects(bitmap)
                            }
                        }
                        val current = thumbnail(bitmap)
                        val result = measureVision(current, previous, previousFocus)
                        frames++
                        qualitySum += result.quality
                        compositionSum += result.composition
                        cropSum += result.crop
                        val change = previousMeasure?.let {
                            .55f * histogramDistance(it.histogram, result.histogram) +
                                .45f * (1f - structuralSimilarity(it.signature, result.signature))
                        }
                        val cut = time in editCuts || (change?.let { loopShotCut(changes, it) } ?: false)
                        val ranked = appearance?.rank(bitmap, observations, cut) ?: observations
                        val subject = tracker.update(ranked, cut, time)
                        val mask = masks?.follow(bitmap, time, cut, tracker.selectedTrackId, tracker.observedLead, ranked.size >= 3)
                        if (result.visible) {
                            valid++
                            val b = contentBounds(current)
                            bounds += LoopRegion(b.left.toFloat()/current.width,b.top.toFloat()/current.height,
                                b.right.toFloat()/current.width,b.bottom.toFloat()/current.height)
                            if (vision != null) evidence.observe(tracker.observedLead, tracker.selectedTrackId, cut, bounds.last())
                            val anchor = tracker.focus ?: result.focus
                            val body = tracker.observedLead?.region
                            previousFocus = if (mask != null && body != null && mask.overlap(body) >= .45f) {
                                LoopFocus(anchor.x*.85f + mask.center.x*.15f, anchor.y)
                            } else anchor
                            samples += LoopFocusSample(time, previousFocus, subject, tracker.primary, cut, tracker.faces)
                        }
                        change?.let { score ->
                            changes += score
                            val m = result.motion
                            val camera = (abs(m.dx)+abs(m.dy))/6f
                            motionSum += (1f - abs(score-.18f)*1.4f - camera*m.confidence*.2f -
                                m.residual*m.confidence*.15f).coerceIn(0f,1f)
                        }
                        thumbnails[time] = current
                        signatures[time] = result.signature
                        histograms[time] = result.histogram
                        previous = current
                        previousMeasure = result
                    } finally { bitmap.recycle() }
                }
                if (frames < 2) return@withContext null
                val framingSamples = smoothLoopFocus(samples, duration)
                val content = stableContentBounds(bounds)
                val path = LoopFramingPlan(duration,framingSamples,content=content)
                val aspect = w.toFloat()/h
                val viewportAspect = viewport(context)
                val portrait = thumbnails.mapValues { (time,frame) -> portraitSignature(frame,path,time,aspect,viewportAspect) }
                fun boundaryFrames(times: List<Long>, outgoing: Boolean) = times.mapNotNull { t ->
                    signatures[t]?.let { sig ->
                        val neighbor = inwardLoopNeighbor(t,duration,outgoing)
                        LoopBoundaryFrame(t, sig, neighbor?.let { signatures[it] }, histograms[t], portrait[t],
                            neighbor?.let { portrait[it] }, neighbor?.let { abs(it-t) } ?: 0L)
                    }
                }
                val boundary = chooseLoopBoundary(boundaryFrames(startTimes,true), boundaryFrames(endTimes,false), duration, optimize)
                val visibility = valid.toFloat() / frames
                val metrics = LoopVisualMetrics(
                    composition = compositionSum / frames,
                    visualQuality = qualitySum / frames, motion = motionSum / (frames - 1),
                    crop = cropSum / frames, seam = boundary.similarity,
                    visibleRatio = visibility, cutRatio = adaptiveCuts(changes).toFloat() / (frames - 1),
                    aiEvidence = if (actualMode == "hybrid" || actualMode == "advanced") evidence.score() else null,
                )
                val result = LoopFramingPlan(duration, framingSamples,
                    usable = valid * 2 >= frames && metrics.cutRatio < .75f, score = metrics.rank(.5f), content = content, analysisMode = actualMode)
                Log.d("LoopVision", "analysis mode=$actualMode deep=$deep hardware=${hardware != null} samples=$frames probes=${times.size-sampleTimes.size} elapsedMs=${android.os.SystemClock.elapsedRealtime()-started} seamMeasured=${boundary.motionMeasured}")
                Inspection(result, boundary, metrics)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } finally {
                runCatching { hardware?.close() }
                runCatching { masks?.close() }
                runCatching { appearance?.close() }
                if (visionSession == null) runCatching { vision?.close() }
                runCatching { retriever.release() }
            }
        } }

    /** Check the actual staged export, using the winning framing path rather than
     * reopening any AI models. The clip is still invisible to cache lookups. */
    suspend fun validateExport(file: File, plan: LoopFramingPlan, seamless: Boolean, joins: List<Long> = emptyList(), context: Context? = null): Boolean =
        analysisGate.withLock { withContext(Dispatchers.IO) {
            val reader = MediaMetadataRetriever()
            try {
                reader.setDataSource(file.absolutePath)
                val duration = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                    ?: return@withContext false
                if (duration < 2_800L || abs(duration-plan.durationMs) > 300L) return@withContext false
                val width = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                val height = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                if (width <= 0 || height <= 0) return@withContext false
                val rotation = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                val w = if (rotation % 180 == 0) width else height
                val h = if (rotation % 180 == 0) height else width
                val scale = 384f/maxOf(w,h)
                val dw = (w*scale).roundToInt().coerceAtLeast(8)
                val dh = (h*scale).roundToInt().coerceAtLeast(8)
                val last = duration-1
                if (joins.isNotEmpty() && reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)=="yes") return@withContext false
                val edges = joins.flatMap { listOf(it-65,it+65) }
                val times = ((if (seamless) listOf(0L,100L,last-100L,last) else listOf(0L,last))+edges).distinct().sorted()
                val frames = mutableMapOf<Long, VisionFrame>()
                for (time in times) {
                    currentCoroutineContext().ensureActive()
                    val bitmap = if (Build.VERSION.SDK_INT >= 27)
                        reader.getScaledFrameAtTime(time*1000L, MediaMetadataRetriever.OPTION_CLOSEST,dw,dh)
                    else reader.getFrameAtTime(time*1000L, MediaMetadataRetriever.OPTION_CLOSEST)
                    if (bitmap == null) return@withContext false
                    frames[time] = try { thumbnail(bitmap) } finally { bitmap.recycle() }
                }
                if (edges.any { !measureVision(frames.getValue(it),null,LoopFocus()).visible }) return@withContext false
                if (!seamless) return@withContext true
                fun boundary(time: Long, near: Long): LoopBoundaryFrame {
                    val f = frames.getValue(time)
                    val n = frames.getValue(near)
                    val measure = measureVision(f,null,LoopFocus())
                    val neighbor = measureVision(n,null,LoopFocus())
                    fun portrait(sample: VisionFrame, at: Long) =
                        portraitSignature(sample,plan,at.coerceAtMost(plan.durationMs-1),w.toFloat()/h,viewport(context))
                    return LoopBoundaryFrame(time,measure.signature,neighbor.signature,measure.histogram,
                        portrait(f,time),portrait(n,near),abs(time-near))
                }
                val checked = chooseLoopBoundary(listOf(boundary(0L,100L)),
                    listOf(boundary(last,last-100L)),duration,false)
                checked.motionMeasured && checked.similarity >= .15f
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            } finally { runCatching { reader.release() } }
        } }

    // Export and playback reuse the actual resulting mode, not an unavailable requested model.
    @Suppress("UNUSED_PARAMETER")
    fun save(file: File, plan: LoopFramingPlan, useAi: Boolean = true, usePose: Boolean = false, context: Context? = null) {
        if (plan.analysisMode !in setOf("classic", "hybrid", "advanced", "fallback")) return
        val cache = cacheFile(file, plan.analysisMode)
        runCatching {
            val temp = File.createTempFile("framing-", ".tmp", cache.parentFile)
            try {
                fun region(r: LoopRegion?) = r?.let { "|${it.left}|${it.top}|${it.right}|${it.bottom}" } ?: "||||"
                temp.writeText(buildString {
                    appendLine("${file.length()}|${file.lastModified()}|${plan.durationMs}|${plan.usable}|${plan.score}${region(plan.content)}")
                    plan.samples.forEach { appendLine("${it.timeMs}|${it.focus.x}|${it.focus.y}${region(it.subject)}${region(it.primary)}|${it.shotCut}${region(it.faces)}") }
                })
                temp.renameTo(cache)
            } finally { temp.delete() }
        }
    }

    private fun read(cache: File, file: File, mode: String): LoopFramingPlan? = runCatching {
        if (!cache.isFile || cache.length() > 65536) return null
        val lines = cache.readLines()
        val header = lines.first().split('|')
        if (header[0].toLong() != file.length() || header[1].toLong() != file.lastModified()) return null
        fun region(parts: List<String>, offset: Int): LoopRegion? =
            if (parts.size < offset+4 || parts.subList(offset,offset+4).any { it.toFloatOrNull() == null }) null else LoopRegion(parts[offset].toFloat(),parts[offset+1].toFloat(),
                parts[offset+2].toFloat(),parts[offset+3].toFloat()).takeIf { it.valid() }
        // Older AI sidecars cannot distinguish face boxes from full-body rectangles.
        if (mode in setOf("hybrid","advanced") && lines.getOrNull(1)?.count { it=='|' } != 15) return null
        LoopFramingPlan(header[2].toLong(), lines.drop(1).filter(String::isNotBlank).map {
            val p = it.split('|')
            LoopFocusSample(p[0].toLong(), LoopFocus(p[1].toFloat(), p[2].toFloat()),region(p,3),region(p,7),p.getOrNull(11)?.toBooleanStrictOrNull() ?: false,region(p,12))
        }, header[3].toBooleanStrict(), header[4].toFloat(),region(header,5) ?: LoopRegion(), mode)
    }.getOrNull()

    /** Android's small classical face detector; no neural inference, identity
     * embeddings or network. Detection is opportunistic; saliency remains usable. */
    private fun detectSubjects(bitmap: Bitmap): List<LoopSubject> = runCatching {
        val rgb = bitmap.copy(Bitmap.Config.RGB_565, false) ?: return emptyList()
        try {
            val faces = arrayOfNulls<FaceDetector.Face>(10)
            val count = FaceDetector(rgb.width,rgb.height,faces.size).findFaces(rgb,faces)
            faces.take(count).filterNotNull().mapNotNull { face ->
                val point = PointF()
                face.getMidPoint(point)
                val d = face.eyesDistance()
                if (d < 3f) return@mapNotNull null
                val region = LoopRegion(((point.x-1.35f*d)/rgb.width).coerceIn(0f,1f),
                    ((point.y-1.6f*d)/rgb.height).coerceIn(0f,1f),
                    ((point.x+1.35f*d)/rgb.width).coerceIn(0f,1f),
                    ((point.y+2.1f*d)/rgb.height).coerceIn(0f,1f))
                LoopSubject(region,face.confidence(),face=region).takeIf { region.valid() }
            }
        } finally { rgb.recycle() }
    }.getOrDefault(emptyList())

    private fun thumbnail(bitmap: Bitmap): VisionFrame {
        val scale = SIZE.toFloat()/maxOf(bitmap.width,bitmap.height)
        val small = Bitmap.createScaledBitmap(bitmap,(bitmap.width*scale).roundToInt().coerceAtLeast(8),
            (bitmap.height*scale).roundToInt().coerceAtLeast(8),true)
        return try {
            val pixels = IntArray(small.width * small.height)
            small.getPixels(pixels,0,small.width,0,0,small.width,small.height)
            VisionFrame(small.width,small.height,pixels)
        } finally { if (small !== bitmap) small.recycle() }
    }
}

