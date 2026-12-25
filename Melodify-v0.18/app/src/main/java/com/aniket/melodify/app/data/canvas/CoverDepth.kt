package com.aniket.melodify.app.data.canvas

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import coil.imageLoader
import java.nio.FloatBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class CoverRecipe(val focus: LoopFocus, val mask: Bitmap) {
    val hasMotion: Boolean = IntArray(mask.width*mask.height).let { pixels ->
        mask.getPixels(pixels,0,mask.width,0,0,mask.width,mask.height)
        pixels.any { (it shr 16 and 255) > 4 }
    }
}
internal object CoverDepth {
    internal const val N = 252
    private val cache = LruCache<String, CoverRecipe>(8)
    private val gate = Mutex()
    private val diskGate = Mutex()

    suspend fun recipe(context: Context, image: Bitmap): CoverRecipe = withContext(Dispatchers.IO) {
        val thumbnail = CoverRegions.thumbnail(image, 504)
        try {
            val fingerprint = CoverRegions.fingerprint(thumbnail, image.width, image.height)
            val disk = CoverRecipeStore(context.cacheDir)
            suspend fun cached(): CoverRecipe? = cache.get(fingerprint) ?: diskGate.withLock {
                disk.read(fingerprint)?.also { cache.put(fingerprint, it) }
            }
            cached()?.let { return@withContext it }
            gate.withLock {
                cached()?.let { return@withLock it }
                coroutineContext.ensureActive()
                android.util.Log.d("CoverDepth", "Analyzing original cover")
                val recipe = build(context, thumbnail) { coroutineContext.ensureActive() }
                coroutineContext.ensureActive()
                diskGate.withLock { disk.write(fingerprint, recipe) }
                cache.put(fingerprint, recipe)
                recipe
            }
        } finally { thumbnail.recycle() }
    }

    /** Only already-cached cover bytes, no new artwork acquisition. */
    suspend fun warmCached(context: Context, url: String?) {
        if (url.isNullOrBlank() || !safeToPrepareLoops(context) || gate.isLocked) return
        val request = coil.request.ImageRequest.Builder(context).data(url)
            .size(1280).allowHardware(false)
            .networkCachePolicy(coil.request.CachePolicy.DISABLED).build()
        val result = context.imageLoader.execute(request) as? coil.request.SuccessResult ?: return
        val bitmap = (result.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap ?: return
        if (safeToPrepareLoops(context)) recipe(context, bitmap)
    }

    internal fun analyze(context: Context, image: Bitmap): LoopFocus {
        val thumbnail = CoverRegions.thumbnail(image, 504)
        return try { build(context, thumbnail).focus } finally { thumbnail.recycle() }
    }

    private fun build(context: Context, image: Bitmap, checkpoint: () -> Unit = {}): CoverRecipe {
        val n = N*N
        val small = CoverRegions.thumbnail(image, N)
        val pixels = IntArray(n)
        val classes: ByteArray
        val subjects: List<LoopSubject>
        try {
            small.getPixels(pixels,0,N,0,0,N,N)
            classes = CoverRegions.segment(context, small)
            checkpoint()
            subjects = LocalLoopVision.open(context, false).use { vision -> vision.detect(small) }
        } finally { small.recycle() }
        checkpoint()
        val text = CoverRegions.textRegions(image)
        checkpoint()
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
                        val depthValues = FloatArray(n) { depth.get(it) }
                        val mask = CoverRegions.direct(pixels, depthValues, classes, subjects, text, N)
                        CoverRecipe(LoopFocus((x/weight/N).toFloat().coerceIn(.25f,.75f),
                            (y/weight/N).toFloat().coerceIn(.25f,.75f)), Bitmap.createBitmap(mask, N, N, Bitmap.Config.ARGB_8888))
                    }
                }
            }
        }
    }
}
