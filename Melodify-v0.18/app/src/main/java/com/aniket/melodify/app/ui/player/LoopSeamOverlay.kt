package com.aniket.melodify.app.ui.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.view.TextureView
import android.view.View
import com.aniket.melodify.app.data.canvas.seamBlendPixels

/** Best-effort playback seam smoothing for generated local clips. Two small
 * texture readbacks per wrap at most, no secondary decoder, no full-video export. */
internal class LoopSeamOverlay(context: Context) : View(context) {
    private var lastPosition = -1L
    private var previous: Bitmap? = null
    private var blend: Bitmap? = null
    private var started = 0L
    private var key: String? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val target = Rect()

    fun clear() {
        previous?.recycle(); previous = null
        blend = null
        lastPosition = -1L
        key = null
        invalidate()
    }

    fun synchronizeSource(source: String, enabled: Boolean) {
        if (!enabled || (key != null && key != source)) clear()
    }

    fun frame(view: TextureView, position: Long, duration: Long, source: String, enabled: Boolean) {
        if (!enabled || duration !in 3_000L..30_000L || !view.isAvailable || view.alpha < .9f) {
            if (key != null) clear()
            return
        }
        if (key != source) { clear(); key = source }
        val remaining = duration-position
        try {
            if (remaining in 0L..160L && previous == null) {
                previous = snapshot(view)
            }
            if (position in 0L..220L && lastPosition > duration-500L) {
                val before = previous
                previous = null
                try {
                    if (before != null) {
                        val after = view.getBitmap(before.width,before.height)
                        try {
                            if (after != null) {
                                val a = IntArray(before.width*before.height)
                                val b = IntArray(a.size)
                                before.getPixels(a,0,before.width,0,0,before.width,before.height)
                                after.getPixels(b,0,after.width,0,0,after.width,after.height)
                                val pixels = seamBlendPixels(a,b)
                                if (pixels != null) {
                                    blend = Bitmap.createBitmap(pixels,before.width,before.height,Bitmap.Config.ARGB_8888)
                                    started = SystemClock.elapsedRealtime()
                                    invalidate()
                                }
                            }
                        } finally { after?.recycle() }
                    }
                } finally { before?.recycle() }
            } else if (remaining > 500L) {
                previous?.recycle(); previous = null
            }
        } catch (_: Exception) {
            clear()
        }
        lastPosition = position
    }

    private fun snapshot(view: TextureView): Bitmap? {
        if (view.width <= 0 || view.height <= 0) return null
        val factor = minOf(1f,384f/maxOf(view.width,view.height))
        return view.getBitmap((view.width*factor).toInt().coerceAtLeast(1),
            (view.height*factor).toInt().coerceAtLeast(1))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bitmap = blend ?: return
        val fraction = ((SystemClock.elapsedRealtime()-started)/160f).coerceIn(0f,1f)
        if (fraction >= 1f) { blend = null; return }
        paint.alpha = ((1f-fraction)*255).toInt()
        target.set(0,0,width,height)
        canvas.drawBitmap(bitmap,null,target,paint)
        postInvalidateOnAnimation()
    }

    override fun onDetachedFromWindow() {
        clear()
        super.onDetachedFromWindow()
    }
}
