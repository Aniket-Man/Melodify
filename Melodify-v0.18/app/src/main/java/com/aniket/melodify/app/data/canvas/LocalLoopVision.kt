package com.aniket.melodify.app.data.canvas

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facedetector.FaceDetector
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.floor
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter

/** One bounded CPU session per local analysis. No biometric identity is inferred. */
internal class LocalLoopVision private constructor(
    private val persons: LoopPersonDetector,
    private val faces: FaceDetector,
    private val pose: Interpreter?,
) : Closeable {
    private data class Box(val region: LoopRegion, val confidence: Float)

    fun detect(bitmap: Bitmap): List<LoopSubject> {
        // MPImage.close() recycles its backing Bitmap; retain the decoder frame for
        // pose, classical metrics and the caller. Copy only the small analysis frame.
        val image = BitmapImageBuilder(checkNotNull(bitmap.copy(Bitmap.Config.ARGB_8888, false))).build()
        val people: List<LoopPersonBox>
        val heads: List<Box>
        try {
            people = persons.detect(bitmap)
            heads = faces.detect(image).detections().mapNotNull { d ->
                val score = d.categories().maxOfOrNull { it.score() } ?: return@mapNotNull null
                region(d.boundingBox(), bitmap)?.let { Box(expand(it, .12f), score) }
            }.sortedByDescending { it.confidence }
        } finally { image.close() }

        // Associate head boxes to bodies once; never treat background dancers as one giant subject.
        val remaining = heads.toMutableList()
        val poseCandidates = people.sortedByDescending { it.confidence * it.region.width * it.region.height }.take(2)
        val subjects = people.map { p ->
            val body = p.region
            val head = remaining
                .filter { h -> h.region.center.x in body.left..body.right &&
                    h.region.center.y in (body.top - .03f)..(body.top + .50f * body.height) }
                .maxByOrNull { h ->
                    h.confidence - .4f * kotlin.math.abs(h.region.center.x - body.center.x) / body.width
                }
            if (head != null) remaining.remove(head)
            val composition = p.pose ?: if (pose != null && p in poseCandidates) estimatePose(bitmap, body) else null
            LoopSubject(body, p.confidence, head?.region, composition)
        }
        // Small or partially occluded bodies can be missed by the person detector.
        // Preserve unmatched heads, except those already inside an observed body.
        return subjects + remaining.filterNot { h ->
            people.any { p -> h.region.center.x in p.region.left..p.region.right &&
                h.region.center.y in p.region.top..p.region.bottom }
        }.map { h -> LoopSubject(h.region, h.confidence, h.region) }
    }

    private fun region(rect: RectF, bitmap: Bitmap): LoopRegion? =
        LoopRegion((rect.left / bitmap.width).coerceIn(0f, 1f), (rect.top / bitmap.height).coerceIn(0f, 1f),
            (rect.right / bitmap.width).coerceIn(0f, 1f), (rect.bottom / bitmap.height).coerceIn(0f, 1f))
            .takeIf { it.valid() }

    private fun expand(region: LoopRegion, ratio: Float): LoopRegion = LoopRegion(
        (region.left - region.width * ratio).coerceAtLeast(0f),
        (region.top - region.height * ratio).coerceAtLeast(0f),
        (region.right + region.width * ratio).coerceAtMost(1f),
        (region.bottom + region.height * ratio).coerceAtMost(1f))
    
    /** MoveNet SinglePose Lightning: analyze a person crop, not the entire crowd.
     * Letterboxing preserves proportions and is undone before mapping coordinates. */
    internal fun estimatePose(bitmap: Bitmap, target: LoopRegion): LoopRegion? {
        val interpreter = pose ?: return null
        val crop = expand(target, .08f)
        val x = floor(crop.left * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
        val y = floor(crop.top * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
        val w = (ceil(crop.right * bitmap.width).toInt() - x).coerceIn(1, bitmap.width - x)
        val h = (ceil(crop.bottom * bitmap.height).toInt() - y).coerceIn(1, bitmap.height - y)
        val scale = POSE_SIZE.toFloat() / maxOf(w, h)
        val dx = (POSE_SIZE - w * scale) / 2f
        val dy = (POSE_SIZE - h * scale) / 2f
        val inputBitmap = Bitmap.createBitmap(POSE_SIZE, POSE_SIZE, Bitmap.Config.ARGB_8888)
        try {
            Canvas(inputBitmap).apply {
                drawColor(Color.BLACK)
                drawBitmap(bitmap, android.graphics.Rect(x, y, x+w, y+h), RectF(dx, dy, dx+w*scale, dy+h*scale),
                    Paint(Paint.FILTER_BITMAP_FLAG))
            }
            val pixels = IntArray(POSE_SIZE * POSE_SIZE)
            inputBitmap.getPixels(pixels, 0, POSE_SIZE, 0, 0, POSE_SIZE, POSE_SIZE)
            val input = ByteBuffer.allocateDirect(pixels.size * 3).order(ByteOrder.nativeOrder())
            pixels.forEach { p -> input.put((p shr 16).toByte()).put((p shr 8).toByte()).put(p.toByte()) }
            input.rewind()
            val output = Array(1) { Array(1) { Array(17) { FloatArray(3) } } }
            interpreter.run(input, output)
            val points = output[0][0].filter { it[2] >= .35f && it.all(Float::isFinite) }.map {
                val px = ((it[1] * POSE_SIZE - dx) / scale + x) / bitmap.width
                val py = ((it[0] * POSE_SIZE - dy) / scale + y) / bitmap.height
                LoopFocus(px.coerceIn(0f, 1f), py.coerceIn(0f, 1f))
            }
            if (points.size < 4) return null
            return LoopRegion(points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y })
                .takeIf { it.valid() }?.let { expand(it, .08f) }
        } finally { inputBitmap.recycle() }
    }

    override fun close() {
        try { pose?.close() } finally {
            try { faces.close() } finally { persons.close() }
        }
    }

    companion object {
        private const val POSE_SIZE = 192
        private const val MODEL_DIR = "loop-models/"
        private fun options(name: String) = BaseOptions.builder().setModelAssetPath(MODEL_DIR + name).build()

        /** Throws on real model-loading failure; production analyzer handles classic fallback. */
        fun open(context: Context, usePose: Boolean, legacyPersonDetector: Boolean = false,
            allowLegacyFallback: Boolean = true): LocalLoopVision {
            fun legacy() = EfficientLoopPerson.open(context)
            val detector = if (legacyPersonDetector) legacy() else if (!allowLegacyFallback) NanoDetLoopPerson.open(context)
                else if (usePose) {
                    try { YoloPoseLoopPerson.open(context) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) {
                        android.util.Log.w("LoopVision", "Pose model unavailable", e)
                        FallbackLoopPerson.open(context)
                    }
                } else FallbackLoopPerson.open(context)
            try {
                val faceDetector = FaceDetector.createFromOptions(context, FaceDetector.FaceDetectorOptions.builder()
                    .setBaseOptions(options("blazeface-full-sparse.tflite"))
                    .setRunningMode(RunningMode.IMAGE)
                    .setMinDetectionConfidence(.35f)
                    .setMinSuppressionThreshold(.30f)
                    .build())
                try {
                    val poseDetector = if (usePose && detector !is YoloPoseLoopPerson) {
                        val bytes = context.assets.open(MODEL_DIR + "movenet-lightning-int8.tflite").use { it.readBytes() }
                        val buffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
                        buffer.put(bytes).rewind()
                        Interpreter(buffer, Interpreter.Options().apply { setNumThreads(2) }).also { i ->
                            try {
                                check(i.getInputTensor(0).shape().contentEquals(intArrayOf(1, POSE_SIZE, POSE_SIZE, 3)))
                                check(i.getInputTensor(0).dataType() == DataType.UINT8)
                                check(i.getOutputTensor(0).shape().contentEquals(intArrayOf(1, 1, 17, 3)))
                                check(i.getOutputTensor(0).dataType() == DataType.FLOAT32)
                            } catch (e: Throwable) { i.close(); throw e }
                        }
                    } else null
                    return LocalLoopVision(detector, faceDetector, poseDetector)
                } catch (e: Throwable) { faceDetector.close(); throw e }
            } catch (e: Throwable) { detector.close(); throw e }
        }
    }
}

/** Own one reusable IMAGE-mode detector session for a serialized loop generation.
 * Switching pose mode releases the previous model set; failed modes are not repeatedly opened. */
internal class LoopVisionSession(private val context: Context) : Closeable {
    private var vision: LocalLoopVision? = null
    private var mode: Boolean? = null
    private val failed = mutableSetOf<Boolean>()
    private val memo = LoopEvidenceMemo<List<LoopSubject>>(96)

    fun detect(bitmap: Bitmap, usePose: Boolean): List<LoopSubject> {
        val model = acquire(usePose)
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val key = loopFrameEvidenceKey(pixels, bitmap.width, bitmap.height, usePose)
        return memo.getOrCompute(key) { model.detect(bitmap) }
    }

    fun acquire(usePose: Boolean): LocalLoopVision {
        check(usePose !in failed) { "Vision mode unavailable in this generation" }
        vision?.takeIf { mode == usePose }?.let { return it }
        releaseVision()
        return try {
            LocalLoopVision.open(context.applicationContext, usePose).also {
                vision = it
                mode = usePose
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            failed += usePose
            throw error
        } catch (error: LinkageError) {
            failed += usePose
            throw error
        }
    }

    fun invalidate(usePose: Boolean) {
        failed += usePose
        memo.clear()
        if (mode == usePose) releaseVision()
    }

    override fun close() { memo.clear(); releaseVision() }

    private fun releaseVision() {
        val active = vision
        vision = null
        mode = null
        runCatching { active?.close() }
    }
}

/** The prior model is only a recovery path, or an explicit comparator in QA. */
private class EfficientLoopPerson(private val detector: ObjectDetector) : LoopPersonDetector {
    override fun detect(bitmap: Bitmap): List<LoopPersonBox> {
        val image = BitmapImageBuilder(checkNotNull(bitmap.copy(Bitmap.Config.ARGB_8888,false))).build()
        try {
            return detector.detect(image).detections().mapNotNull { d ->
                val score = d.categories().firstOrNull { it.categoryName()=="person" }?.score() ?: return@mapNotNull null
                val r = d.boundingBox()
                val box = LoopRegion((r.left/bitmap.width).coerceIn(0f,1f),(r.top/bitmap.height).coerceIn(0f,1f),
                    (r.right/bitmap.width).coerceIn(0f,1f),(r.bottom/bitmap.height).coerceIn(0f,1f))
                if (box.valid()) LoopPersonBox(box,score) else null
            }.sortedByDescending { it.confidence }
        } finally { image.close() }
    }
    override fun close() = detector.close()
    companion object {
        fun open(context: Context) = EfficientLoopPerson(ObjectDetector.createFromOptions(context,
            ObjectDetector.ObjectDetectorOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath("loop-models/efficientdet-lite0-int8.tflite").build())
                .setRunningMode(RunningMode.IMAGE).setCategoryAllowlist(listOf("person"))
                .setScoreThreshold(.25f).setMaxResults(12).build()))
    }
}
private class FallbackLoopPerson(private val context: Context, private var active: LoopPersonDetector,
    private var legacy: Boolean) : LoopPersonDetector {
    override fun detect(bitmap: Bitmap): List<LoopPersonBox> = try {
        active.detect(bitmap)
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
      catch (e: Exception) { recover(e,bitmap) }
      catch (e: LinkageError) { recover(e,bitmap) }
    private fun recover(error: Throwable, bitmap: Bitmap): List<LoopPersonBox> {
        if (legacy) throw error
        android.util.Log.w("LoopVision","NanoDet inference failed; using EfficientDet recovery",error)
        runCatching { active.close() }
        active=EfficientLoopPerson.open(context)
        legacy=true
        return active.detect(bitmap)
    }
    override fun close() = active.close()
    companion object {
        fun open(context: Context): FallbackLoopPerson {
            try { return FallbackLoopPerson(context,NanoDetLoopPerson.open(context),false) }
            catch (e:kotlinx.coroutines.CancellationException) { throw e }
            catch(e:Exception) { android.util.Log.w("LoopVision","NanoDet unavailable; using EfficientDet",e) }
            catch(e:LinkageError) { android.util.Log.w("LoopVision","NanoDet runtime unavailable; using EfficientDet",e) }
            return FallbackLoopPerson(context,EfficientLoopPerson.open(context),true)
        }
    }
}
