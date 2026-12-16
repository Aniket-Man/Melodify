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

internal data class BookCursor(
    val id: String,
    val index: Int,
    val language: String,
    val voice: String?,
    val passage: Int? = null,
    val piece: Int = 0,
)

private const val PASSAGE_OFFSET = "|passage="
internal fun savedBookVariant(value: String): String = value.substringBefore(PASSAGE_OFFSET)
internal fun savedPassagePiece(value: String): Int? =
    value.substringAfter(PASSAGE_OFFSET, "").toIntOrNull()?.takeIf { it >= 0 }
internal fun isPassageOffset(value: String): Boolean = savedPassagePiece(value) != null
internal fun BookCursor.progressVariant(): String =
    "$language/${voice.orEmpty()}" + if (passage == null) "" else "$PASSAGE_OFFSET$piece"

internal fun bookSectionQueueIndex(queue: List<PlayableTrack>, id: String, section: Int): Int =
    queue.indexOfFirst { it.cursor()?.let { cursor -> cursor.id == id && cursor.index == section } == true }

internal fun PlayableTrack.cursor(): BookCursor? {
    if (mediaType != MediaType.AUDIOBOOK_SECTION) return null
    val uri = Uri.parse(playbackUrl ?: return null)
    return BookCursor(
        id = uri.authority ?: return null,
        index = uri.pathSegments.firstOrNull()?.toIntOrNull() ?: return null,
        language = uri.getQueryParameter("lang").orEmpty(),
        voice = uri.getQueryParameter("voice"),
        passage = uri.getQueryParameter("passage")?.toIntOrNull(),
        piece = uri.getQueryParameter("piece")?.toIntOrNull() ?: 0,
    )
}

internal fun Audiobook.queue(
    language: String, voice: String?, splitPage: Int? = null, passages: List<PassageAddress> = emptyList(),
): List<PlayableTrack> = buildList {
    for (index in 0 until sectionCount) {
        if (index == splitPage && passages.isNotEmpty()) {
            passages.forEach { add(queueTrack(index, language, voice, it)) }
        } else add(queueTrack(index, language, voice, null))
    }
}

private fun Audiobook.queueTrack(index: Int, language: String, voice: String?, passage: PassageAddress?): PlayableTrack {
    val section = sections.getOrNull(index)
    val uri = Uri.Builder().scheme(AUDIOBOOK_SCHEME).authority(id).appendPath(index.toString())
        .appendQueryParameter("lang", language)
        .apply {
            voice?.let { appendQueryParameter("voice", it) }
            passage?.let {
                appendQueryParameter("passage", it.paragraph.toString())
                appendQueryParameter("piece", it.piece.toString())
            }
        }
        .build()
    return PlayableTrack(
        title = if (isPdf) "Page ${index + 1}" else sectionTitle(index),
        artist = author.ifBlank { "Unknown author" },
        album = title,
        artworkUrl = cover ?: LibriVox.coverUrl(id),
        internalTrackId = "book:$id:$index" + passage?.let { ":${it.paragraph}:${it.piece}" }.orEmpty(),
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
    private val network: com.aniket.melodify.app.data.network.NetworkMonitor,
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
            val playingBook = player.state.map { state ->
                state.current?.cursor()?.id?.takeIf { state.isPlaying && !state.isBuffering }
            }.distinctUntilChanged()
            kotlinx.coroutines.flow.combine(playingBook, network.isOnline) { id, online -> id.takeIf { online } }
                .distinctUntilChanged().collectLatest { id ->
                    if (id == null) return@collectLatest
                    // Let audio start first; a track switch cancels speculative author work.
                    delay(1_000)
                    try {
                        library.book(id)?.let { library.preloadAuthor(it) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Metadata should never interrupt a reading.
                    }
                }
        }
        scope.launch {
            kotlinx.coroutines.flow.combine(player.state, network.activeRoute) { state, route ->
                val track = state.current
                if (track?.cursor() != null && track.playbackMimeType == "audio/mpeg" &&
                    route.isUnmetered && state.isPlaying && !state.isBuffering &&
                    hasBookPreloadBuffer(state.positionMs, state.bufferedPositionMs, state.durationMs, state.speed)
                ) state.queue.getOrNull(state.currentIndex + 1) else null
            }.distinctUntilChanged().collectLatest { next ->
                if (next == null) return@collectLatest
                try {
                    player.prefetchBookChapter(next)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // A speculative request cannot alter the playing chapter.
                }
            }
        }
        scope.launch {
            kotlinx.coroutines.flow.combine(
                player.state.map { state ->
                    // Buffering means playback still needs the next page. Don't cancel that work.
                    state.current?.takeIf {
                        (state.isPlaying || state.isBuffering) && it.playbackMimeType == "audio/wav"
                    }?.cursor()
                        ?.let { it to state.speed }
                },
                preparing,
            ) { current, preparing -> current.takeUnless { preparing } }
                .distinctUntilChanged().collectLatest { current ->
                    val (cursor, speed) = current ?: return@collectLatest
                    val book = library.book(cursor.id)?.takeIf(Audiobook::isPdf) ?: return@collectLatest
                    try {
                        val state = player.state.value
                        val mithi = PdfRendition.parse(cursor.voice).mithi
                        val nearby = state.queue.subList(
                            (state.currentIndex + 1).coerceIn(0, state.queue.size), state.queue.size,
                        ).asSequence().mapNotNull(PlayableTrack::cursor).takeWhile { it.index == cursor.index }
                        var readyMs = (state.durationMs - state.positionMs).coerceAtLeast(0L)
                        for (next in nearby) {
                            val part = next.passage ?: break
                            val file = library.preparePassage(book, next.index, part, next.language, next.voice, next.piece)
                            readyMs += withContext(Dispatchers.IO) { library.audioDuration(file) }
                            if (!mithi && readyMs >= narrationBufferTarget(speed)) return@collectLatest
                        }
                        val nextPages = if (mithi) narrationLookAhead(cursor.index, book.pages, MITHI_READY_PAGES)
                            else narrationLookAhead(cursor.index, book.pages)
                        for (page in nextPages) {
                            val file = library.preparePage(book, page, cursor.language, cursor.voice)
                            readyMs += withContext(Dispatchers.IO) { library.audioDuration(file) }
                            if (!mithi && readyMs >= narrationBufferTarget(speed)) break
                            delay(125)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // The resolver or next explicit action reports the reason when this page is needed.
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
        restorePiece: Int? = null,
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
            val savedVariant = savedBookVariant(saved?.variant.orEmpty())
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
            val mithi = book.isPdf && PdfRendition.parse(selectedVoice).mithi
            val fresh = book.isPdf && chapter == null && active == null && saved == null
            val index = chapter ?: active?.index ?: saved?.section
                ?: if (mithi && fresh) pdfNarrationStart(book) else book.firstReadablePage
            if (index !in 0 until book.sectionCount) {
                _preparing.value = false
                return@launch
            }
            _preparing.value = true
            try {
                val switching = book.isPdf && active != null && (active.language != target || active.voice != selectedVoice)
                val oldPosition = before.positionMs
                val oldStart = if (switching && active != null && active.index == index) {
                    active.passage ?: library.passageMetadata(book, active)?.takeIf(PreparedPage::timingsValid)
                        ?.paragraphAt(oldPosition)
                        ?: throw BookException("The current paragraph could not be matched. Your place was kept.")
                } else null
                var voiceForQueue = selectedVoice
                var queueStart = index
                var passages = emptyList<PassageAddress>()
                var resume = position ?: if (chapter != null) 0L else if (active != null) oldPosition else saved?.positionMs ?: 0L
                val requestedAnchor = paragraph ?: oldStart
                    ?: active?.passage?.takeIf { chapter == null }
                    ?: saved?.paragraph?.takeIf { active == null && chapter == null && saved.section == index }
                if (book.isPdf) {
                    val existing = withContext(Dispatchers.IO) {
                        library.preparedPage(book, index, target, selectedVoice)
                    }
                    val variant = library.variant(target, selectedVoice)
                    val storedPiece = restorePiece ?: if (chapter == null && !switching) {
                        if (active != null) active.piece.takeIf { active.passage != null }
                        else savedPassagePiece(saved?.variant.orEmpty())?.takeIf { savedVariant == variant }
                    } else null
                    val clipOffset = storedPiece != null
                    if (mithi && !clipOffset) {
                        val startup = mithiStartupPages(index, book.pages, fresh)
                        for (page in startup) {
                            try {
                                library.preparePage(book, page, target, selectedVoice)
                            } catch (failure: BookException) {
                                if (page == index) throw failure
                                // A blank or unavailable second page must not block a playable first page.
                                break
                            }
                        }
                        val prepared = library.preparedPage(book, index, target, selectedVoice)
                            ?: throw BookException("The prepared page couldn’t be read.")
                        val needsAnchor = paragraph != null || switching ||
                            (chapter == null && active == null && savedVariant != variant)
                        if (needsAnchor && requestedAnchor != null) resume = prepared.seekStart(requestedAnchor)
                            ?: throw BookException("This paragraph couldn’t be located in the new audio. Your place was kept.")
                    } else if (existing != null && !clipOffset) {
                        val needsAnchor = paragraph != null || switching || (chapter == null && active == null && savedVariant != variant)
                        if (needsAnchor && requestedAnchor != null) resume = existing.seekStart(requestedAnchor)
                            ?: throw BookException("This paragraph couldn’t be located in the new audio. Your place was kept.")
                    } else {
                        val source = library.sourcePage(book, index)
                        val part = requestedAnchor ?: 0
                        if (part !in source.indices) throw BookException("This paragraph couldn’t be located in the PDF. Choose a page.")
                        if (voiceForQueue == null) {
                            voiceForQueue = library.voices(target).firstOrNull()?.name
                                ?: throw BookException("No matching offline voice is installed. Install a voice in Android settings or choose another voice.")
                        }
                        passages = narrationPassages(source, book.language)
                        val savedAddress = PassageAddress(part, storedPiece ?: 0)
                        val located = passages.indexOf(savedAddress).takeIf { it >= 0 }
                        val item = located ?: passages.indexOf(PassageAddress(part))
                        if (item < 0) throw BookException("This paragraph couldn’t be located in the PDF. Choose a page.")
                        val file = library.preparePassage(book, index, part, target, voiceForQueue, passages[item].piece)
                        val duration = withContext(Dispatchers.IO) { library.audioDuration(file) }
                        resume = if (clipOffset && located != null) {
                            resume.coerceIn(0, (duration - 1).coerceAtLeast(0))
                        } else 0L
                        queueStart = index + item
                    }
                }
                val live = player.state.value
                val liveCursor = live.current?.cursor()
                val stillSameContext = live.current == before.current ||
                    (active != null && liveCursor?.id == active.id && liveCursor.language == active.language &&
                        liveCursor.voice == active.voice && liveCursor.index == active.index)
                if (generation == requestGeneration && stillSameContext) {
                    player.playAudiobookQueue(
                        book.queue(target, voiceForQueue, index.takeIf { passages.isNotEmpty() }, passages),
                        queueStart, resume,
                        if (active != null) live.speed else saved?.speed ?: preferences.speed,
                        playWhenReady = !preservePlayIntent || active == null || player.bookPlayIntent(),
                    )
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
        val paragraph = cursor.passage ?: library.passageMetadata(book, cursor)?.paragraphAt(now.positionMs) ?: 0
        library.addBookmark(BookBookmark(
            UUID.randomUUID().toString(), cursor.id, cursor.index, paragraph, now.positionMs,
            cursor.progressVariant(),
        ))
    }

    private suspend fun checkpoint(cursor: BookCursor, state: MusicPlayerState) = withContext(Dispatchers.IO) {
        val book = library.book(cursor.id) ?: return@withContext
        val paragraph = cursor.passage ?: library.passageMetadata(book, cursor)?.paragraphAt(state.positionMs) ?: 0
        library.saveProgress(BookProgress(
            bookId = cursor.id,
            section = cursor.index,
            positionMs = state.positionMs,
            durationMs = state.durationMs,
            speed = state.speed,
            updatedAt = System.currentTimeMillis(),
            paragraph = paragraph,
            variant = cursor.progressVariant(),
        ))
    }
}
