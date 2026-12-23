package com.aniket.melodify.app.data.canvas

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.exp
import kotlin.math.sqrt

internal data class LoopPersonBox(val region: LoopRegion, val confidence: Float, val pose: LoopRegion? = null)
internal interface LoopPersonDetector : Closeable {
    fun detect(bitmap: Bitmap): List<LoopPersonBox>
}

/** Apache-2.0 OpenCV Zoo NanoDet-Plus m-1.5x 416 INT8. Kotlin adaptation of
 * its letterbox, per-stride anchor, distribution focal loss decode and NMS.
 * The same serialized session serves all previews; no second network per frame. */
internal class NanoDetLoopPerson private constructor(private val session: OrtSession) : LoopPersonDetector {
    private val environment = OrtEnvironment.getEnvironment()
    private val inputName = session.inputNames.single()
    private val input = ByteBuffer.allocateDirect(3 * SIZE * SIZE * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val square = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
    private val pixels = IntArray(SIZE*SIZE)
    private val canvas = Canvas(square)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    override fun detect(bitmap: Bitmap): List<LoopPersonBox> {
        val scale = SIZE.toFloat()/maxOf(bitmap.width,bitmap.height)
        val w = (bitmap.width*scale).toInt().coerceIn(1,SIZE)
        val h = (bitmap.height*scale).toInt().coerceIn(1,SIZE)
        val x = (SIZE-w)/2
        val y = (SIZE-h)/2
        canvas.drawColor(Color.BLACK)
        canvas.drawBitmap(bitmap,null,RectF(x.toFloat(),y.toFloat(),(x+w).toFloat(),(y+h).toFloat()),paint)
        square.getPixels(pixels,0,SIZE,0,0,SIZE,SIZE)
        val plane = SIZE*SIZE
        // Match OpenCV Zoo demo's RGB conversion and channel normalization.
        for (i in pixels.indices) {
            val p = pixels[i]
            input.put(i, ((p shr 16 and 255)-103.53f)/57.375f)
            input.put(i+plane, ((p shr 8 and 255)-116.28f)/57.12f)
            input.put(i+2*plane, ((p and 255)-123.675f)/58.395f)
        }
        input.rewind()
        return OnnxTensor.createTensor(environment,input,longArrayOf(1,3,SIZE.toLong(),SIZE.toLong())).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { result ->
                val scores = mutableMapOf<Int, FloatBuffer>()
                val boxes = mutableMapOf<Int, FloatBuffer>()
                for (entry in result) {
                    val out = entry.value as? OnnxTensor ?: error("NanoDet non-tensor output")
                    val info = out.info as TensorInfo
                    val shape = info.shape
                    check(info.type == OnnxJavaType.FLOAT && shape.size in 2..3 &&
                        (shape.size==2 || shape[0]==1L)) { "NanoDet output shape: ${shape.contentToString()}" }
                    val rows = shape[shape.size-2].toInt()
                    val channels = shape.last().toInt()
                    check(rows in 1..2704 && channels in setOf(80,32))
                    val buffer = out.floatBuffer
                    check(buffer.remaining()==rows*channels)
                    val target = if(channels==80) scores else boxes
                    check(target.put(rows,buffer)==null)
                }
                check(scores.keys == boxes.keys && scores.size in 3..4) { "NanoDet unmatched heads" }
                val candidates = mutableListOf<LoopPersonBox>()
                for ((rows, confidence) in scores) {
                    val side = sqrt(rows.toDouble()).toInt()
                    check(side*side==rows)
                    val stride = when(side) { 52->8; 26->16; 13->32; 6,7->64; else->error("NanoDet grid $side") }
                    val distances = boxes.getValue(rows)
                    for (i in 0 until rows) {
                        val score = confidence.get(i*80)
                        check(score.isFinite() && score in 0f..1.001f)
                        if(score < .25f) continue
                        val cx = (i%side)*stride + .5f*(stride-1)
                        val cy = (i/side)*stride + .5f*(stride-1)
                        val d = FloatArray(4) { axis -> loopNanoDetDistance(distances,i*32+axis*8)*stride }
                        val region = LoopRegion(
                            ((cx-d[0]-x)/w).coerceIn(0f,1f), ((cy-d[1]-y)/h).coerceIn(0f,1f),
                            ((cx+d[2]-x)/w).coerceIn(0f,1f), ((cy+d[3]-y)/h).coerceIn(0f,1f))
                        if (region.valid()) candidates += LoopPersonBox(region, score.coerceAtMost(1f))
                    }
                }
                suppressNanoDetPeople(candidates)
            }
        }
    }

    override fun close() { try { square.recycle() } finally { session.close() } }

    companion object {
        private const val SIZE = 416
        fun open(context: Context): NanoDetLoopPerson {
            val bytes = context.assets.open("loop-models/nanodet-plus-int8.onnx").use { it.readBytes() }
            val session = OrtSession.SessionOptions().use { opts ->
                opts.setIntraOpNumThreads(2)
                opts.setInterOpNumThreads(1)
                OrtEnvironment.getEnvironment().createSession(bytes,opts)
            }
            try {
                val info = session.inputInfo.values.single().info as TensorInfo
                check(info.type == OnnxJavaType.FLOAT && info.shape.contentEquals(longArrayOf(1,3,416,416)))
                return NanoDetLoopPerson(session)
            } catch (e: Throwable) { session.close(); throw e }
        }
    }
}

/** Stable softmax expectation for one of the four eight-bin regression distributions. */
internal fun loopNanoDetDistance(logits: FloatBuffer, offset: Int): Float {
    val peak = (0..7).maxOf { logits.get(offset+it) }
    check(peak.isFinite())
    var mass=0.0; var weighted=0.0
    for (i in 0..7) {
        val p=exp((logits.get(offset+i)-peak).toDouble())
        mass+=p; weighted+=i*p
    }
    check(mass.isFinite() && mass>0)
    return (weighted/mass).toFloat()
}
internal fun suppressNanoDetPeople(candidates: List<LoopPersonBox>): List<LoopPersonBox> {
    fun iou(a: LoopRegion,b: LoopRegion): Float {
        val intersection = (minOf(a.right,b.right)-maxOf(a.left,b.left)).coerceAtLeast(0f) *
            (minOf(a.bottom,b.bottom)-maxOf(a.top,b.top)).coerceAtLeast(0f)
        return intersection/(a.width*a.height+b.width*b.height-intersection).coerceAtLeast(.000001f)
    }
    val keep = mutableListOf<LoopPersonBox>()
    for (box in candidates.sortedByDescending { it.confidence }) {
        if (keep.none { iou(it.region,box.region) > .6f }) keep += box
        if (keep.size == 12) break
    }
    return keep
}
