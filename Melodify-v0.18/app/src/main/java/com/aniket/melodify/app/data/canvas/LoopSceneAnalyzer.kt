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
    private const val MAX_SAMPLES = 10
    private const val SIZE = 80
    private const val CACHE_VERSION = 7
    private val analysisGate = Mutex()
    private fun mode(context: Context?, useAi: Boolean, usePose: Boolean) =
        if (context == null || !useAi) "classic" else if (usePose) "advanced" else "hybrid"
    private fun cacheFile(file: File, mode: String) = File(file.path + ".frame-v$CACHE_VERSION-$mode")

    data class Inspection(val framing: LoopFramingPlan, val boundary: LoopBoundary, val metrics: LoopVisualMetrics)

    suspend fun analyze(file: File, startMs: Long = 0, requestedDuration: Long? = null,
        context: Context? = null, useAi: Boolean = true, usePose: Boolean = false): LoopFramingPlan? =
        withContext(Dispatchers.IO) {
            val requestedMode = mode(context, useAi, usePose)
            val cacheable = startMs == 0L && requestedDuration == null
            if (cacheable) read(cacheFile(file, requestedMode), file, requestedMode)?.let { return@withContext it }
            val plan = inspect(file, startMs, requestedDuration, false, context = context,
                useAi = useAi, usePose = usePose)?.framing
            if (cacheable && plan != null) save(file, plan)
            plan
        }

    /** Read small thumbnails only. Extra endpoint samples are decoded only when
     * optimizing a low-resolution preview; exported loops need framing only. */
    suspend fun inspect(file: File, startMs: Long, requestedDuration: Long?, optimize: Boolean, deep: Boolean = true,
        context: Context? = null, useAi: Boolean = true, usePose: Boolean = false,
        aiSampleLimit: Int? = null, visionSession: LoopVisionSession? = null): Inspection? =
        analysisGate.withLock { withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            var vision: LocalLoopVision? = null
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
                for (i in 0 until count) {
                    currentCoroutineContext().ensureActive()
                    val time = (duration - 1) * i / (count - 1)
                    val bitmap = frame(time) ?: continue
                    val (current, faces) = try {
                        val observations = if (vision == null) detectSubjects(bitmap) else {
                            try { vision!!.detect(bitmap) }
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
                        thumbnail(bitmap) to observations
                    } finally { bitmap.recycle() }
                    val result = measureVision(current, previous, previousFocus)
                    frames++
                    qualitySum += result.quality
                    compositionSum += result.composition
                    cropSum += result.crop
                    val change = previousMeasure?.let {
                        .55f * histogramDistance(it.histogram, result.histogram) +
                            .45f * (1f - structuralSimilarity(it.signature, result.signature))
                    }
                    val cut = change?.let { loopShotCut(changes, it) } ?: false
                    val subject = tracker.update(faces, cut, time)
                    if (result.visible) {
                        valid++
                        val b = contentBounds(current)
                        bounds += LoopRegion(b.left.toFloat()/current.width,b.top.toFloat()/current.height,
                            b.right.toFloat()/current.width,b.bottom.toFloat()/current.height)
                        if (vision != null) evidence.observe(tracker.observedLead, tracker.selectedTrackId, cut, bounds.last())
                        previousFocus = tracker.focus ?: result.focus
                        samples += LoopFocusSample(time, previousFocus, subject, tracker.primary, cut)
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
                }
                if (frames < 2) return@withContext null
                // Coarse previews sample 3 boundary pairs; finalists use 9 each.
                val offsets = if (!optimize) listOf(0L) else if (deep) (0L..800L step 100L).toList()
                    else listOf(0L, 200L, 400L)
                val startTimes = offsets.filter { it < duration }
                val endTimes = offsets.map { (duration - 1 - it).coerceAtLeast(0) }.distinct()
                for (time in (startTimes + endTimes).distinct()) {
                    currentCoroutineContext().ensureActive()
                    if (time in signatures) continue
                    val bitmap = frame(time) ?: continue
                    val f = try { thumbnail(bitmap) } finally { bitmap.recycle() }
                    val measured = measureVision(f, null, previousFocus)
                    thumbnails[time] = f
                    signatures[time] = measured.signature
                    histograms[time] = measured.histogram
                }
                val framingSamples = smoothLoopFocus(samples, duration)
                val content = stableContentBounds(bounds)
                val path = LoopFramingPlan(duration,framingSamples,content=content)
                val aspect = w.toFloat()/h
                val portrait = thumbnails.mapValues { (time,frame) -> portraitSignature(frame,path,time,aspect) }
                fun boundaryFrames(times: List<Long>, outgoing: Boolean) = times.mapNotNull { t ->
                    signatures[t]?.let { sig ->
                        val neighbor = if (outgoing) times.filter { it > t }.minOrNull() else times.filter { it < t }.maxOrNull()
                        LoopBoundaryFrame(t, sig, neighbor?.let { signatures[it] }, histograms[t], portrait[t], neighbor?.let { portrait[it] })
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
                Inspection(result, boundary, metrics)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } finally {
                if (visionSession == null) runCatching { vision?.close() }
                runCatching { retriever.release() }
            }
        } }

    // Export and playback reuse the actual resulting mode, not an unavailable requested model.
    @Suppress("UNUSED_PARAMETER")
    fun save(file: File, plan: LoopFramingPlan, useAi: Boolean = true, usePose: Boolean = false, context: Context? = null) {
        if (plan.analysisMode !in setOf("classic", "hybrid", "advanced")) return
        val cache = cacheFile(file, plan.analysisMode)
        runCatching {
            val temp = File.createTempFile("framing-", ".tmp", cache.parentFile)
            try {
                fun region(r: LoopRegion?) = r?.let { "|${it.left}|${it.top}|${it.right}|${it.bottom}" } ?: "||||"
                temp.writeText(buildString {
                    appendLine("${file.length()}|${file.lastModified()}|${plan.durationMs}|${plan.usable}|${plan.score}${region(plan.content)}")
                    plan.samples.forEach { appendLine("${it.timeMs}|${it.focus.x}|${it.focus.y}${region(it.subject)}${region(it.primary)}|${it.shotCut}") }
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
        LoopFramingPlan(header[2].toLong(), lines.drop(1).filter(String::isNotBlank).map {
            val p = it.split('|')
            LoopFocusSample(p[0].toLong(), LoopFocus(p[1].toFloat(), p[2].toFloat()),region(p,3),region(p,7),p.getOrNull(11)?.toBooleanStrictOrNull() ?: false)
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
                LoopSubject(region,face.confidence()).takeIf { region.valid() }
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

