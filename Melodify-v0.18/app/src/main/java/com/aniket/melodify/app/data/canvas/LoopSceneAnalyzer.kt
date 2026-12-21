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
    private const val SIZE = 224
    private const val CACHE_VERSION = 2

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
    suspend fun inspect(file: File, startMs: Long, requestedDuration: Long?, optimize: Boolean): Inspection? =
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
                val scale = SIZE.toFloat() / maxOf(w, h)
                val dw = ((w * scale).roundToInt().coerceAtLeast(2) / 2) * 2
                val dh = (h * scale).roundToInt().coerceAtLeast(2)
                fun frame(time: Long): Bitmap? =
                    if (Build.VERSION.SDK_INT >= 27) {
                        retriever.getScaledFrameAtTime((startMs + time) * 1000, MediaMetadataRetriever.OPTION_CLOSEST, dw, dh)
                    } else {
                        val raw = retriever.getFrameAtTime((startMs + time) * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
                        raw?.let { Bitmap.createScaledBitmap(it, dw, dh, true).also { scaled -> if (scaled !== it) it.recycle() } }
                    }
                val samples = mutableListOf<LoopFocusSample>()
                val signatures = mutableMapOf<Long, FloatArray>()
                var valid = 0
                var frames = 0
                var faces = 0
                var cutCount = 0
                var qualitySum = 0f
                var cropSum = 0f
                var motionSum = 0f
                var previousSignature: FloatArray? = null
                var previousFocus = LoopFocus()
                for (i in 0 until MAX_SAMPLES) {
                    currentCoroutineContext().ensureActive()
                    val time = (duration - 1) * i / (MAX_SAMPLES - 1)
                    val bitmap = frame(time) ?: continue
                    try {
                        val result = measure(bitmap, previousFocus)
                        frames++
                        qualitySum += result.quality
                        cropSum += result.crop
                        if (result.visible) {
                            valid++
                            if (result.face) faces++
                            previousFocus = result.focus
                            samples += LoopFocusSample(time, result.focus)
                        }
                        previousSignature?.let { old ->
                            val change = old.indices.sumOf { k -> abs(old[k] - result.signature[k]).toDouble() }.toFloat() / old.size
                            if (change > 60) cutCount++
                            // Reward moderate motion; do not reject a deliberately static shot.
                            motionSum += (1f - abs(change - 20f) / 70f).coerceIn(0f, 1f)
                        }
                        signatures[time] = result.signature
                        previousSignature = result.signature
                    } finally { bitmap.recycle() }
                }
                if (frames < 2) return@withContext null
                val offsets = if (optimize) listOf(0L, 200L, 400L) else listOf(0L)
                val startTimes = offsets.filter { it < duration }
                val endTimes = offsets.map { (duration - 1 - it).coerceAtLeast(0) }.distinct()
                for (time in (startTimes + endTimes).distinct()) {
                    currentCoroutineContext().ensureActive()
                    if (time in signatures) continue
                    val bitmap = frame(time) ?: continue
                    try { signatures[time] = signature(bitmap) } finally { bitmap.recycle() }
                }
                fun boundaryFrames(times: List<Long>) = times.mapNotNull { t ->
                    signatures[t]?.let { LoopBoundaryFrame(t, it) }
                }
                val boundary = chooseLoopBoundary(boundaryFrames(startTimes), boundaryFrames(endTimes), duration, optimize)
                val visibility = valid.toFloat() / frames
                val quality = qualitySum / frames
                val metrics = LoopVisualMetrics(
                    composition = (.60f * quality + .40f * (faces.toFloat() / frames)).coerceIn(0f, 1f),
                    visualQuality = quality, motion = motionSum / (frames - 1),
                    crop = cropSum / frames, seam = boundary.similarity,
                    visibleRatio = visibility, cutRatio = cutCount.toFloat() / (frames - 1),
                )
                val result = LoopFramingPlan(duration, smoothLoopFocus(samples, duration),
                    usable = valid * 2 >= frames, score = metrics.rank(.5f))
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
            cache.writeText(buildString {
                appendLine("${file.length()}|${file.lastModified()}|${plan.durationMs}|${plan.usable}|${plan.score}")
                plan.samples.forEach { appendLine("${it.timeMs}|${it.focus.x}|${it.focus.y}") }
            })
        }
    }

    private fun read(cache: File, file: File): LoopFramingPlan? = runCatching {
        if (!cache.isFile || cache.length() > 4096) return null
        val lines = cache.readLines()
        val header = lines.first().split('|')
        if (header[0].toLong() != file.length()) return null
        LoopFramingPlan(header[2].toLong(), lines.drop(1).filter(String::isNotBlank).map {
            val p = it.split('|')
            LoopFocusSample(p[0].toLong(), LoopFocus(p[1].toFloat(), p[2].toFloat()))
        }, header[3].toBooleanStrict(), header[4].toFloat())
    }.getOrNull()

    private data class Measure(val focus: LoopFocus, val face: Boolean, val visible: Boolean,
        val signature: FloatArray, val quality: Float, val crop: Float)

    private fun signature(bitmap: Bitmap): FloatArray {
        val width = bitmap.width
        val height = bitmap.height
        val signature = FloatArray(64)
        for (y in 0 until 8) for (x in 0 until 8) {
            val color = bitmap.getPixel(((x + .5f) * width / 8).toInt().coerceAtMost(width - 1),
                ((y + .5f) * height / 8).toInt().coerceAtMost(height - 1))
            signature[y * 8 + x] = ((color shr 16 and 255) * .299f + (color shr 8 and 255) * .587f + (color and 255) * .114f)
        }
        return signature
    }

    private fun measure(bitmap: Bitmap, previous: LoopFocus): Measure {
        val width = bitmap.width
        val height = bitmap.height
        val signature = signature(bitmap)
        val mean = signature.average()
        val contrast = signature.maxOrNull()!! - signature.minOrNull()!!
        val visible = mean > 9 && mean < 249 && contrast > 12
        val quality = if (visible) (contrast / 100f).coerceIn(.2f, 1f) else 0f
        // Estimate how much of the salient content fits in a portrait viewport.
        fun cropAt(focus: LoopFocus): Float {
            val aspect = width.toFloat() / height
            val half = minOf(.5f, (9f / 16f) / aspect / 2f)
            val center = focus.x.coerceIn(half, 1f - half)
            var inside = 0f
            var all = 0f
            for (y in 1..6) for (x in 1..6) {
                val k = y * 8 + x
                val weight = abs(signature[k + 1] - signature[k - 1]) + abs(signature[k + 8] - signature[k - 8])
                all += weight
                if (abs((x + .5f) / 8f - center) <= half) inside += weight
            }
            return if (all > 0f) (inside / all).coerceIn(0f, 1f) else .5f
        }
        val evenWidth = width / 2 * 2
        if (visible && evenWidth >= 2 && height >= 2) {
            val resized = if (evenWidth == width) bitmap else Bitmap.createScaledBitmap(bitmap, evenWidth, height, true)
            val rgb = resized.copy(Bitmap.Config.RGB_565, false)
            try {
                if (rgb != null) {
                    val detected = arrayOfNulls<FaceDetector.Face>(4)
                    FaceDetector(evenWidth, height, detected.size).findFaces(rgb, detected)
                    val point = PointF()
                    val best = detected.filterNotNull().filter { it.confidence() >= .4f }.maxByOrNull { face ->
                        face.getMidPoint(point)
                        val distance = abs(point.x / evenWidth - previous.x) + abs(point.y / height - previous.y)
                        face.eyesDistance() * face.confidence() / (1f + distance)
                    }
                    if (best != null) {
                        best.getMidPoint(point)
                        val focus = LoopFocus((point.x / evenWidth).coerceIn(0f, 1f),
                            (point.y / height).coerceIn(0f, 1f))
                        return Measure(focus, true, true, signature, quality, maxOf(.7f, cropAt(focus)))
                    }
                }
            } catch (_: RuntimeException) {
                // The native detector is optional; use stable saliency when a face is not detectable.
            } finally {
                rgb?.recycle()
                if (resized !== bitmap) resized.recycle()
            }
        }
        // A bounded contrast centroid is a heuristic for non-face scenes, not identity detection.
        var xSum = 0f
        var ySum = 0f
        var weight = 0f
        for (y in 1..6) for (x in 1..6) {
            val k = y * 8 + x
            val edge = abs(signature[k + 1] - signature[k - 1]) + abs(signature[k + 8] - signature[k - 8])
            xSum += (x + .5f) / 8f * edge
            ySum += (y + .5f) / 8f * edge
            weight += edge
        }
        val focus = if (weight > 200f) LoopFocus((xSum / weight).coerceIn(.2f, .8f), (ySum / weight).coerceIn(.2f, .8f)) else previous
        return Measure(focus, false, visible, signature, quality, cropAt(focus))
    }
}
