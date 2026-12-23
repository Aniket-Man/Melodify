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

internal class YoloPoseLoopPerson private constructor(private val session: OrtSession) : LoopPersonDetector {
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
        canvas.drawColor(Color.rgb(114,114,114))
        canvas.drawBitmap(bitmap,null,RectF(x.toFloat(),y.toFloat(),(x+w).toFloat(),(y+h).toFloat()),paint)
        square.getPixels(pixels,0,SIZE,0,0,SIZE,SIZE)
        val plane = SIZE*SIZE
        for (i in pixels.indices) {
            val p = pixels[i]
            input.put(i, (p shr 16 and 255)/255f)
            input.put(i+plane, (p shr 8 and 255)/255f)
            input.put(i+2*plane, (p and 255)/255f)
        }
        input.rewind()
        return OnnxTensor.createTensor(environment,input,longArrayOf(1,3,640,640)).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { result ->
                val out = result[0] as OnnxTensor
                check(out.info.shape.contentEquals(longArrayOf(1,56,8400)))
                val values = out.floatBuffer
                val boxes = mutableListOf<LoopPersonBox>()
                for (i in 0 until 8400) {
                    fun v(channel: Int) = values.get(channel*8400+i)
                    val score = v(4)
                    if (!score.isFinite() || score < .24f) continue
                    fun px(a: Float) = ((a-x)/w).coerceIn(0f,1f)
                    fun py(a: Float) = ((a-y)/h).coerceIn(0f,1f)
                    val body = LoopRegion(px(v(0)-v(2)/2), py(v(1)-v(3)/2),
                        px(v(0)+v(2)/2), py(v(1)+v(3)/2))
                    if (!body.valid()) continue
                    // Ignore face landmarks. BlazeFace supplies the protected head region.
                    val joints = (5..16).filter { v(7+3*it) >= .45f }
                    val pose = if (joints.size < 3) null else LoopRegion(
                        joints.minOf { px(v(5+3*it)) }, joints.minOf { py(v(6+3*it)) },
                        joints.maxOf { px(v(5+3*it)) }, joints.maxOf { py(v(6+3*it)) }
                    ).takeIf { it.valid() }
                    boxes += LoopPersonBox(body, score, pose)
                }
                suppressNanoDetPeople(boxes)
            }
        }
    }

    override fun close() { try { square.recycle() } finally { session.close() } }

    companion object {
        private const val SIZE = 640
        fun open(context: Context): YoloPoseLoopPerson {
            val bytes = context.assets.open("loop-models/yolo11s-pose.onnx").use { it.readBytes() }
            val session = OrtSession.SessionOptions().use { opts ->
                opts.setIntraOpNumThreads(2)
                opts.setInterOpNumThreads(1)
                OrtEnvironment.getEnvironment().createSession(bytes,opts)
            }
            try {
                val info = session.inputInfo.values.single().info as TensorInfo
                check(info.type == OnnxJavaType.FLOAT && info.shape.drop(1) == listOf(3L,640L,640L))
                return YoloPoseLoopPerson(session)
            } catch (e: Throwable) { session.close(); throw e }
        }
    }
}
