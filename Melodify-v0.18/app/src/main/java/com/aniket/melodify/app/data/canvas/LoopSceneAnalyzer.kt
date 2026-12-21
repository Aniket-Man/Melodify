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
    private const val CACHE_VERSION = 1

    suspend fun analyze(file: File, startMs: Long = 0, requestedDuration: Long? = null): LoopFramingPlan? =
        withContext(Dispatchers.IO) {
            val cache = File(file.path + ".frame-v$CACHE_VERSION")
            val cacheable = startMs == 0L && requestedDuration == null
            if (cacheable) read(cache, file)?.let { return@withContext it }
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
                val samples = mutableListOf<LoopFocusSample>()
                var valid = 0
                var frames = 0
                var faces = 0
                var cutCount = 0
                var previousSignature: FloatArray? = null
                var firstSignature: FloatArray? = null
                var previousFocus = LoopFocus()
                for (i in 0 until MAX_SAMPLES) {
                    currentCoroutineContext().ensureActive()
                    val time = (duration * i / MAX_SAMPLES).coerceAtMost(duration - 1)
                    val frame = if (Build.VERSION.SDK_INT >= 27) {
                        retriever.getScaledFrameAtTime((startMs + time) * 1000, MediaMetadataRetriever.OPTION_CLOSEST, dw, dh)
                    } else {
                        val raw = retriever.getFrameAtTime((startMs + time) * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
                        raw?.let { Bitmap.createScaledBitmap(it, dw, dh, true).also { scaled -> if (scaled !== it) it.recycle() } }
                    } ?: continue
                    try {
                        val result = measure(frame, previousFocus)
                        frames++
                        if (result.visible) {
                            valid++
                            if (result.face) faces++
                            previousFocus = result.focus
                            samples += LoopFocusSample(time, result.focus)
                        }
                        previousSignature?.let { old ->
                            if (old.indices.sumOf { k -> abs(old[k] - result.signature[k]).toDouble() } / old.size > 60) cutCount++
                        }
                        if (firstSignature == null) firstSignature = result.signature
                        previousSignature = result.signature
                    } finally { frame.recycle() }
                }
                if (frames == 0) return@withContext null
                val boundary = firstSignature?.let { first -> previousSignature?.let { last ->
                    first.indices.sumOf { i -> abs(first[i] - last[i]).toDouble() }.toFloat() / first.size / 255f
                } } ?: 0f
                val score = (valid.toFloat() / frames * .65f + faces.toFloat() / frames * .35f -
                    cutCount.toFloat() / frames * .15f - boundary * .10f)
                    .coerceIn(0f, 1f)
                val result = LoopFramingPlan(duration, smoothLoopFocus(samples, duration),
                    usable = valid * 2 >= frames, score = score)
                if (cacheable) save(file, result)
                result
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

    private data class Measure(val focus: LoopFocus, val face: Boolean, val visible: Boolean, val signature: FloatArray)

    private fun measure(bitmap: Bitmap, previous: LoopFocus): Measure {
        val width = bitmap.width
        val height = bitmap.height
        val signature = FloatArray(64)
        for (y in 0 until 8) for (x in 0 until 8) {
            val color = bitmap.getPixel((x * width / 8).coerceAtMost(width - 1), (y * height / 8).coerceAtMost(height - 1))
            signature[y * 8 + x] = ((color shr 16 and 255) * .299f + (color shr 8 and 255) * .587f + (color and 255) * .114f)
        }
        val mean = signature.average()
        val contrast = signature.maxOrNull()!! - signature.minOrNull()!!
        val visible = mean > 9 && mean < 249 && contrast > 12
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
                        return Measure(LoopFocus((point.x / evenWidth).coerceIn(0f, 1f),
                            (point.y / height).coerceIn(0f, 1f)), true, true, signature)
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
        return Measure(focus, false, visible, signature)
    }
}
