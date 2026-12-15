package com.aniket.melodify.app.data.audiobook

import android.content.Context
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/** Stable UI state for installed and queued model packs, separate from narration selection. */
internal class PdfNativeModelDownloads(context: Context) {
    private val app = context.applicationContext
    private val manager = WorkManager.getInstance(app)
    private val installer = PdfNativeModelInstaller(app)

    sealed interface State {
        data object Missing : State
        data object Waiting : State
        data object Installed : State
        data class Downloading(val downloadedBytes: Long, val totalBytes: Long) : State
        data class Failed(val message: String) : State
    }

    fun state(pack: PdfNativeModelInstaller.Pack): Flow<State> =
        manager.getWorkInfosForUniqueWorkFlow(PdfNativeModelDownloadWorker.name(pack))
            .onStart { emit(emptyList()) }
            .map { jobs ->
                if (installer.ready(pack) != null) return@map State.Installed
                val active = jobs.firstOrNull { !it.state.isFinished }
                val terminal = jobs.singleOrNull()
                when (active?.state) {
                    WorkInfo.State.RUNNING -> {
                        val total = pack.spec.assets.sumOf { it.bytes }
                        val received = active.progress
                            .getLong(PdfNativeModelDownloadWorker.DOWNLOADED, 0L)
                            .coerceIn(0L, total)
                        State.Downloading(received, total)
                    }
                    WorkInfo.State.BLOCKED, WorkInfo.State.ENQUEUED -> State.Waiting
                    else -> {
                        val error = terminal?.outputData?.getString(PdfNativeModelDownloadWorker.ERROR)
                        if (terminal?.state == WorkInfo.State.FAILED) {
                            State.Failed(error ?: "The download stopped. Try again.")
                        } else State.Missing
                    }
                }
            }
            .flowOn(Dispatchers.IO)
            .distinctUntilChanged()

    fun start(pack: PdfNativeModelInstaller.Pack, allowMobile: Boolean) =
        PdfNativeModelDownloadWorker.enqueue(manager, pack, allowMobile)

    fun cancel(pack: PdfNativeModelInstaller.Pack) =
        manager.cancelUniqueWork(PdfNativeModelDownloadWorker.name(pack))
}
