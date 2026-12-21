package com.aniket.melodify.app.data.canvas

import android.graphics.Bitmap
import android.graphics.PointF
import android.media.FaceDetector
import android.media.MediaMetadataRetriever
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/** Bounded, offline frame analysis of locally available clips. No per-frame ML or network. */
internal object LoopSceneAnalyzer {
    private const val MAX_SAMPLES = 10
    private const val SIZE = 80
    private const val CACHE_VERSION = 5

    data class Inspection(val framing: LoopFramingPlan, val boundary: LoopBoundary, val metrics: LoopVisualMetrics)

    suspend fun analyze(file: File, startMs: Long = 0, requestedDuration: Long? = null): LoopFramingPlan? =
        withContext(Dispatchers.IO) {
            val cache = File(file.path + ".frame-v$CACHE_VERSION")
            val cacheable = startMs == 0L && requestedDuration == null
            if (cacheable) read(cache, file)?.let { return@withContext it }
            val plan = inspect(file, startMs, requestedDuration, false)?.framing
            if (cacheable && plan != null) save(file, plan)
            plan
        }

    /** Read small thumbnails only. Extra endpoint samples are decoded only when
     * optimizing a low-resolution preview; exported loops need framing only. */
    suspend fun inspect(file: File, startMs: Long, requestedDuration: Long?, optimize: Boolean, deep: Boolean = true): Inspection? =
        withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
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
                val scale = (if (deep) 384f else 160f) / maxOf(w, h)
                val dw = ((w * scale).roundToInt().coerceAtLeast(8) / 2) * 2
                val dh = (h * scale).roundToInt().coerceAtLeast(8)
                val tracker = LoopSubjectTracker()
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
                val count = if (deep) 16 else MAX_SAMPLES
                for (i in 0 until count) {
                    currentCoroutineContext().ensureActive()
                    val time = (duration - 1) * i / (count - 1)
                    val bitmap = frame(time) ?: continue
                    val (current, faces) = try {
                        thumbnail(bitmap) to detectSubjects(bitmap)
                    } finally { bitmap.recycle() }
                    val result = measureVision(current, previous, previousFocus)
                    frames++
                    qualitySum += result.quality
                    compositionSum += result.composition
                    cropSum += result.crop
                    val cut = previousMeasure?.let { histogramDistance(it.histogram, result.histogram) > .5f } ?: false
                    val subject = tracker.update(faces, cut)
                    if (result.visible) {
                        valid++
                        val b = contentBounds(current)
                        bounds += LoopRegion(b.left.toFloat()/current.width,b.top.toFloat()/current.height,
                            b.right.toFloat()/current.width,b.bottom.toFloat()/current.height)
                        previousFocus = tracker.primary?.center ?: result.focus
                        samples += LoopFocusSample(time, previousFocus, subject, tracker.primary)
                    }
                    previousMeasure?.let { old ->
                        val change = .55f * histogramDistance(old.histogram, result.histogram) +
                            .45f * (1f - structuralSimilarity(old.signature, result.signature))
                        changes += change
                        val m = result.motion
                        val camera = (abs(m.dx)+abs(m.dy))/6f
                        motionSum += (1f - abs(change-.18f)*1.4f - camera*m.confidence*.2f -
                            m.residual*m.confidence*.15f).coerceIn(0f,1f)
                    }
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
                    signatures[time] = measured.signature
                    histograms[time] = measured.histogram
                }
                fun boundaryFrames(times: List<Long>, outgoing: Boolean) = times.mapNotNull { t ->
                    signatures[t]?.let { sig ->
                        val neighbor = if (outgoing) times.filter { it > t }.minOrNull() else times.filter { it < t }.maxOrNull()
                        LoopBoundaryFrame(t, sig, neighbor?.let { signatures[it] }, histograms[t])
                    }
                }
                val boundary = chooseLoopBoundary(boundaryFrames(startTimes,true), boundaryFrames(endTimes,false), duration, optimize)
                val visibility = valid.toFloat() / frames
                val metrics = LoopVisualMetrics(
                    composition = compositionSum / frames,
                    visualQuality = qualitySum / frames, motion = motionSum / (frames - 1),
                    crop = cropSum / frames, seam = boundary.similarity,
                    visibleRatio = visibility, cutRatio = adaptiveCuts(changes).toFloat() / (frames - 1),
                )
                val result = LoopFramingPlan(duration, smoothLoopFocus(samples, duration),
                    usable = valid * 2 >= frames && metrics.cutRatio < .75f, score = metrics.rank(.5f), content = stableContentBounds(bounds))
                Inspection(result, boundary, metrics)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } finally { runCatching { retriever.release() } }
        }

    fun save(file: File, plan: LoopFramingPlan) {
        val cache = File(file.path + ".frame-v$CACHE_VERSION")
        runCatching {
            val temp = File.createTempFile("framing-", ".tmp", cache.parentFile)
            try {
                fun region(r: LoopRegion?) = r?.let { "|${it.left}|${it.top}|${it.right}|${it.bottom}" } ?: "||||"
                temp.writeText(buildString {
                    appendLine("${file.length()}|${file.lastModified()}|${plan.durationMs}|${plan.usable}|${plan.score}${region(plan.content)}")
                    plan.samples.forEach { appendLine("${it.timeMs}|${it.focus.x}|${it.focus.y}${region(it.subject)}${region(it.primary)}") }
                })
                temp.renameTo(cache)
            } finally { temp.delete() }
        }
    }

    private fun read(cache: File, file: File): LoopFramingPlan? = runCatching {
        if (!cache.isFile || cache.length() > 16384) return null
        val lines = cache.readLines()
        val header = lines.first().split('|')
        if (header[0].toLong() != file.length()) return null
        fun region(parts: List<String>, offset: Int): LoopRegion? =
            if (parts.size < offset+4 || parts.subList(offset,offset+4).any { it.toFloatOrNull() == null }) null else LoopRegion(parts[offset].toFloat(),parts[offset+1].toFloat(),
                parts[offset+2].toFloat(),parts[offset+3].toFloat()).takeIf { it.valid() }
        LoopFramingPlan(header[2].toLong(), lines.drop(1).filter(String::isNotBlank).map {
            val p = it.split('|')
            LoopFocusSample(p[0].toLong(), LoopFocus(p[1].toFloat(), p[2].toFloat()),region(p,3),region(p,7))
        }, header[3].toBooleanStrict(), header[4].toFloat(),region(header,5) ?: LoopRegion())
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
