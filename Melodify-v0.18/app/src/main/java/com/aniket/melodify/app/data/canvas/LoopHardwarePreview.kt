package com.aniket.melodify.app.data.canvas

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import kotlin.math.abs

/** Experimental preview-only sequential decode. The normal retriever remains the
 * baseline and fallback. No source-resolution frame or model state is retained. */
internal class LoopHardwarePreview private constructor(private val frames: Map<Long, Bitmap>) : AutoCloseable {
    fun frame(timeMs: Long): Bitmap? = frames[timeMs]?.copy(Bitmap.Config.ARGB_8888, false)
    override fun close() { frames.values.forEach { it.recycle() } }

    companion object {
        suspend fun read(file: File, startMs: Long, times: List<Long>, width: Int, height: Int): LoopHardwarePreview? {
            if (Build.VERSION.SDK_INT < 29 || times.isEmpty() || times.size > 100 ||
                width.toLong()*height*times.size*4 > 20L*1024*1024) return null
            val extractor = MediaExtractor()
            var codec: MediaCodec? = null
            val frames = mutableMapOf<Long, Bitmap>()
            val distance = mutableMapOf<Long, Long>()
            var success = false
            try {
                extractor.setDataSource(file.absolutePath)
                val track = (0 until extractor.trackCount).firstOrNull { i ->
                    extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
                } ?: return null
                val format = extractor.getTrackFormat(track)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
                // Restrict the proof-of-concept to low-resolution, upright SDR preview
                // renditions. The original full-resolution validation is unchanged.
                val w = format.getInteger(MediaFormat.KEY_WIDTH)
                val h = format.getInteger(MediaFormat.KEY_HEIGHT)
                if (maxOf(w,h) > 854 || w <= 0 || h <= 0 ||
                    intOr(format,MediaFormat.KEY_ROTATION,0) != 0 ||
                    intOr(format,MediaFormat.KEY_COLOR_TRANSFER,3) !in setOf(0,3) ||
                    intOr(format,MediaFormat.KEY_COLOR_STANDARD,0) !in setOf(0,1,2,4)) return null
                val decoder = MediaCodec.createDecoderByType(mime)
                codec = decoder
                if (!decoder.codecInfo.isHardwareAccelerated) return null
                format.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                decoder.configure(format,null,null,0)
                decoder.start()
                extractor.selectTrack(track)
                extractor.seekTo((startMs+times.first())*1000L,MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                if (extractor.sampleTime < 0L) return null
                val info = MediaCodec.BufferInfo()
                val deadline = SystemClock.elapsedRealtime()+4000L
                var eos = false
                var done = false
                var lastPts = Long.MIN_VALUE
                var outputCount = 0
                val targets = times.associateWith { (startMs+it)*1000L }
                val lastTarget = targets.values.maxOrNull() ?: return null
                while (!done && SystemClock.elapsedRealtime() < deadline && outputCount < 1000) {
                    currentCoroutineContext().ensureActive()
                    if (!eos) {
                        val input = decoder.dequeueInputBuffer(2_000)
                        if (input >= 0) {
                            val buffer = decoder.getInputBuffer(input) ?: return null
                            buffer.clear()
                            val size = extractor.readSampleData(buffer,0)
                            if (size < 0) {
                                decoder.queueInputBuffer(input,0,0,0L,MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                eos = true
                            } else {
                                val pts = extractor.sampleTime
                                if (pts < 0L) return null
                                decoder.queueInputBuffer(input,0,size,pts,0)
                                extractor.advance()
                            }
                        }
                    }
                    val output = decoder.dequeueOutputBuffer(info,2_000)
                    if (output < 0) continue
                    try {
                        val pts = info.presentationTimeUs
                        if (info.size > 0) {
                            outputCount++
                            if (pts < lastPts) return null
                            lastPts = pts
                            val wanted = targets.filter { (time,target) ->
                                val gap = abs(pts-target)
                                gap <= 80_000L && gap < (distance[time] ?: Long.MAX_VALUE)
                            }
                            if (wanted.isNotEmpty()) {
                                val image = decoder.getOutputImage(output) ?: return null
                                val bitmap = image.use {
                                    toBitmap(it,width,height,intOr(format,MediaFormat.KEY_COLOR_STANDARD,0),
                                        intOr(format,MediaFormat.KEY_COLOR_RANGE,2)==1)
                                } ?: return null
                                try {
                                    for ((time,target) in wanted) {
                                        val copy = bitmap.copy(Bitmap.Config.ARGB_8888,false) ?: return null
                                        frames.put(time,copy)?.recycle()
                                        distance[time]=abs(pts-target)
                                    }
                                } finally { bitmap.recycle() }
                            }
                            if (pts > lastTarget+80_000L) done = true
                        }
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) done = true
                    } finally { decoder.releaseOutputBuffer(output,false) }
                }
                if (!done || frames.size != times.size) return null
                success = true
                return LoopHardwarePreview(frames)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return null
            } finally {
                if (!success) frames.values.forEach { it.recycle() }
                runCatching { codec?.stop() }
                runCatching { codec?.release() }
                runCatching { extractor.release() }
            }
        }

        private fun intOr(f:MediaFormat, key:String, default:Int): Int =
            if (f.containsKey(key)) f.getInteger(key) else default

        private fun toBitmap(image: Image, dw:Int, dh:Int, standard:Int, full:Boolean): Bitmap? {
            if (image.format != ImageFormat.YUV_420_888 || image.planes.size != 3) return null
            val crop=image.cropRect
            if (crop.width()<=0 || crop.height()<=0) return null
            val p=image.planes
            val buffers=p.map { it.buffer }
            val offsets=buffers.map { it.position() }
            fun at(plane:Int,x:Int,y:Int): Int {
                val v=p[plane]
                return buffers[plane].get(offsets[plane]+y*v.rowStride+x*v.pixelStride).toInt() and 255
            }
            val pixels=IntArray(dw*dh)
            for (y in 0 until dh) for (x in 0 until dw) {
                val sx=crop.left+((x+.5f)*crop.width()/dw).toInt().coerceIn(0,crop.width()-1)
                val sy=crop.top+((y+.5f)*crop.height()/dh).toInt().coerceIn(0,crop.height()-1)
                pixels[y*dw+x]=loopPreviewRgb(at(0,sx,sy),at(1,sx/2,sy/2),at(2,sx/2,sy/2),standard,full)
            }
            return Bitmap.createBitmap(pixels,dw,dh,Bitmap.Config.ARGB_8888)
        }
    }
}

/** SDR 601/709 YUV conversion; clamps out-of-range pixels rather than wrapping. */
internal fun loopPreviewRgb(y:Int,u:Int,v:Int,standard:Int,full:Boolean): Int {
    val l=if (full) y.toDouble() else (y-16)*255.0/219.0
    val cb=(u-128)*(if (full) 1.0 else 255.0/224.0)
    val cr=(v-128)*(if (full) 1.0 else 255.0/224.0)
    val is709=standard==1
    val r=(l+(if(is709) 1.5748 else 1.402)*cr).toInt().coerceIn(0,255)
    val g=(l-(if(is709) .1873 else .344136)*cb-(if(is709) .4681 else .714136)*cr).toInt().coerceIn(0,255)
    val b=(l+(if(is709) 1.8556 else 1.772)*cb).toInt().coerceIn(0,255)
    return (255 shl 24) or (r shl 16) or (g shl 8) or b
}

/** Conservative three-channel parity guard on the sampled preview frames. */
internal fun loopPreviewMatches(reference: Bitmap, alternate: Bitmap): Boolean {
    if (reference.width != alternate.width || reference.height != alternate.height) return false
    val n = reference.width * reference.height
    val a = IntArray(n); val b = IntArray(n)
    reference.getPixels(a,0,reference.width,0,0,reference.width,reference.height)
    alternate.getPixels(b,0,reference.width,0,0,reference.width,reference.height)
    var error = 0L
    var outliers = 0
    for (i in a.indices) {
        val r = abs((a[i] shr 16 and 255)-(b[i] shr 16 and 255))
        val g = abs((a[i] shr 8 and 255)-(b[i] shr 8 and 255))
        val bl = abs((a[i] and 255)-(b[i] and 255))
        error += r+g+bl
        if (maxOf(r,g,bl)>20) outliers++
    }
    return error <= n*15L && outliers*100L <= n*3L
}
