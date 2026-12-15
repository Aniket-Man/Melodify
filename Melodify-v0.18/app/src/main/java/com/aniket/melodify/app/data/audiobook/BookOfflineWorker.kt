package com.aniket.melodify.app.data.audiobook

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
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
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

internal const val BOOK_WORK_TAG = "melodify-audiobook-offline"

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface BookOfflineEntryPoint {
    fun audiobooks(): AudiobookLibrary
    fun audiobookPlayback(): AudiobookPlayback
}

class BookOfflineWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val entry = EntryPointAccessors.fromApplication(applicationContext, BookOfflineEntryPoint::class.java)
        val library = entry.audiobooks()
        val id = inputData.getString("id") ?: return Result.failure()
        val book = library.book(id) ?: return Result.failure()
        val language = inputData.getString("language") ?: book.language
        val voice = inputData.getString("voice")
        val first = inputData.getInt("chapter", -1).takeIf { it >= 0 }
        val range = offlineIndices(book, first)
        if (book.isPdf) return preparePdf(entry, library, book, range, language, voice)
        if (range.last !in 0 until book.sectionCount) return Result.failure()

        return try {
            withTimeoutOrNull(8 * 60_000L) {
                for ((done, index) in range.withIndex()) {
                    setProgress(workDataOf("done" to done, "total" to range.count(), "page" to index + 1))
                    library.download(book, index) { bytes, total ->
                        setProgressAsync(workDataOf(
                            "done" to done, "total" to range.count(), "page" to index + 1,
                            "bytes" to bytes, "chapterBytes" to (total ?: -1L),
                        ))
                    }
                }
                Result.success()
            } ?: Result.retry()
        } catch (error: CancellationException) {
            throw error
        } catch (error: BookException) {
            Result.failure(workDataOf("error" to error.message.orEmpty()))
        } catch (_: IOException) {
            if (runAttemptCount < 2) Result.retry()
            else Result.failure(workDataOf("error" to "The download was interrupted. Retry to finish the remaining chapters."))
        } catch (_: Exception) {
            Result.failure(workDataOf("error" to "The audiobook couldn’t be prepared. Try again."))
        }
    }
    private suspend fun preparePdf(
        entry: BookOfflineEntryPoint, library: AudiobookLibrary, book: Audiobook,
        range: IntRange, language: String, voice: String?,
    ): Result = withContext(Dispatchers.IO) {
        if (range.isEmpty() || range.first < 0 || range.last >= book.pages) return@withContext Result.failure()
        val token = inputData.getString("token")
        val plans = library.offlinePlans
        val playback = entry.audiobookPlayback()
        val total = range.count()
        var done = range.count { library.downloaded(book, it, language, voice) }
        var promoted = false
        fun policy(phase: OfflinePhase, problem: String? = null) {
            if (token != null) plans.update(book.id, token) { plan ->
                if (plan.phase == OfflinePhase.PAUSED || plan.phase == OfflinePhase.CANCELLED) plan
                else plan.copy(phase = phase, done = done, total = total, problem = problem)
            }
        }
        fun playingPdf() = playback.preparing.value || playback.player.state.value.let { state ->
            val track = state.current
            track?.playbackMimeType == "audio/wav" && track.cursor() != null && (state.isPlaying || state.isBuffering)
        }
        val idle = combine(playback.player.state, playback.preparing) { _, _ -> !playingPdf() }
        suspend fun waitForPlayback() {
            if (!playingPdf()) return
            policy(OfflinePhase.WAITING)
            setProgress(workDataOf("done" to done, "total" to total, "waiting" to true))
            if (promoted) publish(done, total, "Waiting for narration to pause")
            idle.first { it }
        }
        suspend fun prepareOne(index: Int): Boolean = kotlinx.coroutines.supervisorScope {
            val page = async { library.preparePage(book, index, language, voice, pinned = true, shouldYield = ::playingPdf) }
            val watcher = launch { idle.first { !it }; page.cancel() }
            try {
                page.await()
                true
            } catch (cancelled: CancellationException) {
                currentCoroutineContext().ensureActive()
                false
            } catch (_: YieldOfflineNarration) {
                false
            } finally { watcher.cancel() }
        }
        try {
            withTimeoutOrNull(8 * 60_000L) {
                plans.pdfPreparation.withLock {
                    if (done < total && range.count() > 1) {
                        try {
                            setForeground(foreground(done, total, "Preparing audiobook offline"))
                            promoted = true
                        } catch (_: IllegalStateException) {
                            // Scheduled work still runs in a bounded chunk when Android disallows foreground promotion.
                        }
                    }
                    for (index in range) {
                        while (!library.downloaded(book, index, language, voice)) {
                            waitForPlayback()
                            policy(OfflinePhase.PREPARING)
                            setProgress(workDataOf("done" to done, "total" to total, "page" to index + 1))
                            if (promoted) publish(done, total, "Preparing page ${index + 1}")
                            if (prepareOne(index)) done++
                        }
                    }
                    policy(OfflinePhase.COMPLETED)
                    Result.success()
                }
            } ?: run { policy(OfflinePhase.QUEUED); Result.retry() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val message = (error as? BookException)?.message ?: "Offline preparation stopped. Try resuming from the saved pages."
            policy(OfflinePhase.BLOCKED, message)
            Result.failure(workDataOf("error" to message))
        }
    }

    private fun foreground(done: Int, total: Int, status: String): ForegroundInfo {
        val notification = NotificationCompat.Builder(applicationContext, "audiobook_offline")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(status)
            .setContentText("$done of $total pages")
            .setProgress(total, done, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .addAction(0, "Cancel", WorkManager.getInstance(applicationContext).createCancelPendingIntent(id))
            .build()
        if (Build.VERSION.SDK_INT >= 26) {
            applicationContext.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                NotificationChannel("audiobook_offline", "Offline audiobooks", NotificationManager.IMPORTANCE_LOW),
            )
        }
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(id.hashCode(), notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(id.hashCode(), notification)
    }

    private fun publish(done: Int, total: Int, status: String) {
        val info = foreground(done, total, status)
        applicationContext.getSystemService(NotificationManager::class.java)?.notify(info.notificationId, info.notification)
    }

}

internal fun WorkManager.prepareBook(
    book: Audiobook,
    chapter: Int?,
    language: String,
    voice: String?,
    wifiOnly: Boolean,
    charging: Boolean,
    token: String? = null,
): androidx.work.Operation {
    val constraints = Constraints.Builder()
        .setRequiresCharging(charging)
        .setRequiredNetworkType(when {
            book.isPdf -> NetworkType.NOT_REQUIRED
            wifiOnly -> NetworkType.UNMETERED
            else -> NetworkType.CONNECTED
        })
        .build()
    val request = OneTimeWorkRequestBuilder<BookOfflineWorker>()
        .setInputData(workDataOf("id" to book.id, "chapter" to (chapter ?: -1), "language" to language, "voice" to voice, "token" to token))
        .setConstraints(constraints)
        .addTag(BOOK_WORK_TAG)
        .addTag(book.id)
        .apply { if (token != null) addTag(token) }
        .build()
    return enqueueUniqueWork("audiobook-${book.id}", ExistingWorkPolicy.KEEP, request)
}
