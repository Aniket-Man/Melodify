package com.aniket.melodify.app.data.canvas

import android.content.Context
import android.util.Log
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.multiprocess.RemoteCoroutineWorker
import androidx.work.multiprocess.RemoteListenableWorker
import androidx.work.multiprocess.RemoteWorkerService
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Only short-lived private file paths and scalar metadata cross Binder. No frame parcels. */
@androidx.annotation.Keep
class LoopEditWorker(context: Context, params: WorkerParameters) : RemoteCoroutineWorker(context,params) {
    override suspend fun doRemoteWork(): Result = gate.withLock {
        try {
            val paths = requireNotNull(inputData.getStringArray("paths"))
            val offsets = requireNotNull(inputData.getLongArray("offsets"))
            val lengths = requireNotNull(inputData.getLongArray("lengths"))
            val starts = requireNotNull(inputData.getLongArray("starts"))
            val scores = requireNotNull(inputData.getFloatArray("scores"))
            require(paths.size in 1..6)
            val sources = paths.mapIndexed { i,path ->
                val file = File(path)
                require(file.isFile && file.canonicalFile.parentFile == applicationContext.cacheDir.canonicalFile)
                require(offsets[i]>=0 && lengths[i] in 1000L..30000L)
                val targets = inputData.getFloatArray("regions$i")?.asList()?.chunked(4)?.map {
                    LoopRegion(it[0],it[1],it[2],it[3])
                }.orEmpty()
                DirectorSource(file,offsets[i],starts[i],lengths[i],scores[i],targets)
            }
            val output = inputData.getString("destination")
            val started = android.os.SystemClock.elapsedRealtime()
            if (output != null) {
                val temp = File(output)
                require(temp.name.endsWith(".partial.mp4") && temp.parentFile?.name == "best-part-loops-v1" &&
                    (listOf(applicationContext.cacheDir)+applicationContext.externalCacheDirs.filterNotNull()).any {
                        it.canonicalFile == temp.canonicalFile.parentFile?.parentFile
                    })
                val ok = withContext(Dispatchers.Main.immediate) {
                    BestPartClipStore(applicationContext).renderEdit(sources,temp)
                }
                Log.i("LoopDirector","render parts=${paths.size} ok=$ok ms=${android.os.SystemClock.elapsedRealtime()-started}")
                if (ok) Result.success() else Result.failure()
            } else {
                val windows = LoopDirectorVision.inspect(applicationContext,sources)
                val plans = loopPlans(windows,inputData.getLong("duration",0),inputData.getLong("beat",0))
                val shots = plans.firstOrNull().orEmpty()
                Log.i("LoopDirector","analyzed=${windows.size} shots=${shots.size} ms=${android.os.SystemClock.elapsedRealtime()-started}")
                val alternate = if (shots.isEmpty()) emptyList() else directLoop(windows,
                    inputData.getLong("duration",0),inputData.getLong("beat",0),shots,shots.size)
                Result.success(Data.Builder()
                    .apply { plans.drop(1).forEach { plan ->
                        putLongArray("plan${plan.size}",plan.flatMap { listOf(it.start,it.length) }.toLongArray())
                    } }
                    .putLongArray("alternate",alternate.flatMap { listOf(it.start,it.length) }.toLongArray())
                    .putLongArray("edit",shots.flatMap { listOf(it.start,it.length) }.toLongArray()).build())
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { Log.w("LoopDirector","Edit rejected",e); Result.failure() }
        catch (e: LinkageError) { Log.w("LoopDirector","Native model unavailable",e); Result.failure() }
    }

    companion object {
        private val gate = Mutex()
        internal suspend fun runEdit(context: Context, sources: List<DirectorSource>, duration: Long,
            beat: Long = 0, destination: File? = null, onSmaller: (List<List<EditShot>>) -> Unit = {},
            onAlternate: (List<EditShot>) -> Unit = {}): List<EditShot>? {
            val data = Data.Builder()
                .putString(RemoteListenableWorker.ARGUMENT_PACKAGE_NAME,context.packageName)
                .putString(RemoteListenableWorker.ARGUMENT_CLASS_NAME,RemoteWorkerService::class.java.name)
                .putStringArray("paths",sources.map { it.file.path }.toTypedArray())
                .putLongArray("offsets",sources.map { it.offset }.toLongArray())
                .putLongArray("starts",sources.map { it.start }.toLongArray())
                .putLongArray("lengths",sources.map { it.length }.toLongArray())
                .putFloatArray("scores",sources.map { it.score }.toFloatArray())
                .putLong("duration",duration).putLong("beat",beat)
            if (destination != null) data.putString("destination",destination.path)
            sources.forEachIndexed { index,s ->
                if (s.targets.isNotEmpty()) data.putFloatArray("regions$index",s.targets.flatMap {
                    listOf(it.left,it.top,it.right,it.bottom)
                }.toFloatArray())
            }
            val job = OneTimeWorkRequestBuilder<LoopEditWorker>().setInputData(data.build()).build()
            val manager = WorkManager.getInstance(context)
            var done = false
            return try {
                manager.enqueue(job)
                val info = withTimeoutOrNull(90000L) {
                    manager.getWorkInfoByIdFlow(job.id).first { it?.state?.isFinished == true }
                } ?: return null
                done = true
                if (info.state != WorkInfo.State.SUCCEEDED) return null
                if (destination != null) return emptyList()
                onSmaller((5 downTo 2).mapNotNull { n ->
                    info.outputData.getLongArray("plan$n")?.asList()?.chunked(2)?.map { EditShot(it[0],it[1]) }
                })
                info.outputData.getLongArray("alternate")?.asList()?.chunked(2)?.map { EditShot(it[0],it[1]) }?.let(onAlternate)
                info.outputData.getLongArray("edit")?.asList()?.chunked(2)?.map { EditShot(it[0],it[1]) }
            } finally {
                if (!done) manager.cancelWorkById(job.id)
            }
        }
    }
}
