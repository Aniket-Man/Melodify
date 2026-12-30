package com.aniket.melodify.app.data.canvas

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import com.google.android.gms.tasks.Tasks
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.imagesegmenter.ImageSegmenter
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.roundToInt

/** Analyze the actual cover once. Atlas channels are raw data: strength, motion family, local flow direction. */
internal object CoverRegions {
    const val HAIR = 51
    const val CLOTH = 102
    const val WATER = 153
    const val ATMOSPHERE = 204
    const val LIGHT = 255

    fun thumbnail(source: Bitmap, side: Int): Bitmap =
        Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).also {
            Canvas(it).drawBitmap(source, null, Rect(0, 0, side, side), Paint(Paint.FILTER_BITMAP_FLAG))
        }

    fun fingerprint(bitmap: Bitmap, width: Int, height: Int): String {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val bytes = ByteBuffer.allocate(8 + pixels.size * 4)
        bytes.putInt(width).putInt(height)
        pixels.forEach { bytes.putInt(it) }
        return MessageDigest.getInstance("SHA-256").digest(bytes.array())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    /** Google Selfie Multiclass model: 0 background, 1 hair, 2 body skin,
     * 3 face skin, 4 clothes, 5 accessories. Never animate skin/accessories. */
    fun segment(context: Context, bitmap: Bitmap): ByteArray {
        val image = BitmapImageBuilder(checkNotNull(bitmap.copy(Bitmap.Config.ARGB_8888, false))).build()
        try {
            return ImageSegmenter.createFromOptions(context, ImageSegmenter.ImageSegmenterOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath("loop-models/selfie-multiclass.tflite").build())
                .setRunningMode(RunningMode.IMAGE)
                .setOutputCategoryMask(true).setOutputConfidenceMasks(false).build()).use { model ->
                val mask = model.segment(image).categoryMask().orElseThrow { IllegalStateException("Missing cover segmentation") }
                try {
                    check(mask.width == bitmap.width && mask.height == bitmap.height)
                    val bytes = ByteBufferExtractor.extract(mask)
                    check(bytes.remaining() == bitmap.width * bitmap.height)
                    ByteArray(bytes.remaining()).also { bytes.get(it); check(it.all { label -> label.toInt() in 0..5 }) }
                } finally { mask.close() }
            }
        } finally { image.close() }
    }

    /** Real OCR boxes protect letterforms even on low-contrast album art. Fail closed if OCR fails. */
    fun textRegions(bitmap: Bitmap): List<LoopRegion> {
        val input = InputImage.fromBitmap(bitmap, 0)
        val result = mutableListOf<LoopRegion>()
        fun add(recognizer: com.google.mlkit.vision.text.TextRecognizer) {
            try {
                val text = Tasks.await(recognizer.process(input))
                for (block in text.textBlocks) for (line in block.lines) {
                    val b = line.boundingBox ?: continue
                    val region = LoopRegion(b.left.toFloat()/bitmap.width, b.top.toFloat()/bitmap.height,
                        b.right.toFloat()/bitmap.width, b.bottom.toFloat()/bitmap.height)
                    if (region.valid()) result += region
                }
            } finally { recognizer.close() }
        }
        add(TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS))
        add(TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build()))
        return result
    }

    fun direct(pixels: IntArray, depth: FloatArray, classes: ByteArray,
        subjects: List<LoopSubject>, text: List<LoopRegion>, n: Int): IntArray {
        require(n >= 24 && pixels.size == n*n && depth.size == pixels.size && classes.size == pixels.size)
        require(depth.all(Float::isFinite))
        val peak = depth.maxOrNull()!!.coerceAtLeast(.00001f)
        val floor = depth.minOrNull()!!
        val span = (peak-floor).coerceAtLeast(.00001f)
        val categories = IntArray(n*n)
        val amplitude = FloatArray(n*n)
        fun inside(x: Float, y: Float, region: LoopRegion, margin: Float) =
            x in (region.left-margin)..(region.right+margin) && y in (region.top-margin)..(region.bottom+margin)
        fun light(p: Int): Int = ((p shr 16 and 255)*54 + (p shr 8 and 255)*183 + (p and 255)*19)/256
        for (y in 5 until n-5) for (x in 5 until n-5) {
            val i = y*n+x
            val fx = (x+.5f)/n
            val fy = (y+.5f)/n
            if (text.any { inside(fx,fy,it,.018f) } ||
                subjects.any { s -> s.face?.let { inside(fx,fy,it,.016f) } == true }) continue
            val body = subjects.firstOrNull { inside(fx,fy,it.region,.012f) }
            val label = classes[i].toInt()
            val facing = body?.let { it.face == null && fy < it.region.top + it.region.height*.33f } == true
            if (facing || label in 2..3 || label == 5) continue
            val far = (1f-(depth[i]-floor)/span).coerceIn(0f,1f)
            val p = pixels[i]
            val r = p shr 16 and 255
            val g = p shr 8 and 255
            val b = p and 255
            val horizontal = abs(light(pixels[i-2*n])-light(pixels[i+2*n]))
            val vertical = abs(light(pixels[i-2])-light(pixels[i+2]))
            val edge = maxOf(horizontal, vertical)
            if (edge > 105) continue
            val kind = when {
                label == 1 -> HAIR
                label == 4 -> CLOTH
                label != 0 || body != null -> 0
                b > r+18 && g > r+5 && fy > .43f && horizontal > vertical*1.35f+4 -> WATER
                (b > r+12 || g > r+15) && far > .35f && edge < 45 -> ATMOSPHERE
                edge < 28 && light(p) > 48 && (far > .40f || span <= .00002f) -> LIGHT
                else -> 0
            }
            if (kind == 0) continue
            val detail = when (kind) {
                HAIR,CLOTH -> (1f-edge/210f).coerceIn(.25f,1f)
                WATER -> (1f-edge/180f).coerceIn(.15f,1f)
                else -> (1f-edge/65f).coerceIn(0f,1f)
            }
            categories[i] = kind
            amplitude[i] = detail * when (kind) {
                HAIR -> .85f
                CLOTH -> .65f
                WATER -> .85f
                ATMOSPHERE -> .40f + far*.35f
                else -> .35f
            }
        }
        // Erode and feather each region independently. A displaced pixel must have
        // sufficient distance from the face, letters, image edge and other layers.
        val out = IntArray(n*n) { Color.BLACK }
        for (y in 5 until n-5) for (x in 5 until n-5) {
            val i = y*n+x
            val kind = categories[i]
            if (kind == 0) continue
            var distance = 5
            for (dy in -5..5) for (dx in -5..5) {
                if (categories[i+dy*n+dx] != kind) distance = minOf(distance,maxOf(abs(dx),abs(dy)))
            }
            val strength = amplitude[i] * ((distance-1)/4f).coerceIn(0f,1f)
            if (strength <= .025f) continue
            // Approximate a tangent to depth contours, nudged by broad luminance gradients.
            val dx = (depth[i+4]-depth[i-4])/span
            val dy = (depth[i+4*n]-depth[i-4*n])/span
            val texture = (light(pixels[i+4*n])-light(pixels[i-4*n]))/255f
            val bend = (-dx/(abs(dx)+abs(dy)+.12f)+texture*.35f).coerceIn(-1f,1f)
            out[i] = Color.rgb((strength*255).roundToInt(),kind,((bend+1f)*127.5f).roundToInt())
        }
        return out
    }
}
