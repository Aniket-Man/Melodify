package com.aniket.melodify.app.ui.audiobook

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import android.speech.tts.Voice
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.aniket.melodify.app.data.audiobook.Audiobook
import com.aniket.melodify.app.data.audiobook.AudiobookLibrary
import com.aniket.melodify.app.data.audiobook.AudiobookPlayback
import com.aniket.melodify.app.data.audiobook.BOOK_WORK_TAG
import com.aniket.melodify.app.data.audiobook.BookBookmark
import com.aniket.melodify.app.data.audiobook.BookException
import com.aniket.melodify.app.data.audiobook.BookProgress
import com.aniket.melodify.app.data.audiobook.CoverChoice
import com.aniket.melodify.app.data.audiobook.cursor
import com.aniket.melodify.app.data.audiobook.prepareBook
import com.aniket.melodify.app.data.network.NetworkMonitor
import com.aniket.melodify.app.data.local.SettingsPreferences
import com.aniket.melodify.app.data.local.MiscSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class BookDraft(val book: Audiobook, val preview: String, val existing: Boolean)

@HiltViewModel
internal class AudiobooksViewModel @Inject constructor(
    val library: AudiobookLibrary,
    val playback: AudiobookPlayback,
    network: NetworkMonitor,
    settings: SettingsPreferences,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    private val workers = WorkManager.getInstance(context)
    val online = network.isOnline
    val appSettings = settings.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MiscSettings())
    val books = library.books.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val progress = library.progress.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val work = workers.getWorkInfosByTagFlow(BOOK_WORK_TAG)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _draft = MutableStateFlow<BookDraft?>(null)
    val draft = _draft.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()
    private val _catalog = MutableStateFlow("")
    val catalog = _catalog.asStateFlow()
    private val _message = MutableStateFlow<String?>(null)
    val message = _message.asStateFlow()
    private val _covers = MutableStateFlow<List<CoverChoice>>(emptyList())
    val covers = _covers.asStateFlow()
    private var coverBook: Audiobook? = null

    internal fun findCovers(book: Audiobook) = operate {
        clearCovers()
        val results = library.coverChoices(book)
        if (results.isEmpty()) throw BookException("No cover found. Keep the current cover or choose an image.")
        coverBook = book
        _covers.value = results
    }

    internal fun clearCovers() { _covers.value = emptyList(); coverBook = null }

    internal fun useCover(choice: CoverChoice) {
        val book = coverBook ?: return
        clearCovers()
        operate {
            val updated = library.setOnlineCover(book, choice)
            if (_draft.value?.book?.id == book.id) _draft.value = _draft.value?.let { it.copy(book = it.book.copy(cover = updated.cover)) }
        }
    }

    internal fun installScanPack(language: String) = operate {
        library.installOcr(language)
        _message.value = "On-device scan pack is ready."
    }

    internal fun removeScanPack(language: String) = operate {
        library.removeScanPack(language)
        _message.value = "Scan pack removed. Audio already prepared is kept."
    }

    internal fun installTranslationPacks(source: String, target: String, wifi: Boolean) = operate {
        library.installModels(source, target, wifi)
        _message.value = "Translation packs are ready."
    }

    internal fun setupScanning(book: Audiobook) = operate {
        library.installOcr(book.language)
        if (_draft.value?.book?.id == book.id && _draft.value?.preview.isNullOrBlank()) {
            try {
                val sample = library.scanPreview(book)
                _draft.value = _draft.value?.copy(preview = sample)
            } catch (error: BookException) {
                _message.value = "Scan pack installed. ${error.message}"
                return@operate
            }
        }
        _message.value = "On-device scan pack is ready."
    }

    private var operation: Job? = null
    private var previewJob: Job? = null
    private var sample: MediaPlayer? = null
    private var resumeAfterSample: (() -> Unit)? = null

    internal fun refresh(force: Boolean = false) = viewModelScope.launch {
        _catalog.value = "Loading LibriVox…"
        val successes = library.refreshCatalog(force)
        _catalog.value = if (successes < 2) "LibriVox couldn’t load every edition." else ""
    }

    internal fun pickPdf(uri: Uri) = operate {
        val (book, preview) = library.inspect(uri)
        _draft.value = BookDraft(book, preview, existing = false)
    }

    internal fun edit(book: Audiobook) { _draft.value = BookDraft(book, "", existing = true) }
    internal fun closeDraft() { stopPreview(); clearCovers(); _draft.value = null }
    internal fun dismissMessage() { _message.value = null; playback.clearError() }
    internal fun cancel() { operation?.cancel(); _busy.value = false }

    internal fun pickCover(book: Audiobook, uri: Uri, editing: Boolean) = operate {
        val updated = library.setCover(book, uri)
        if (editing) _draft.value = _draft.value?.copy(book = updated)
        else library.save(updated)
    }

    internal fun saveDraft(book: Audiobook, start: Boolean, onSaved: (Audiobook) -> Unit) = operate {
        if (book.title.isBlank()) throw BookException("Enter a book title.")
        val language = book.language.trim().let { if (it.isBlank()) "" else Locale.forLanguageTag(it).language }
        if (book.isPdf && (language.isBlank() || language == "und")) {
            throw BookException("Choose or enter the PDF’s original language.")
        }
        stopPreview()
        val saved = library.save(book.copy(title = book.title.trim(), author = book.author.trim(), language = language))
        _draft.value = null
        onSaved(saved)
        if (start) {
            val defaults = library.readerSettings.value
            val requested = defaults.language.ifBlank { saved.language }
            if (requested != saved.language) {
                // The explicit Language dialog can download models before starting.
                if (!library.modelsReady(saved.language, requested)) {
                    _message.value = "Book saved. Open Language to set up the translation packs, or choose Original."
                } else playback.play(saved, language = requested, voice = defaults.voice)
            } else playback.play(saved, language = saved.language, voice = defaults.voice.takeIf {
                defaults.language == saved.language
            } ?: saved.voice)
        }
    }

    internal fun relink(book: Audiobook, uri: Uri) = operate { library.relink(book, uri) }

    internal fun download(book: Audiobook, index: Int?, language: String, voice: String?, wifi: Boolean, charging: Boolean) {
        workers.prepareBook(book, index, language, voice, wifi, charging)
    }

    internal fun activeWork(book: Audiobook, all: List<WorkInfo>): WorkInfo? =
        all.firstOrNull { book.id in it.tags && !it.state.isFinished }

    internal fun cancelOffline(book: Audiobook) = workers.cancelUniqueWork("audiobook-${book.id}")

    internal fun removeOffline(book: Audiobook) = operate {
        withContext(Dispatchers.IO) { cancelOffline(book).result.get() }
        library.removeOffline(book)
        _message.value = "Offline audio removed."
    }

    internal fun delete(book: Audiobook, completed: () -> Unit) = operate {
        playback.cancelPreparation()
        withContext(Dispatchers.IO) { cancelOffline(book).result.get() }
        if (playback.player.state.value.current?.cursor()?.id == book.id) playback.player.stopAndClear()
        library.remove(book)
        completed()
    }

    internal fun removeBookmark(bookmark: BookBookmark) = operate { library.removeBookmark(bookmark.id) }

    internal fun models(book: Audiobook, target: String, wifiOnly: Boolean, finished: () -> Unit) = operate {
        library.installModels(book.language, target, wifiOnly)
        finished()
    }

    internal fun preview(language: String, voice: Voice?) {
        stopPreview()
        previewJob = viewModelScope.launch {
            try {
                val file = library.previewVoice(language, voice?.name)
                val player = playback.player
                val before = player.state.value
                if (before.isPlaying) {
                    player.pause()
                    resumeAfterSample = {
                        val now = player.state.value
                        if (now.current == before.current && !now.isPlaying) player.resume()
                    }
                }
                val media = MediaPlayer()
                sample = media
                media.setAudioAttributes(android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
                media.setDataSource(file.absolutePath)
                media.setOnPreparedListener { if (sample === it) it.start() }
                media.setOnCompletionListener { releasePreview() }
                media.setOnErrorListener { _, _, _ ->
                    _message.value = "The voice preview couldn’t play."
                    releasePreview()
                    true
                }
                media.prepareAsync()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                releasePreview()
                _message.value = if (error is BookException) error.message else "The voice preview couldn’t play."
            }
        }
    }

    private fun stopPreview() { previewJob?.cancel(); releasePreview() }

    private fun releasePreview() {
        sample?.release()
        sample = null
        val resume = resumeAfterSample
        resumeAfterSample = null
        resume?.invoke()
    }

    private fun operate(block: suspend () -> Unit) {
        operation?.cancel()
        _message.value = null
        operation = viewModelScope.launch {
            _busy.value = true
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _message.value = if (error is BookException) error.message else "Melodify couldn’t complete that action. Try again."
            } finally {
                _busy.value = false
            }
        }
    }

    override fun onCleared() { stopPreview() }
}

internal fun Audiobook.listenVariant(progress: BookProgress?): Pair<String, String?> {
    val variant = progress?.variant.orEmpty()
    return variant.substringBefore('/').ifBlank { language } to variant.substringAfter('/', "").ifBlank { voice }
}

internal fun languageName(tag: String): String =
    Locale.forLanguageTag(tag).getDisplayLanguage(Locale.getDefault()).ifBlank { "Original" }

internal fun bookTime(ms: Long): String {
    val seconds = (ms / 1000).coerceAtLeast(0)
    return if (seconds < 3600) "%d:%02d".format(seconds / 60, seconds % 60)
    else "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
}
