package com.aniket.melodify.app.data.canvas

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class DirectorSource(val file: File, val offset: Long, val start: Long,
    val length: Long, val score: Float, val targets: List<LoopRegion> = emptyList())

private fun floats(size: Int) = ByteBuffer.allocateDirect(size*4).order(ByteOrder.nativeOrder()).asFloatBuffer()

private class Prediction(context: Context, name: String) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val session = OrtSession.SessionOptions().use {
        it.setIntraOpNumThreads(2)
        it.setInterOpNumThreads(1)
        env.createSession(mapLoopModel(context,name),it)
    }
    fun run(input: FloatBuffer,vararg shape: Long): List<FloatArray> {
        input.rewind()
        return OnnxTensor.createTensor(env,input,shape).use { tensor ->
            session.run(mapOf(session.inputNames.single() to tensor)).use { result ->
                (0 until result.size()).map { index ->
                    val data = (result[index] as OnnxTensor).floatBuffer
                    FloatArray(data.remaining()).also { data.get(it) }
                }
            }
        }
    }
    override fun close() = session.close()
}

internal object LoopDirectorVision {
    private const val N = 48
    private data class Point(val x: Float, val y: Float, val confidence: Float)
    private class Frame(val bitmap: Bitmap, val target: LoopRegion) {
        var face = 0f
        var clippedFace = false
        var body = 0f
        var luma = 0f
        var contrast = 0f
        var cut = false
        var joints = emptyList<Point>()
    }

    private suspend fun decode(source: DirectorSource, frames: MutableList<Frame>) {
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(source.file.path)
            val w = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)!!.toInt()
            val h = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)!!.toInt()
            val width = (256*w/max(w,h)).coerceAtLeast(8)
            val height = (256*h/max(w,h)).coerceAtLeast(8)
            val times = (0 until 100).map { (source.length-1)*it/99 }
            val hardware = LoopHardwarePreview.read(source.file,source.offset,times,width,height)
            try {
                times.forEachIndexed { i,t ->
                    currentCoroutineContext().ensureActive()
                    val b = hardware?.frame(t) ?: if (android.os.Build.VERSION.SDK_INT >= 27)
                        reader.getScaledFrameAtTime((source.offset+t)*1000,MediaMetadataRetriever.OPTION_CLOSEST,width,height)
                    else reader.getFrameAtTime((source.offset+t)*1000,MediaMetadataRetriever.OPTION_CLOSEST)?.let { raw ->
                        Bitmap.createScaledBitmap(raw,width,height,true).also { if (it !== raw) raw.recycle() }
                    }
                    frames += Frame(checkNotNull(b),source.targets.getOrNull(i) ?: LoopRegion())
                }
            } finally { hardware?.close() }
        } finally { reader.release() }
    }

    private fun transitions(model: Prediction, frames: List<Frame>) {
        val tiny = Bitmap.createBitmap(48,27,Bitmap.Config.ARGB_8888)
        val pixels = IntArray(48*27)
        val buffer = floats(100*48*27*3)
        try {
            val canvas = Canvas(tiny)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            frames.forEach { f ->
                canvas.drawBitmap(f.bitmap,null,RectF(0f,0f,48f,27f),paint)
                tiny.getPixels(pixels,0,48,0,0,48,27)
                var sum = 0f
                var squares = 0f
                for (p in pixels) {
                    val r = (p shr 16 and 255).toFloat()
                    val g = (p shr 8 and 255).toFloat()
                    val b = (p and 255).toFloat()
                    buffer.put(r).put(g).put(b)
                    val l = (.299f*r+.587f*g+.114f*b)/255f
                    sum += l
                    squares += l*l
                }
                f.luma = sum/pixels.size
                f.contrast = sqrt(max(0f,squares/pixels.size-f.luma*f.luma))
            }
            val cuts = model.run(buffer,1,100,27,48,3).first()
            check(cuts.size == 100 && cuts.all { it.isFinite() })
            for (i in 1..99) frames[i].cut = cuts[i-1] >= .5f
        } finally { tiny.recycle() }
    }

    private fun faceModel(context: Context) = FaceLandmarker.createFromOptions(context,
        FaceLandmarker.FaceLandmarkerOptions.builder().setNumFaces(3)
            .setBaseOptions(BaseOptions.builder().setModelAssetPath("loop-models/face_landmarker.task").build()).build())
    private fun poseModel(context: Context) = PoseLandmarker.createFromOptions(context,
        PoseLandmarker.PoseLandmarkerOptions.builder().setNumPoses(2)
            .setBaseOptions(BaseOptions.builder().setModelAssetPath("loop-models/pose_landmarker_heavy.task").build()).build())

    private fun face(frame: Frame, model: FaceLandmarker) {
        val image = BitmapImageBuilder(frame.bitmap.copy(Bitmap.Config.ARGB_8888,false)).build()
        try {
            frame.face = model.detect(image).faceLandmarks().maxOfOrNull { points ->
                val nose = points[1]
                val center = frame.target.center
                val span = abs(points[33].x()-points[263].x()).coerceAtLeast(.001f)
                val yaw = abs(nose.x()-(points[33].x()+points[263].x())*.5f)/span
                val border = points.count { it.x() !in 0.01f..0.99f || it.y() !in 0.01f..0.99f }.toFloat()/points.size
                if (border > .08f && abs(nose.x()-center.x) < .20f) frame.clippedFace = true
                (1f-yaw*.65f-border*3-abs(nose.x()-center.x)*1.6f-abs(points[33].y()-points[263].y())).coerceIn(0f,1f)
            } ?: 0f
        } finally { image.close() }
    }

    private fun body(frame: Frame,model: PoseLandmarker) {
        val image = BitmapImageBuilder(frame.bitmap.copy(Bitmap.Config.ARGB_8888,false)).build()
        try {
            frame.body = model.detect(image).landmarks().maxOfOrNull { points ->
                val center = (points[11].x()+points[12].x())*.5f
                val visible = points.count { it.x() in 0f..1f && it.y() in 0f..1f && it.visibility().orElse(0f)>.45f }
                (visible.toFloat()/points.size-abs(center-frame.target.center.x)).coerceIn(0f,1f)
            } ?: 0f
        } finally { image.close() }
    }

    private class PoseInput {
        val bitmap = Bitmap.createBitmap(192,256,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val pixels = IntArray(192*256)
        val buffer = floats(pixels.size*3)
        fun estimate(frame: Frame, model: Prediction): List<Point> {
            val b = frame.bitmap
            val r = frame.target
            val height = max(r.height*b.height,r.width*b.width*4/3)*1.25f
            val width = height*.75f
            val left = r.center.x*b.width-width*.5f
            val top = r.center.y*b.height-height*.5f
            canvas.drawColor(android.graphics.Color.BLACK)
            canvas.drawBitmap(b,null,RectF(-left*192/width,-top*256/height,
                (b.width-left)*192/width,(b.height-top)*256/height),paint)
            bitmap.getPixels(pixels,0,192,0,0,192,256)
            for ((i,p) in pixels.withIndex()) {
                buffer.put(i,((p shr 16 and 255)-123.675f)/58.395f)
                buffer.put(i+pixels.size,((p shr 8 and 255)-116.28f)/57.12f)
                buffer.put(i+2*pixels.size,((p and 255)-103.53f)/57.375f)
            }
            val (x,y) = model.run(buffer,1,3,256,192)
            check(x.size == 133*384 && y.size == 133*512)
            fun peak(v: FloatArray,k: Int,n: Int): Int {
                var best = k*n
                for (i in best+1 until (k+1)*n) if (v[i]>v[best]) best=i
                return best
            }
            return List(133) { k ->
                val ix = peak(x,k,384)
                val iy = peak(y,k,512)
                Point((left+(ix%384)*width/384)/b.height,(top+(iy%512)*height/512)/b.height,min(x[ix],y[iy]).coerceIn(0f,1f))
            }
        }
    }

    // Kinetics-400 keypoint heatmaps use a square padded crop around all valid COCO joints.
    private fun dance(model: Prediction, frames: List<Frame>): Float {
        val points = frames.flatMap { it.joints.take(17) }.filter { it.confidence>.15f }
        if (points.isEmpty()) return 0f
        val left = points.minOf { it.x }
        val top = points.minOf { it.y }
        val w = points.maxOf { it.x }-left
        val h = points.maxOf { it.y }-top
        val scale = 64f/(1.25f*max(.05f,max(w,h)))
        val buffer = floats(17*N*64*64)
        frames.forEachIndexed { t,frame ->
            frame.joints.take(17).forEachIndexed { k,p ->
                val x = (p.x-left-w*.5f)*scale+32
                val y = (p.y-top-h*.5f)*scale+32
                if (p.confidence>.15f) for (j in max(0,y.toInt()-2)..min(63,y.toInt()+2))
                    for (i in max(0,x.toInt()-2)..min(63,x.toInt()+2)) {
                        val value = exp(-((i-x)*(i-x)+(j-y)*(j-y))/.72f)*p.confidence
                        buffer.put(((k*N+t)*64+j)*64+i,value)
                    }
            }
        }
        val scores = model.run(buffer,1,17,48,64,64).single()
        check(scores.size==400 && scores.all { it.isFinite() })
        return listOf(18,34,75,84,85,86,87,173,277,283,342,348,349).sumOf { scores[it].toDouble() }.toFloat().coerceIn(0f,1f)
    }

    suspend fun inspect(context: Context, sources: List<DirectorSource>): List<EditWindow> {
        require(sources.size in 1..4)
        // Bound decoded memory and native model lifetime even on long cinematic searches.
        if (sources.size > 2) return sources.chunked(2).flatMap { inspect(context,it) }
        val batches = sources.map { mutableListOf<Frame>() }
        try {
            sources.forEachIndexed { i,s -> decode(s,batches[i]) }
            Prediction(context,"transnetv2.onnx").use { model -> batches.forEach { transitions(model,it) } }
            val poses = batches.map { frames -> List(N) { frames[it*99/(N-1)] } }
            faceModel(context).use { model ->
                poses.forEach { frames -> for (frame in frames.filterIndexed { i,_ -> i%3==0 }) {
                    currentCoroutineContext().ensureActive()
                    face(frame,model)
                } }
            }
            poseModel(context).use { model ->
                poses.forEach { frames -> for (frame in frames.filterIndexed { i,_ -> i%6==0 }) {
                    currentCoroutineContext().ensureActive()
                    body(frame,model)
                } }
            }
            Prediction(context,"rtmpose.onnx").use { model ->
                val input = PoseInput()
                try {
                    poses.flatten().forEach { frame ->
                        currentCoroutineContext().ensureActive()
                        frame.joints = input.estimate(frame,model)
                    }
                } finally { input.bitmap.recycle() }
            }
            batches.flatten().forEach { it.bitmap.recycle() }
            return Prediction(context,"posec3d.onnx").use { model ->
                sources.mapIndexed { index,s ->
                    currentCoroutineContext().ensureActive()
                    val frames = poses[index]
                    val activity = dance(model,frames)
                    val cuts = batches[index]
                    val samples = frames.mapIndexed { i,f ->
                        val src = i*99/(N-1)
                        val cut = i>0 && ((i-1)*99/(N-1)+1..src).any { cuts[it].cut }
                        val prev = frames[max(0,i-1)]
                        val visible = f.joints.take(23).count { it.confidence>.25f }/23f
                        val moving = listOf(7,8,9,10,13,14,15,16,17,20,91,112).mapNotNull { k ->
                            val p = f.joints[k]
                            val q = prev.joints[k]
                            if (cut || min(p.confidence,q.confidence)<.25f) null
                            else hypot(p.x-q.x,p.y-q.y)
                        }
                        val motion = if (moving.isEmpty()) 0f else (moving.average().toFloat()*9f).coerceIn(0f,1f)
                        fun reference(step: Int): Frame {
                            val j = i-i%step
                            return if ((j*99/(N-1)+1..src).any { cuts[it].cut }) f else frames[j]
                        }
                        EditSample((s.length-1)*src/99,reference(3).face,motion,
                            .7f*visible+.3f*reference(6).body,(f.contrast*5).coerceIn(0f,1f),cut,f.target.center.x,f.luma,reference(3).clippedFace)
                    }
                    EditWindow(s.start,s.length,s.score,activity,samples)
                }
            }
        } finally { batches.forEach { frames -> frames.forEach { if (!it.bitmap.isRecycled) it.bitmap.recycle() } } }
    }
}
