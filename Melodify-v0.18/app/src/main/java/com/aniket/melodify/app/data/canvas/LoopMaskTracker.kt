package com.aniket.melodify.app.data.canvas

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.masktracker.MaskTracker
import com.google.mediapipe.tasks.vision.masktracker.MaskTrackerOptions
import com.google.mediapipe.tasks.vision.masktracker.ObjectSelection

/** Only the chosen performer seeds a mask. Stop at a cut or loss of corroboration. */
internal class LoopMaskTracker(private val context: Context) : java.io.Closeable {
    private var tracker: MaskTracker? = null
    private var remaining = 10
    private var locked: Int? = null

    fun follow(bitmap: Bitmap, time: Long, cut: Boolean, id: Int?, lead: LoopSubject?, crowd: Boolean): LoopRegion? {
        if (remaining <= 0) return null
        if (cut || id != locked) {
            tracker?.reset()
            locked = null
        }
        if (id == null || (locked == null && (!crowd || lead?.pose == null))) return null
        remaining--
        return try {
            infer(bitmap, time, if (locked == null) lead?.region else null)?.also {
                locked = id
            } ?: run { close(); null }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { disable(e) }
        catch (e: LinkageError) { disable(e) }
    }

    private fun disable(error: Throwable): LoopRegion? {
        android.util.Log.w("LoopVision","Mask tracking unavailable",error)
        remaining = 0
        close()
        return null
    }

    internal fun infer(bitmap: Bitmap, time: Long, seed: LoopRegion?): LoopRegion? {
        val model = tracker ?: MaskTracker.createFromOptions(context,
            MaskTrackerOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath("loop-models/edge.task").build())
                .setRunningMode(RunningMode.VIDEO).build()).also { tracker = it }
        if (seed != null) model.addObject(1, ObjectSelection.ofBox(
            RectF(seed.left, seed.top, seed.right, seed.bottom)))
        val image = BitmapImageBuilder(checkNotNull(bitmap.copy(Bitmap.Config.ARGB_8888,false))).build()
        try {
            val result = model.trackForVideo(image,time)
            try {
                val box = result.trackedObjects().firstOrNull()?.boundingBox() ?: return null
                return LoopRegion(box.left,box.top,box.right,box.bottom).takeIf { it.valid() }
            } finally { result.masks().forEach { it.close() } }
        } finally { image.close() }
    }

    override fun close() {
        val old = tracker
        tracker = null
        locked = null
        old?.close()
    }
}
