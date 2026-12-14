package com.aniket.melodify.app.data.audiobook

import android.net.Uri
import com.aniket.melodify.app.playback.AUDIOBOOK_SCHEME
import com.aniket.melodify.app.playback.MediaType
import com.aniket.melodify.app.playback.MusicPlayer
import com.aniket.melodify.app.playback.MusicPlayerState
import com.aniket.melodify.app.playback.PlayableTrack
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class BookCursor(val id: String, val index: Int, val language: String, val voice: String?)

internal fun PlayableTrack.cursor(): BookCursor? {
    if (mediaType != MediaType.AUDIOBOOK_SECTION) return null
    val uri = Uri.parse(playbackUrl ?: return null)
    return BookCursor(
        id = uri.authority ?: return null,
        index = uri.pathSegments.firstOrNull()?.toIntOrNull() ?: return null,
        language = uri.getQueryParameter("lang").orEmpty(),
        voice = uri.getQueryParameter("voice"),
    )
}

internal fun Audiobook.queue(language: String, voice: String?): List<PlayableTrack> =
    (0 until sectionCount).map { index ->
        val section = sections.getOrNull(index)
        val uri = Uri.Builder().scheme(AUDIOBOOK_SCHEME).authority(id).appendPath(index.toString())
            .appendQueryParameter("lang", language)
            .apply { voice?.let { appendQueryParameter("voice", it) } }
            .build()
        PlayableTrack(
            title = if (isPdf) "Page ${index + 1}" else sectionTitle(index),
            artist = author.ifBlank { "Unknown author" },
            album = title,
            artworkUrl = cover,
            internalTrackId = "book:$id:$index",
            playbackUrl = uri.toString(),
            playbackMimeType = if (isPdf) "audio/wav" else "audio/mpeg",
            durationMs = section?.durationMs,
            mediaType = MediaType.AUDIOBOOK_SECTION,
            trackNumber = index + 1,
        )
    }

@Singleton
internal class AudiobookPlayback @Inject constructor(
    private val library: AudiobookLibrary,
    val player: MusicPlayer,
    private val scope: CoroutineScope,
) {
    private val _preparing = MutableStateFlow(false)
    val preparing = _preparing.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()
    private var request: Job? = null
    private var requestGeneration = 0L

    init {
        scope.launch(Dispatchers.Main.immediate) {
            var last: MusicPlayerState? = null
            var writtenAt = 0L
            var previousTickPosition = 0L
            player.state.collect { next ->
                val cursor = next.current?.cursor()
                val previous = last
                val previousCursor = previous?.current?.cursor()
                val now = android.os.SystemClock.elapsedRealtime()
                val jump = kotlin.math.abs(next.positionMs - previousTickPosition) > 2_000L
                if (cursor != previousCursor && previousCursor != null) {
                    checkpoint(previousCursor, previous)
                }
                val changed = cursor != previousCursor || previous == null ||
                    previous.isPlaying != next.isPlaying || previous.speed != next.speed
                if (cursor != null && (changed || now - writtenAt >= 4_000 || jump)) {
                    checkpoint(cursor, next)
                    writtenAt = now
                }
                previousTickPosition = next.positionMs
                last = next
            }
        }
        scope.launch {
            kotlinx.coroutines.flow.combine(
                player.state.map { state -> state.current?.cursor()?.takeIf { state.isPlaying } },
                preparing,
            ) { cursor, preparing -> cursor.takeUnless { preparing } }
                .distinctUntilChanged().collectLatest { cursor ->
                    if (cursor == null) return@collectLatest
                    val book = library.book(cursor.id)?.takeIf(Audiobook::isPdf) ?: return@collectLatest
                    delay(300)
                    val next = cursor.index + 1
                    if (next < book.pages) {
                        try {
                            library.preparePage(book, next, cursor.language, cursor.voice)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            // An explicit seek or Media3 load surfaces the error for the selected page.
                        }
                    }
                }
        }
    }

    fun play(
        book: Audiobook,
        chapter: Int? = null,
        position: Long? = null,
        paragraph: Int? = null,
        language: String? = null,
        voice: String? = null,
        preservePlayIntent: Boolean = false,
    ) {
        val generation = ++requestGeneration
        request?.cancel()
        _error.value = null
        request = scope.launch(Dispatchers.Main.immediate) {
            val before = player.state.value
            if (before.isJamActive || before.isCasting) {
                _error.value = "Disconnect Cast or leave the Jam before playing an audiobook."
                _preparing.value = false
                return@launch
            }
            val active = before.current?.cursor()?.takeIf { it.id == book.id }
            val saved = library.progressFor(book.id)
            val savedVariant = saved?.variant.orEmpty()
            val preferences = library.readerSettings.value
            val preferred = preferences.language.takeIf { book.isPdf && !it.isBlank() }
            val target = language ?: active?.language ?: savedVariant.substringBefore('/').ifBlank { preferred ?: book.language }
            val selectedVoice = when {
                language != null -> voice ?: book.voice.takeIf { target == book.language }
                active != null -> active.voice
                savedVariant.isNotBlank() -> savedVariant.substringAfter('/', "").ifBlank { null }
                target == preferences.language -> preferences.voice
                else -> book.voice.takeIf { target == book.language }
            }
            if (book.isPdf && (target.isBlank() || book.language.isBlank())) {
                _error.value = "Choose the PDF’s original language in Edit book details."
                _preparing.value = false
                return@launch
            }
            val index = chapter ?: active?.index ?: saved?.section ?: book.firstReadablePage
            if (index !in 0 until book.sectionCount) {
                _preparing.value = false
                return@launch
            }
            val variant = library.variant(target, selectedVoice)
            _preparing.value = true
            try {
                if (book.isPdf) library.preparePage(book, index, target, selectedVoice)
                if (generation != requestGeneration || player.state.value.current != before.current) return@launch
                val oldPosition = player.state.value.positionMs
                val oldParagraph = if (book.isPdf && active != null && active.index == index &&
                    (active.language != target || active.voice != selectedVoice)) withContext(Dispatchers.IO) {
                    library.preparedPage(book, index, active.language, active.voice)
                        ?.takeIf(PreparedPage::timingsValid)?.paragraphAt(oldPosition)
                } else null
                val anchor = paragraph ?: when {
                    chapter != null -> null
                    active != null && book.isPdf && (active.language != target || active.voice != selectedVoice) ->
                        oldParagraph ?: throw BookException("The current paragraph could not be matched. Keep the current language or choose a page.")
                    savedVariant.isNotBlank() && savedVariant != variant -> saved?.paragraph
                    else -> null
                }
                val fromAnchor = anchor?.let {
                    withContext(Dispatchers.IO) { library.preparedPage(book, index, target, selectedVoice)?.seekStart(it) }
                }
                if (anchor != null && fromAnchor == null) {
                    throw BookException("This paragraph couldn’t be located in the new audio. Your place was kept.")
                }
                val resume = fromAnchor ?: position ?: if (chapter == null) {
                    if (active != null && anchor == null) oldPosition
                    else saved?.positionMs?.takeIf { savedVariant == variant || !book.isPdf } ?: 0
                } else 0
                // A song selected while the voice was preparing wins over this earlier tap.
                val live = player.state.value
                if (generation == requestGeneration && live.current == before.current) {
                    if (paragraph != null && active != null && active.index == index && active.language == target && active.voice == selectedVoice) {
                        player.seekTo(resume)
                    } else {
                        player.playAudiobookQueue(
                            book.queue(target, selectedVoice), index, resume,
                            if (active != null) live.speed else saved?.speed ?: preferences.speed,
                            playWhenReady = !preservePlayIntent || active == null || live.isPlaying,
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: BookException) {
                _error.value = error.message
            } catch (_: Exception) {
                _error.value = "This section couldn’t be prepared. Try another section or retry."
            } finally {
                if (generation == requestGeneration) _preparing.value = false
            }
        }
    }

    fun cancelPreparation() {
        requestGeneration++
        request?.cancel()
        _preparing.value = false
    }

    fun clearError() { _error.value = null }

    fun bookmark() = scope.launch {
        val now = player.state.value
        val cursor = now.current?.cursor() ?: return@launch
        val book = library.book(cursor.id) ?: return@launch
        val paragraph = library.preparedPage(book, cursor.index, cursor.language, cursor.voice)?.paragraphAt(now.positionMs) ?: 0
        library.addBookmark(BookBookmark(
            UUID.randomUUID().toString(), cursor.id, cursor.index, paragraph, now.positionMs,
            library.variant(cursor.language, cursor.voice),
        ))
    }

    private suspend fun checkpoint(cursor: BookCursor, state: MusicPlayerState) = withContext(Dispatchers.IO) {
        val book = library.book(cursor.id) ?: return@withContext
        val paragraph = library.preparedPage(book, cursor.index, cursor.language, cursor.voice)?.paragraphAt(state.positionMs) ?: 0
        library.saveProgress(BookProgress(
            bookId = cursor.id,
            section = cursor.index,
            positionMs = state.positionMs,
            durationMs = state.durationMs,
            speed = state.speed,
            updatedAt = System.currentTimeMillis(),
            paragraph = paragraph,
            variant = library.variant(cursor.language, cursor.voice),
        ))
    }
}
