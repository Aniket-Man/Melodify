package com.aniket.melodify.app.data.canvas

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.Base64
import org.json.JSONObject
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.sqrt

/** Already-decoded finalist samples: 256x256 RGB center crop matches S0 preprocessing.
 * No bitmaps or source frames survive analysis, and no additional video seek is required. */
internal class MobileClipFrame private constructor(internal val pixels: IntArray) {
    companion object {
        const val SIZE = 256
        fun capture(bitmap: Bitmap): MobileClipFrame {
            val side = minOf(bitmap.width, bitmap.height)
            val x=(bitmap.width-side)/2
            val y=(bitmap.height-side)/2
            val square=Bitmap.createBitmap(SIZE,SIZE,Bitmap.Config.ARGB_8888)
            try {
                Canvas(square).drawBitmap(bitmap,Rect(x,y,x+side,y+side),
                    RectF(0f,0f,SIZE.toFloat(),SIZE.toFloat()),Paint(Paint.FILTER_BITMAP_FLAG))
                return MobileClipFrame(IntArray(SIZE*SIZE).also {
                    square.getPixels(it,0,SIZE,0,0,SIZE,SIZE)
                })
            } finally { square.recycle() }
        }
    }
}

/** MobileCLIP2-S0 image-only session. The eight text embeddings were actually
 * computed from the pinned matching text encoder at build preparation time. */
internal class MobileClipLoopScorer private constructor(
    private val session: OrtSession, private val prompts: Map<String, FloatArray>,
) : Closeable {
    private val env=OrtEnvironment.getEnvironment()
    private val inputName=session.inputNames.single()
    private val plane=MobileClipFrame.SIZE*MobileClipFrame.SIZE
    private val input=ByteBuffer.allocateDirect(3*plane*4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    fun similarities(frame: MobileClipFrame): Map<String, Float> {
        for (i in frame.pixels.indices) {
            val pixel=frame.pixels[i]
            input.put(i,(pixel shr 16 and 255)/255f)
            input.put(i+plane,(pixel shr 8 and 255)/255f)
            input.put(i+2*plane,(pixel and 255)/255f)
        }
        input.rewind()
        val embedding=OnnxTensor.createTensor(env,input,longArrayOf(1,3,256,256)).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { result ->
                val out=result[0] as OnnxTensor
                val info=out.info as TensorInfo
                check(info.type==OnnxJavaType.FLOAT && info.shape.contentEquals(longArrayOf(1,512)))
                val buffer=out.floatBuffer
                check(buffer.remaining()==512)
                FloatArray(512).also { buffer.get(it) }
            }
        }
        val norm=sqrt(embedding.sumOf { (it*it).toDouble() }).toFloat()
        check(norm.isFinite() && norm>1e-6f)
        return prompts.mapValues { (_, vector) ->
            var dot=0f
            for (i in embedding.indices) dot += (embedding[i]/norm)*vector[i]
            check(dot.isFinite())
            dot.coerceIn(-1f,1f)
        }
    }

    fun score(frame: MobileClipFrame): Float {
        val scores=similarities(frame)
        return loopSemanticContrast(
            listOf("performance","closeup","scenic").map(scores::getValue),
            listOf("credits","empty","blurred").map(scores::getValue))
    }
    override fun close() = session.close()

    companion object {
        private const val PROMPT_SHA="8768effe980f40b1f34af73e8f50bc4fa90ba1d1a0a6f76dfde1418f037af300"
        fun open(context: Context): MobileClipLoopScorer {
            val raw=context.assets.open("loop-models/mobileclip-prompts.json").use { it.readBytes() }
            check(MessageDigest.getInstance("SHA-256").digest(raw)
                .joinToString("") { "%02x".format(it.toInt() and 255) }==PROMPT_SHA)
            val json=JSONObject(String(raw,Charsets.UTF_8))
            check(json.getInt("dimension")==512)
            val array=json.getJSONArray("prompts")
            val prompts=linkedMapOf<String,FloatArray>()
            for(i in 0 until array.length()) {
                val row=array.getJSONObject(i)
                val bytes=Base64.decode(row.getString("vector"),Base64.DEFAULT)
                check(bytes.size==512*4)
                val buffer=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                val values=FloatArray(512).also { buffer.get(it) }
                check(values.all(Float::isFinite) && kotlin.math.abs(values.sumOf { (it*it).toDouble() }-1.0)<.002)
                check(prompts.put(row.getString("key"),values)==null)
            }
            check(prompts.keys==setOf("performance","closeup","scenic","credits","empty","blurred","test_person","test_cat"))
            val model=context.assets.open("loop-models/mobileclip2-s0-vision-fp16.onnx").use { it.readBytes() }
            val session=OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(2)
                options.setInterOpNumThreads(1)
                OrtEnvironment.getEnvironment().createSession(model,options)
            }
            try {
                val info=session.inputInfo.values.single().info as TensorInfo
                val shape=info.shape
                check(info.type==OnnxJavaType.FLOAT && shape.size==4 && shape[0] in setOf(1L,-1L) &&
                    shape.copyOfRange(1,4).contentEquals(longArrayOf(3,256,256)))
                return MobileClipLoopScorer(session,prompts)
            } catch (e:Throwable) { session.close(); throw e }
        }
    }
}
