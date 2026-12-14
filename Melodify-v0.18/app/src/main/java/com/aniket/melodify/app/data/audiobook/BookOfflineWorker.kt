package com.aniket.melodify.app.data.audiobook

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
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
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

internal const val BOOK_WORK_TAG = "melodify-audiobook-offline"

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface BookOfflineEntryPoint {
    fun audiobooks(): AudiobookLibrary
}

class BookOfflineWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val library = EntryPointAccessors.fromApplication(applicationContext, BookOfflineEntryPoint::class.java).audiobooks()
        val id = inputData.getString("id") ?: return Result.failure()
        val book = library.book(id) ?: return Result.failure()
        val language = inputData.getString("language") ?: book.language
        val voice = inputData.getString("voice")
        val first = inputData.getInt("chapter", -1)
        val range = if (first < 0) 0 until book.sectionCount else first..first
        if (range.last !in 0 until book.sectionCount) return Result.failure()

        return try {
            withTimeoutOrNull(8 * 60_000L) {
                for ((done, index) in range.withIndex()) {
                    setProgress(workDataOf("done" to done, "total" to range.count(), "page" to index + 1))
                    if (book.isPdf) library.preparePage(book, index, language, voice, pinned = true)
                    else library.download(book, index) { bytes, total ->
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
}

internal fun WorkManager.prepareBook(
    book: Audiobook,
    chapter: Int?,
    language: String,
    voice: String?,
    wifiOnly: Boolean,
    charging: Boolean,
) {
    val constraints = Constraints.Builder()
        .setRequiresCharging(charging)
        .setRequiredNetworkType(when {
            book.isPdf -> NetworkType.NOT_REQUIRED
            wifiOnly -> NetworkType.UNMETERED
            else -> NetworkType.CONNECTED
        })
        .build()
    val request = OneTimeWorkRequestBuilder<BookOfflineWorker>()
        .setInputData(workDataOf("id" to book.id, "chapter" to (chapter ?: -1), "language" to language, "voice" to voice))
        .setConstraints(constraints)
        .addTag(BOOK_WORK_TAG)
        .addTag(book.id)
        .build()
    enqueueUniqueWork("audiobook-${book.id}", ExistingWorkPolicy.KEEP, request)
}
