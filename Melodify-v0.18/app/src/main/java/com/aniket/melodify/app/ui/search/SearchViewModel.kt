package com.aniket.melodify.app.ui.search

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aniket.melodify.app.data.audiobook.Audiobook
import com.aniket.melodify.app.data.audiobook.AudiobookLibrary
import com.aniket.melodify.app.data.audiobook.CatalogEdition
import com.aniket.melodify.app.data.audiobook.CatalogField
import com.aniket.melodify.app.ui.audiobook.CatalogPager
import com.aniket.melodify.app.data.generate.LocalAudioFormats
import com.aniket.melodify.app.data.generate.isLocalAudioPath
import com.aniket.melodify.app.data.music.InnerTubeMusicApi
import com.aniket.melodify.app.data.search.SearchHistoryRepository
import com.aniket.melodify.app.data.search.SearchRepository
import com.aniket.melodify.app.data.search.SearchResultItem
import com.aniket.melodify.app.data.search.SearchTab
import com.aniket.melodify.app.playback.MediaType
import com.aniket.melodify.app.playback.MusicPlayer
import com.aniket.melodify.app.playback.PlayableTrack
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class SharedSearchScope { ALL, AUDIOBOOKS, MY_PDFS }

internal data class SharedResults(
    val music: List<SearchResultItem> = emptyList(),
    val podcasts: List<SearchResultItem> = emptyList(),
    val pdfs: List<Audiobook> = emptyList(),
    val localOnly: Boolean = false,
    val debouncing: Boolean = false,
    val busy: Set<SearchTab> = emptySet(),
    val failed: Set<SearchTab> = emptySet(),
)

enum class SearchStatus { IDLE, LOADING, EMPTY, RESULTS }

@Immutable
data class SearchUiState(
    val query: String = "",
    val tab: SearchTab = SearchTab.TRACKS,
    val scope: SharedSearchScope? = SharedSearchScope.ALL,
    val status: SearchStatus = SearchStatus.IDLE,
    val results: List<SearchResultItem> = emptyList(),
    val suggestions: List<String> = emptyList(),
    val songSuggestions: List<SearchResultItem> = emptyList(),
    val recentSearches: List<String> = emptyList(),
    val isShowingSuggestions: Boolean = false,
    val hasMoreSongs: Boolean = false,
    val isLoadingMoreSongs: Boolean = false,
    val loadMoreSongsFailed: Boolean = false,
)

/**
 * YouTube Music & Last.fm search with live auto-complete suggestions,
 * persistent search history, debounced search, and multi-tab results.
 */
@HiltViewModel
class SearchViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val repository: SearchRepository,
    private val historyRepository: SearchHistoryRepository,
    private val musicPlayer: MusicPlayer,
    private val library: AudiobookLibrary,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SearchUiState())
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    private val _shared = MutableStateFlow(SharedResults())
    internal val shared = _shared.asStateFlow()
    internal val catalog = CatalogPager(viewModelScope, library::catalogPage)
    private val _editionError = MutableStateFlow<CatalogEdition?>(null)
    internal val editionError = _editionError.asStateFlow()
    private var editionJob: Job? = null

    private var debounceJob: Job? = null
    private var suggestionsJob: Job? = null
    private var searchJob: Job? = null
    private var searchQueueJob: Job? = null
    private var nextSongPage: InnerTubeMusicApi.SongSearchCursor? = null
    private val loadedSongPages = mutableSetOf<InnerTubeMusicApi.SongSearchCursor>()
    private var songPageJob: Job? = null
    private var lastIssuedQuery: String = ""

    init {
        if (savedStateHandle.get<String>("scope") == "pdfs") setScope(SharedSearchScope.MY_PDFS)
        // Opened with a ready-made query (e.g. from music recognition).
        savedStateHandle.get<String>("q")?.takeIf { it.isNotBlank() }?.let {
            _uiState.update { state -> state.copy(scope = null) }
            executeSearch(it)
        }
        viewModelScope.launch {
            historyRepository.history.collect { history ->
                _uiState.update { it.copy(recentSearches = history) }
            }
        }
    }

    fun setQuery(query: String) {
        val scope = _uiState.value.scope
        if (scope != null) {
            _uiState.update { it.copy(query = query, isShowingSuggestions = false) }
            searchShared(query, scope, debounce = true)
            return
        }
        searchJob?.cancel()
        clearSongPagination()
        _uiState.update {
            it.copy(query = query, songSuggestions = emptyList(), isShowingSuggestions = query.isNotBlank())
        }
        debounceJob?.cancel()
        suggestionsJob?.cancel()

        if (query.isBlank()) {
            musicPlayer.cancelSearchResultWarm()
            searchJob?.cancel()
            _uiState.update {
                it.copy(
                    status = SearchStatus.IDLE,
                    results = emptyList(),
                    suggestions = emptyList(),
                    isShowingSuggestions = false,
                )
            }
            return
        }

        // Fast suggestions debounce (120ms)
        suggestionsJob = viewModelScope.launch {
            delay(120)
            if (_uiState.value.tab == SearchTab.LOCAL || library.privateSearch(query).isNotEmpty()) return@launch
            val suggestions = repository.getSuggestions(query)
            if (_uiState.value.query == query) {
                _uiState.update { it.copy(suggestions = suggestions) }
            }
        }

        // Full search results debounce (350ms)
        debounceJob = viewModelScope.launch {
            delay(350)
            triggerSearch(query, saveToHistory = false)
        }
    }

    fun setTab(tab: SearchTab) {
        val old = _uiState.value
        if (old.tab == tab && old.scope == null) return
        clearSongPagination()
        debounceJob?.cancel()
        suggestionsJob?.cancel()
        searchJob?.cancel()
        catalog.reset("", emptyList())
        _uiState.update {
            it.copy(
                tab = tab, scope = null,
                query = if (old.scope == SharedSearchScope.MY_PDFS || _shared.value.localOnly) "" else it.query,
                songSuggestions = emptyList(),
                isShowingSuggestions = false,
                results = emptyList(),
                status = if (it.query.isBlank() || old.scope == SharedSearchScope.MY_PDFS || _shared.value.localOnly)
                    SearchStatus.IDLE else SearchStatus.LOADING,
            )
        }
        val q = _uiState.value.query
        if (q.isNotBlank()) {
            debounceJob?.cancel()
            suggestionsJob?.cancel()
            triggerSearch(q, saveToHistory = false)
        }
    }

    fun setScope(scope: SharedSearchScope) {
        val old = _uiState.value
        if (old.scope == scope) return
        clearSongPagination()
        val query = if (old.scope == SharedSearchScope.MY_PDFS) "" else old.query
        _uiState.update { it.copy(scope = scope, query = query, isShowingSuggestions = false) }
        searchShared(query, scope, debounce = false)
    }

    private fun searchShared(query: String, scope: SharedSearchScope, debounce: Boolean) {
        debounceJob?.cancel()
        searchJob?.cancel()
        suggestionsJob?.cancel()
        catalog.reset("", emptyList())
        val term = query.trim().take(160)
        _shared.value = SharedResults(debouncing = term.isNotBlank())
        searchJob = viewModelScope.launch {
            val privateMatches = if (term.isBlank()) emptyList() else library.privateSearch(term)
            val privateOnly = scope == SharedSearchScope.MY_PDFS || privateMatches.isNotEmpty()
            _shared.value = SharedResults(pdfs = privateMatches, localOnly = privateOnly, debouncing = !privateOnly && debounce)
            if (privateOnly || scope == SharedSearchScope.ALL && term.isBlank()) return@launch
            if (debounce) delay(350)
            _shared.update { it.copy(debouncing = false) }
            catalog.reset(term, if (term.isBlank()) listOf(CatalogField.BROWSE) else listOf(CatalogField.TITLE, CatalogField.AUTHOR))
            if (scope == SharedSearchScope.ALL) {
                val providers = setOf(SearchTab.TRACKS, SearchTab.PODCASTS)
                _shared.update { it.copy(busy = providers) }
                for (tab in providers) launch {
                    try {
                        val rows = repository.search(tab, term).take(8)
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        _shared.update { current ->
                            if (tab == SearchTab.TRACKS) current.copy(music = rows)
                            else current.copy(podcasts = rows)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        _shared.update { it.copy(failed = it.failed + tab) }
                    } finally {
                        if (kotlinx.coroutines.currentCoroutineContext().isActive) _shared.update { it.copy(busy = it.busy - tab) }
                    }
                }
            }
        }
    }

    internal fun openEdition(edition: CatalogEdition, onBook: (String) -> Unit) {
        editionJob?.cancel()
        _editionError.value = null
        editionJob = viewModelScope.launch {
            try { onBook(library.openCatalogEdition(edition).id) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { _editionError.value = edition }
        }
    }

    internal fun dismissEditionError() { _editionError.value = null }

    fun searchNow() {
        val q = _uiState.value.query
        if (q.isBlank()) return
        executeSearch(q)
    }

    fun executeSearch(query: String) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return
        debounceJob?.cancel()
        suggestionsJob?.cancel()
        val scope = _uiState.value.scope
        if (scope != null) {
            _uiState.update { it.copy(query = trimmed, isShowingSuggestions = false) }
            searchShared(trimmed, scope, debounce = false)
            return
        }
        _uiState.update {
            it.copy(
                query = trimmed,
                isShowingSuggestions = false,
            )
        }
        triggerSearch(trimmed, saveToHistory = true)
    }

    private fun triggerSearch(query: String, saveToHistory: Boolean) {
        clearSongPagination()
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            runSearch(query, saveToHistory)
        }
    }

    fun removeRecentSearch(query: String) {
        historyRepository.remove(query)
    }

    fun clearRecentSearches() {
        historyRepository.clear()
    }

    fun dismissSuggestions() {
        _uiState.update { it.copy(isShowingSuggestions = false) }
    }

    fun playResult(item: SearchResultItem, fromTab: SearchTab? = null) {
        searchQueueJob?.cancel()
        val tab = fromTab ?: _uiState.value.tab
        when (tab) {
            SearchTab.TRACKS -> {
                val selected = item.toPlayableTrack()
                // Start immediately. Similar song radio queue loads and extends infinitely.
                musicPlayer.play(selected, sourceLabel = "Search", startRadio = true)
            }
            SearchTab.LOCAL -> {
                val id = item.entityId
                if (id != null && id.startsWith("offline_playlist:")) {
                    val plId = id.removePrefix("offline_playlist:")
                    viewModelScope.launch {
                        val tracks = repository.localTracksForOfflinePlaylist(plId)
                        if (tracks.isNotEmpty()) {
                            musicPlayer.playQueue(
                                tracks = tracks.map { t ->
                                    PlayableTrack(
                                        title = t.name,
                                        artist = t.artist,
                                        album = t.album,
                                        artworkUrl = t.artworkUrl,
                                        playbackUrl = t.url,
                                        playbackMimeType = LocalAudioFormats.mimeFor(t.url),
                                        durationMs = t.durationMs,
                                        trackNumber = t.trackNumber,
                                    )
                                },
                                startIndex = 0,
                                sourceLabel = item.name,
                                enableRadioContinuation = false,
                            )
                        }
                    }
                } else {
                    val localItems = _uiState.value.results.filter { isLocalAudioPath(it.url) }
                    val targetIdx = localItems.indexOfFirst { it.url == item.url }.coerceAtLeast(0)
                    val queue = if (localItems.isNotEmpty()) localItems else listOf(item)
                    musicPlayer.playQueue(
                        tracks = queue.map { it.toPlayableTrack() },
                        startIndex = targetIdx,
                        sourceLabel = "Local Search",
                        enableRadioContinuation = false,
                    )
                }
            }
            SearchTab.ARTISTS, SearchTab.ALBUMS -> viewModelScope.launch {
                val tracks = runCatching { repository.songsFor(item) }.getOrDefault(emptyList())
                if (tracks.isNotEmpty()) {
                    musicPlayer.playQueue(tracks.map { track ->
                        PlayableTrack(
                            title = track.title,
                            artist = track.artist.takeUnless { it == "Unknown artist" } ?: item.artist ?: item.name,
                            album = track.album ?: if (tab == SearchTab.ALBUMS) item.name else null,
                            artworkUrl = track.artworkUrl ?: item.artworkUrl,
                            videoId = track.videoId,
                            durationMs = track.durationSeconds?.takeIf { it > 0 }?.times(1_000L),
                        )
                    }, sourceLabel = "Search")
                }
            }
            SearchTab.PODCASTS -> {
                val selected = item.toPlayableTrack(podcast = true)
                musicPlayer.playPodcastQueue(listOf(selected), startIndex = 0, sourceLabel = "Search")
            }
            SearchTab.PLAYLISTS -> Unit
        }
    }

    private suspend fun runSearch(query: String, saveToHistory: Boolean) {
        val tab = _uiState.value.tab
        lastIssuedQuery = query
        _uiState.update { it.copy(status = SearchStatus.LOADING) }
        try {
            if (tab != SearchTab.LOCAL && library.privateSearch(query).isNotEmpty()) {
                if (_uiState.value.query.trim() == query.trim() && _uiState.value.tab == tab && _uiState.value.scope == null) {
                    _uiState.update { it.copy(status = SearchStatus.EMPTY, results = emptyList()) }
                }
                return
            }
            if (saveToHistory) historyRepository.add(query)
            val songPage = if (tab == SearchTab.TRACKS) repository.searchSongsPage(query) else null
            val results = songPage?.results ?: repository.search(tab, query)
            // Stale-response guard: discard if the user has typed something
            // new since this call was issued.
            if (lastIssuedQuery != query || _uiState.value.query.trim() != query.trim() || _uiState.value.tab != tab) return
            nextSongPage = songPage?.next
            _uiState.update {
                it.copy(
                    status = if (results.isEmpty()) SearchStatus.EMPTY else SearchStatus.RESULTS,
                    results = results,
                    hasMoreSongs = nextSongPage != null,
                    songSuggestions = if (tab == SearchTab.TRACKS) results.take(5) else emptyList(),
                )
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (lastIssuedQuery != query || _uiState.value.query.trim() != query.trim() || _uiState.value.tab != tab) return
            _uiState.update { it.copy(status = SearchStatus.EMPTY, results = emptyList()) }
        }
    }

    fun loadMoreSongs() {
        val cursor = nextSongPage ?: return
        val current = _uiState.value
        if (current.tab != SearchTab.TRACKS || current.status != SearchStatus.RESULTS ||
            current.isLoadingMoreSongs || current.query.trim() != lastIssuedQuery.trim()
        ) return

        _uiState.update { it.copy(isLoadingMoreSongs = true, loadMoreSongsFailed = false) }
        songPageJob = viewModelScope.launch {
            try {
                val page = repository.continueSongSearch(cursor)
                if (nextSongPage != cursor) return@launch
                loadedSongPages += cursor
                nextSongPage = page.next?.takeUnless { it in loadedSongPages }
                _uiState.update {
                    it.copy(
                        results = (it.results + page.results).distinctBy(SearchResultItem::videoId),
                        hasMoreSongs = nextSongPage != null,
                        isLoadingMoreSongs = false,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (nextSongPage == cursor) {
                    _uiState.update { it.copy(isLoadingMoreSongs = false, loadMoreSongsFailed = true) }
                }
            }
        }
    }

    private fun clearSongPagination() {
        songPageJob?.cancel()
        nextSongPage = null
        loadedSongPages.clear()
        _uiState.update { it.copy(hasMoreSongs = false, isLoadingMoreSongs = false, loadMoreSongsFailed = false) }
    }

    fun clearQuery() {
        _uiState.value.scope?.let { scope ->
            _uiState.update { it.copy(query = "", isShowingSuggestions = false) }
            searchShared("", scope, debounce = false)
            return
        }
        clearSongPagination()
        musicPlayer.cancelSearchResultWarm()
        debounceJob?.cancel()
        suggestionsJob?.cancel()
        searchJob?.cancel()
        _uiState.update {
            it.copy(
                query = "",
                status = SearchStatus.IDLE,
                results = emptyList(),
                suggestions = emptyList(),
                songSuggestions = emptyList(),
                isShowingSuggestions = false,
            )
        }
    }
}

/** Taps, menus and warm-ups keep the same recording rather than resolving its title again. */
internal fun SearchResultItem.toPlayableTrack(podcast: Boolean = false): PlayableTrack {
    val isLocal = isLocalAudioPath(url)
    return PlayableTrack(
        title = name,
        artist = artist.orEmpty().ifBlank { if (podcast) "Podcast" else "" },
        album = if (podcast) null else subtitle,
        artworkUrl = artworkUrl,
        videoId = videoId,
        playbackUrl = if (isLocal) url else null,
        playbackMimeType = if (isLocal) LocalAudioFormats.mimeFor(url) else null,
        durationMs = durationMs,
        trackNumber = trackNumber,
        mediaType = if (podcast) MediaType.PODCAST_EPISODE else MediaType.SONG,
        showId = if (podcast) showId else null,
    )
}
