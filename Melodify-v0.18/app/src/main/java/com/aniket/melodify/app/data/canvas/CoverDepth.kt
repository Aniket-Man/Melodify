package com.aniket.melodify.app.data.canvas

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.util.LruCache
import java.nio.FloatBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class CoverRecipe(val focus: LoopFocus, val mask: Bitmap)
internal object CoverDepth {
    private const val N = 252
    private val cache = LruCache<String, CoverRecipe>(8)
    private val gate = Mutex()

    suspend fun recipe(context: Context, key: String, image: Bitmap) = withContext(Dispatchers.Default) {
        gate.withLock {
            cache.get(key) ?: run {
                coroutineContext.ensureActive()
                val focus = build(context, image)
                cache.put(key, focus)
                focus
            }
        }
    }

    internal fun analyze(context: Context, image: Bitmap): LoopFocus = build(context, image).focus

    private fun build(context: Context, image: Bitmap): CoverRecipe {
        val n = N*N
        val pixels = IntArray(n)
        val small = Bitmap.createBitmap(N,N,Bitmap.Config.ARGB_8888)
        try {
            Canvas(small).drawBitmap(image,null,Rect(0,0,N,N),Paint(Paint.FILTER_BITMAP_FLAG))
            small.getPixels(pixels,0,N,0,0,N,N)
        } finally { small.recycle() }
        val thumbnail = Bitmap.createBitmap(pixels, N, N, Bitmap.Config.ARGB_8888)
        val locked = try {
            LocalLoopVision.open(context, false).use { vision -> vision.detect(thumbnail).map { it.region } }
        } finally { thumbnail.recycle() }
        val data = FloatBuffer.allocate(n*3)
        for (i in pixels.indices) {
            val p = pixels[i]
            data.put(i, ((p shr 16 and 255)/255f-.485f)/.229f)
            data.put(i+n, ((p shr 8 and 255)/255f-.456f)/.224f)
            data.put(i+2*n, ((p and 255)/255f-.406f)/.225f)
        }
        val env = OrtEnvironment.getEnvironment()
        return OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(2)
            val bytes = context.assets.open("loop-models/depth-small.onnx").use { it.readBytes() }
            env.createSession(bytes,options).use { model ->
                OnnxTensor.createTensor(env,data,longArrayOf(1,3,252,252)).use { input ->
                    model.run(mapOf(model.inputNames.single() to input)).use { result ->
                        val depth = (result[0] as OnnxTensor).floatBuffer
                        check(depth.remaining() == n)
                        var weight = 0.0
                        var x = 0.0
                        var y = 0.0
                        for (i in 0 until n) {
                            val d = depth.get(i).coerceAtLeast(0f).toDouble()
                            val w = d*d
                            weight += w
                            x += (i%N+.5)*w
                            y += (i/N+.5)*w
                        }
                        check(weight.isFinite() && weight > 0)
                        val peak = (0 until n).maxOf { depth.get(it) }.coerceAtLeast(.00001f)
                        val mask = IntArray(n)
                        fun light(i: Int) = (pixels[i] shr 8) and 255
                        for (i in 0 until n) {
                            val u = i % N
                            val v = i / N
                            val fx = u.toFloat()/N
                            val fy = v.toFloat()/N
                            if (u !in 6 until N-6 || v !in 6 until N-6 ||
                                locked.any { fx in (it.left-.035f)..(it.right+.035f) && fy in (it.top-.035f)..(it.bottom+.035f) }) continue
                            // Reserve high-contrast strokes and their immediate surroundings.
                            var edge = 0
                            for (dy in -3..3) for (dx in -3..3) {
                                val j = i + dy*N + dx
                                edge = maxOf(edge, kotlin.math.abs(light(j-1)-light(j+1)), kotlin.math.abs(light(j-N)-light(j+N)))
                            }
                            val detail = (1f-edge/105f).coerceIn(0f,1f)
                            val far = (1f-depth.get(i)/peak).coerceIn(0f,1f)
                            val blue = (pixels[i] and 255) > (pixels[i] shr 16 and 255) + 10
                            val ripple = blue && fy > .48f
                            mask[i] = android.graphics.Color.rgb((255*detail*far).toInt(), if (ripple) 255 else 0, light(i))
                        }
                        CoverRecipe(LoopFocus((x/weight/N).toFloat().coerceIn(.25f,.75f),
                            (y/weight/N).toFloat().coerceIn(.25f,.75f)), Bitmap.createBitmap(mask, N, N, Bitmap.Config.ARGB_8888))
                    }
                }
            }
        }
    }
}
