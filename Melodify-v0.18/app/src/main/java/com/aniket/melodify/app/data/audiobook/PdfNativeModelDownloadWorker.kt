package com.aniket.melodify.app.data.audiobook

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException

/** Persist a user-requested pack download across screen changes and process restarts. */
class PdfNativeModelDownloadWorker(context: Context, parameters: WorkerParameters) :
    CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val pack = PdfNativeModelInstaller.Pack.entries.firstOrNull {
            it.name == inputData.getString(PACK)
        } ?: return Result.failure()
        val installer = PdfNativeModelInstaller(applicationContext)
        if (installer.ready(pack) != null) return Result.success()
        val mobile = inputData.getBoolean(MOBILE, false)
        val title = when (pack) {
            PdfNativeModelInstaller.Pack.TRANSLATION -> "Downloading IndicTrans2"
            PdfNativeModelInstaller.Pack.VOICE -> "Downloading Mithi Edge"
        }
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(
            NotificationChannel(CHANNEL, "Audiobook model downloads", NotificationManager.IMPORTANCE_LOW),
        )
        val notificationId = 0x4d00 + pack.ordinal
        val cancel = WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)
        fun notification(done: Long, total: Long) = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setContentTitle(title)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setProgress(100, if (total > 0) ((100L * done) / total).toInt().coerceIn(0, 100) else 0, total <= 0)
            .addAction(0, "Cancel", cancel)
            .build()
        return try {
            val started = notification(0, 0)
            val foreground = try {
                setForeground(if (Build.VERSION.SDK_INT >= 29) {
                    ForegroundInfo(notificationId, started, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                } else ForegroundInfo(notificationId, started))
                true
            } catch (_: IllegalStateException) {
                false
            } catch (_: SecurityException) {
                false
            }
            var lastReport = -1L
            installer.install(pack, allowMobile = { mobile }) { done, total ->
                val now = SystemClock.elapsedRealtime()
                if (lastReport < 0 || now - lastReport >= 750 || done == total) {
                    lastReport = now
                    setProgressAsync(workDataOf(DOWNLOADED to done, TOTAL to total))
                    if (foreground) manager?.notify(notificationId, notification(done, total))
                }
            }
            Result.success()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: IOException) {
            currentCoroutineContext().ensureActive()
            val reason = error.message.orEmpty()
            if (runAttemptCount < 2 && !reason.contains("storage") && !reason.contains("checksum")) Result.retry()
            else Result.failure(workDataOf(ERROR to reason.ifBlank { "The model download stopped. Try again." }))
        }
    }

    internal companion object {
        private const val CHANNEL = "audiobook_model_downloads"
        const val PACK = "pack"
        const val MOBILE = "allowMobile"
        const val DOWNLOADED = "downloadedBytes"
        const val TOTAL = "totalBytes"
        const val ERROR = "error"

        fun name(pack: PdfNativeModelInstaller.Pack) = "pdf-model-${pack.spec.key}"

        fun enqueue(manager: WorkManager, pack: PdfNativeModelInstaller.Pack, allowMobile: Boolean) =
            manager.enqueueUniqueWork(
                name(pack),
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<PdfNativeModelDownloadWorker>()
                    .setInputData(workDataOf(PACK to pack.name, MOBILE to allowMobile))
                    .setConstraints(
                        Constraints.Builder()
                            .setRequiredNetworkType(if (allowMobile) NetworkType.CONNECTED else NetworkType.UNMETERED)
                            .build(),
                    )
                    .build(),
            )
    }
}
