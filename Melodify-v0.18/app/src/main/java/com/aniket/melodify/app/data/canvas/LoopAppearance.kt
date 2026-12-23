package com.aniket.melodify.app.data.canvas

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import java.nio.FloatBuffer
import kotlin.math.sqrt

/** One anonymous clothing reference per clip, discarded with the analyzer. */
internal class LoopAppearance(private val context: Context) : java.io.Closeable {
    private var reference: FloatArray? = null
    private var session: OrtSession? = null
    private var remaining = 4

    fun rank(frame: Bitmap, people: List<LoopSubject>, cut: Boolean): List<LoopSubject> {
        if (remaining <= 0) return people
        val candidates = people.filter { it.pose != null && it.region.height >= .28f && it.confidence >= .55f }
        if (candidates.isEmpty()) return people
        val anchor = reference
        if (anchor == null && (people.size != 1 || candidates.first().face == null)) return people
        if (anchor != null && (!cut || candidates.size < 2)) return people
        remaining--
        return try {
            val features = encode(frame, candidates.take(8))
            if (anchor == null) {
                reference = features.first()
                people
            } else {
                val scores = features.mapIndexed { i, f ->
                    i to f.indices.sumOf { (f[it]*anchor[it]).toDouble() }
                }.sortedByDescending { it.second }
                if (scores[0].second < .78 || scores[0].second - scores[1].second < .10) people
                else people.map { if (it === candidates[scores.first().first]) it.copy(recurrent = true) else it }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) {
            remaining = 0
            android.util.Log.w("LoopVision", "Appearance matching unavailable", e)
            people
        }
    }

    internal fun encode(frame: Bitmap, subjects: List<LoopSubject>): List<FloatArray> {
        require(subjects.size in 1..16)
        val env = OrtEnvironment.getEnvironment()
        val model = session ?: OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(2)
            env.createSession(context.assets.open("loop-models/osnet.onnx").use { it.readBytes() }, options)
        }.also { session = it }
        val plane = 128*256
        val data = FloatBuffer.allocate(16*3*plane)
        val crop = Bitmap.createBitmap(128,256,Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(crop)
            val pixels = IntArray(plane)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            subjects.forEachIndexed { index, person ->
                val r = person.region
                val dx = 128f/r.width
                val dy = 256f/r.height
                canvas.drawBitmap(frame, null, RectF(-dx*r.left,-dy*r.top,dx*(1-r.left),dy*(1-r.top)),paint)
                crop.getPixels(pixels,0,128,0,0,128,256)
                val start = index*3*plane
                for (i in pixels.indices) {
                    val p = pixels[i]
                    data.put(start+i, ((p shr 16 and 255)/255f-.485f)/.229f)
                    data.put(start+plane+i, ((p shr 8 and 255)/255f-.456f)/.224f)
                    data.put(start+2*plane+i, ((p and 255)/255f-.406f)/.225f)
                }
            }
        } finally { crop.recycle() }
        return OnnxTensor.createTensor(env,data,longArrayOf(16,3,256,128)).use { input ->
            model.run(mapOf(model.inputNames.single() to input)).use { result ->
                val output = (result[0] as OnnxTensor).floatBuffer
                List(subjects.size) {
                    val f = FloatArray(512)
                    output.get(f)
                    val norm = sqrt(f.sumOf { (it*it).toDouble() }).toFloat()
                    check(norm.isFinite() && norm > 0f)
                    FloatArray(512) { f[it]/norm }
                }
            }
        }
    }
    override fun close() { session?.close() }
}
