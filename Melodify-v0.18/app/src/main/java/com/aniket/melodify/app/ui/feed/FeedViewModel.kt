package com.aniket.melodify.app.ui.feed

import android.os.SystemClock
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aniket.melodify.app.R
import com.aniket.melodify.app.data.canvas.LoopRecommendationHints
import com.aniket.melodify.app.data.feed.FeedMix
import com.aniket.melodify.app.data.feed.isHomeFeedFresh
import com.aniket.melodify.app.data.feed.homeFeedAccountKey
import com.aniket.melodify.app.data.feed.HOME_FEED_FRESH_MS
import com.aniket.melodify.app.data.feed.DeferredHomeShelf
import com.aniket.melodify.app.data.feed.FeedArtist
import com.aniket.melodify.app.data.feed.FeedData
import com.aniket.melodify.app.data.feed.FeedQuickTile
import com.aniket.melodify.app.data.feed.FeedRepository
import com.aniket.melodify.app.data.feed.homeRecommendationKey
import com.aniket.melodify.app.data.generate.GeneratedTrack
import com.aniket.melodify.app.data.generate.TasteProfileProvider
import com.aniket.melodify.app.data.generate.youtubeVideoIdOrNull
import com.aniket.melodify.app.util.normalizedDiscoveryKey
import com.aniket.melodify.app.data.local.RecommendationSource
import com.aniket.melodify.app.data.local.SessionPreferences
import com.aniket.melodify.app.data.local.SettingsPreferences
import com.aniket.melodify.app.data.local.db.SongPlayStatsDao
import com.aniket.melodify.app.data.model.RecentTrack
import com.aniket.melodify.app.data.music.HomeChip
import com.aniket.melodify.app.data.music.HomePage
import com.aniket.melodify.app.data.music.HomeShelf
import com.aniket.melodify.app.data.music.HomeShelfItem
import com.aniket.melodify.app.data.music.InnerTubeMusicApi
import com.aniket.melodify.app.data.music.YouTubeMusicTrack
import com.aniket.melodify.app.data.music.YouTubePlaylistSummary
import com.aniket.melodify.app.playback.MusicPlayer
import com.aniket.melodify.app.playback.PlayableTrack
import com.aniket.melodify.app.playback.toPlayableTrack
import com.aniket.melodify.app.data.music.toPlayableTrack
import com.aniket.melodify.app.data.recommend.RecommendationRepository
import com.aniket.melodify.app.data.ytmusic.YtMusicAuthManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@Immutable
data class HomeFeedRecommendation(val position: Int, val track: YouTubeMusicTrack)

@Immutable
data class FeedUiState(
    val isLoading: Boolean = true,
    val homeCacheRevision: Long = 0L,
    val deferredShelvesLoading: Set<String> = emptySet(),
    val deferredShelvesFailed: Set<String> = emptySet(),
    val isFeedUpdating: Boolean = false,
    val isRefreshing: Boolean = false,
    val isRefreshIndicatorVisible: Boolean = false,
    val launchingRadio: String? = null,
    val error: String? = null,
    val avatarUrl: String? = null,
    val feedData: FeedData = FeedData(),
    val lastCompletedFeed: FeedData? = null,
    val freshPagedShelfTitles: Set<String> = emptySet(),
    val selectedChip: HomeChip? = null,
    val isChipLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val pagedShelves: List<HomeShelf> = emptyList(),
    val homeRecommendations: List<HomeFeedRecommendation> = emptyList(),
    val homeRecommendationsUnavailable: Boolean = false,
    val homeContinuationExhausted: Boolean = false,
    val chipShelves: List<HomeShelf> = emptyList(),
    val chipContinuationToken: String? = null,
    val defaultContinuationToken: String? = null,
    val chipBackgroundUrl: String? = null,
    val musicRequestCount: Int = 0,
) {
    /** True when a mood/activity chip is active; synthetic sections are hidden in this mode. */
    val isChipActive: Boolean get() = selectedChip != null
    val isMusicChipActive: Boolean get() = selectedChip?.title.equals("Music", ignoreCase = true)
    val homeChips: List<HomeChip> get() = feedData.homeChips.withMusicRecommendationChip()
}

internal const val HOME_RECOMMENDATION_BATCH_SIZE = 8

private fun List<HomeChip>.withMusicRecommendationChip(): List<HomeChip> {
    if (any { it.title.equals("Music", ignoreCase = true) }) return this
    val music = HomeChip(title = "Music")
    val podcastsIndex = indexOfFirst { it.title.equals("Podcasts", ignoreCase = true) }
    return if (podcastsIndex < 0) this + music else toMutableList().apply { add(podcastsIndex + 1, music) }
}

// Paging starts with the first shelves, while the rest of the feed is still
// loading (waiting for all of it left the list ending for 10 s+). Once paging
// has moved past page 1, a later feed update must not rewind the token.
private fun FeedUiState.continuationAfterUpdate(fresh: String?): String? = when {
    homeContinuationExhausted -> null
    pagedShelves.isNotEmpty() && defaultContinuationToken != null -> defaultContinuationToken
    else -> fresh
}

@HiltViewModel
class FeedViewModel @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context,
    private val repository: FeedRepository,
    private val sessionPreferences: SessionPreferences,
    private val settingsPreferences: SettingsPreferences,
    private val musicPlayer: MusicPlayer,
    private val innerTube: InnerTubeMusicApi,
    private val recommendationRepository: RecommendationRepository,
    private val ytAuth: YtMusicAuthManager,
    private val discoverRepository: com.aniket.melodify.app.data.discover.DiscoverRepository,
    private val genresRepository: com.aniket.melodify.app.data.generate.GenresRepository,
    private val songPlayStatsDao: SongPlayStatsDao,
    private val tasteProfileProvider: TasteProfileProvider,
    private val previewQueueRepository: com.aniket.melodify.app.data.queue.PreviewQueueRepository? = null,
) : ViewModel() {

    val previewQueues: StateFlow<List<com.aniket.melodify.app.data.queue.PreviewQueue>> = combine(
        previewQueueRepository?.previewQueues ?: MutableStateFlow(emptyList()),
        musicPlayer.state.map { state ->
            state.queue.takeIf { it.isNotEmpty() }?.let { tracks ->
                com.aniket.melodify.app.data.queue.PreviewQueue(
                    id = com.aniket.melodify.app.data.queue.NOW_PLAYING_QUEUE_ID,
                    title = "Now Playing",
                    timestamp = 0L,
                    tracks = tracks,
                    artworkUrl = state.current?.artworkUrl,
                    currentIndex = state.currentIndex.coerceIn(tracks.indices),
                )
            }
        }.distinctUntilChanged(),
    ) { saved, active ->
        if (active == null) saved else listOf(active) + saved.filterNot {
            com.aniket.melodify.app.data.queue.samePreviewTracks(it.tracks, active.tracks)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun playPreviewQueue(queue: com.aniket.melodify.app.data.queue.PreviewQueue) {
        if (queue.id == com.aniket.melodify.app.data.queue.NOW_PLAYING_QUEUE_ID) {
            if (!musicPlayer.state.value.isPlaying) musicPlayer.togglePlayPause()
        } else if (queue.tracks.isNotEmpty()) {
            musicPlayer.resumeQueue(queue.tracks, queue.currentIndex.coerceIn(queue.tracks.indices), sourceLabel = queue.title)
        }
    }

    private val recommendationExclusionKeys = discoverRepository.observeRecommendationExclusions()
        .map { exclusions -> exclusions.mapTo(mutableSetOf()) { it.trackKey } }
        .distinctUntilChanged()
        .shareIn(viewModelScope, SharingStarted.Eagerly, replay = 1)
    private val _uiState = MutableStateFlow(FeedUiState())
    private val excludeRecommendations = recommendationExclusionFilter()
    val uiState: StateFlow<FeedUiState> = combine(_uiState, recommendationExclusionKeys) { state, keys ->
        excludeRecommendations(state, keys)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, FeedUiState())
    private val _discoveryTracks = MutableStateFlow<List<GeneratedTrack>>(emptyList())
    val discoveryTracks: StateFlow<List<GeneratedTrack>> = combine(_discoveryTracks, recommendationExclusionKeys) { tracks, keys ->
        tracks.filterNot { it.key in keys }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private val _isDiscoveryLoading = MutableStateFlow(false)
    val isDiscoveryLoading: StateFlow<Boolean> = _isDiscoveryLoading.asStateFlow()
    private var discoveryJob: Job? = null
    private var loadedDiscovery = false

    private val _topGenres = MutableStateFlow<List<String>>(emptyList())
    val topGenres: StateFlow<List<String>> = _topGenres.asStateFlow()
    private var topGenresJob: Job? = null

    /** Ids of Home sections the user hid in Settings → Home sections. */
    val hiddenHomeSections: StateFlow<Set<String>> = settingsPreferences.settings
        .map { it.hiddenHomeSections }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    val ytMusicHiddenSections: StateFlow<Set<String>> = settingsPreferences.settings
        .map { it.ytMusicHiddenSections }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    val ytMusicSectionsOrder: StateFlow<List<String>> = settingsPreferences.settings
        .map { it.ytMusicSectionsOrder }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val homeSectionsOrder: StateFlow<List<String>> = settingsPreferences.settings
        .map { it.homeSectionsOrder }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val pinnedHomeSections: StateFlow<Set<String>> = settingsPreferences.settings
        .map { it.pinnedHomeSections }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    fun togglePinHomeSection(sectionKey: String) {
        viewModelScope.launch {
            settingsPreferences.togglePinHomeSection(sectionKey)
        }
    }

    fun hideHomeSection(sectionKey: String) {
        viewModelScope.launch {
            settingsPreferences.hideHomeSectionById(sectionKey)
        }
    }

    /** Podcast surfaces are hidden the moment the user turns them off. */
    val podcastsEnabled: StateFlow<Boolean> = settingsPreferences.settings
        .map { it.podcastsEnabled }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)
    private var feedJob: Job? = null
    private var chipJob: Job? = null
    private var loadMoreJob: Job? = null
    @Volatile
    private var musicSession: MusicRecommendationSession? = null
    private var requestGeneration: Long = 0L
    private var cacheRevision = 0L
    @Volatile
    private var homeIdentity: Pair<String, RecommendationSource>? = null
    private var lastAutoRefreshAttempt: Long? = null
    private var shelfLoadJob: Job? = null
    private var visibleDeferredShelves = emptySet<DeferredHomeShelf>()
    private val deferredShelfAttempts = mutableMapOf<DeferredHomeShelf, Long>()
    private var homeRecommendationLoadAt: Long? = null
    private var homeDiscoveryPool = emptyList<YouTubeMusicTrack>()
    private val homeImpressions = LinkedHashSet<String>()
    private val pendingHomeImpressions = LinkedHashSet<String>()
    private var impressionJob: Job? = null

    fun onHomeRecommendationVisible(track: YouTubeMusicTrack) {
        val key = track.homeRecommendationKey()
        if (!homeImpressions.add(key)) return
        if (homeImpressions.size > 600) homeImpressions.remove(homeImpressions.first())
        pendingHomeImpressions += key
        if (impressionJob?.isActive == true) return
        impressionJob = viewModelScope.launch {
            // Collect a screenful before touching preferences.
            delay(500)
            while (pendingHomeImpressions.isNotEmpty()) {
                val keys = pendingHomeImpressions.toList()
                pendingHomeImpressions.clear()
                repository.rememberHomeRecommendations(keys)
            }
        }
    }

    init {
        viewModelScope.launch {
            uiState.map { state ->
                val candidates = if (state.isChipActive) {
                    state.chipShelves.flatMap { shelf -> shelf.items.filterIsInstance<HomeShelfItem.Track>().map { it.track } }
                } else {
                    state.homeRecommendations.map { it.track } + state.feedData.quickPicks +
                        state.feedData.becauseYouListenTo?.items.orEmpty()
                }
                candidates.distinctBy { it.videoId }.take(12).map { it.toPlayableTrack() }
            }.distinctUntilChanged().collect { LoopRecommendationHints.publish(it) }
        }
        viewModelScope.launch {
            ytAuth.awaitLoadedConnection()
            combine(
                ytAuth.connection,
                sessionPreferences.session.filter { it.isLoaded },
                settingsPreferences.settings.map { it.recommendationSource }.distinctUntilChanged(),
            ) { connection, session, source ->
                Triple(connection, session.username, source)
            }.collectLatest { (connection, username, source) ->
                val identity = homeFeedAccountKey(username, connection) to source
                val avatar = connection.photoUrl?.takeIf { connection.isConnected && it.isNotBlank() }
                if (homeIdentity == identity && _uiState.value.homeCacheRevision != 0L) {
                    _uiState.update { it.copy(avatarUrl = avatar) }
                    return@collectLatest
                }
                feedJob?.cancel()
                chipJob?.cancel()
                loadMoreJob?.cancel()
                shelfLoadJob?.cancel()
                homeIdentity = null
                discoveryJob?.cancel()
                _discoveryTracks.value = emptyList()
                _isDiscoveryLoading.value = false
                loadedDiscovery = false
                requestGeneration++
                lastAutoRefreshAttempt = null
                deferredShelfAttempts.clear()
                visibleDeferredShelves = emptySet()
                homeRecommendationLoadAt = null
                homeDiscoveryPool = emptyList()
                homeImpressions.clear()
                pendingHomeImpressions.clear()
                musicSession = null
                cachedSessionHeardSignals = null
                _uiState.value = FeedUiState(avatarUrl = avatar)
                val cached = repository.getCachedFeed(username.takeIf(String::isNotBlank), connection)
                ensureActive()
                homeIdentity = identity
                val feed = cached ?: FeedData(
                    isYtConnected = connection.isConnected,
                    ytAccountName = connection.accountName.takeIf { connection.isConnected },
                    userName = username.takeIf(String::isNotBlank),
                )
                val revision = ++cacheRevision
                _uiState.update {
                    it.copy(
                        homeCacheRevision = revision,
                        isLoading = !feed.hasContent,
                        feedData = feed,
                        lastCompletedFeed = cached,
                        defaultContinuationToken = cached?.homeContinuationToken,
                    )
                }
            }
        }
    }

    fun loadDiscovery(forceRotate: Boolean = false) {
        if (discoveryJob?.isActive == true || (loadedDiscovery && !forceRotate)) return
        val identity = homeIdentity
        _isDiscoveryLoading.value = true
        discoveryJob = viewModelScope.launch {
            try {
                val tracks = withContext(Dispatchers.IO) {
                    val cached = if (forceRotate) emptyList() else discoverRepository.allowedCachedFeed()
                    cached.takeLast(8).ifEmpty { discoverRepository.nextBatch(8) }
                }
                _discoveryTracks.value = tracks
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                // Keep any tracks already visible if a refresh fails.
            } finally {
                if (homeIdentity == identity) {
                    loadedDiscovery = true
                    _isDiscoveryLoading.value = false
                }
            }
        }
    }

    fun loadFeed() = fetchFeed(refreshing = false)

    fun refresh() {
        _uiState.value.selectedChip?.let {
            loadChip(it, refreshing = true)
            return
        }
        if (loadedDiscovery) loadDiscovery(forceRotate = true)
        if (topGenres.value.isNotEmpty()) loadTopGenres(refreshing = true)
        fetchFeed(refreshing = true)
    }

    fun loadTopGenres(refreshing: Boolean = false) {
        if (topGenresJob?.isActive == true || (topGenres.value.isNotEmpty() && !refreshing)) return
        topGenresJob = viewModelScope.launch(Dispatchers.IO) {
            val stats = runCatching { genresRepository.fetchGenreStats("overall") }.getOrNull().orEmpty()
            ensureActive()
            val list = if (stats.isNotEmpty()) {
                stats.map { it.name.trim() }.filter { it.isNotBlank() }
            } else {
                listOf("Pop", "Rock", "Hip-Hop", "Indie", "Electronic", "R&B", "Metal", "Jazz", "Classical", "Lo-Fi", "Country", "Alternative")
            }
            _topGenres.value = list
        }
    }

    fun onVisible() {
        val state = _uiState.value
        if (state.homeCacheRevision == 0L || state.isChipActive || state.isLoadingMore || feedJob?.isActive == true) return
        val now = System.currentTimeMillis()
        if (state.feedData.isHomeFeedFresh(now) ||
            lastAutoRefreshAttempt?.let { now - it in 0L until AUTOMATIC_RETRY_MS } == true
        ) return
        lastAutoRefreshAttempt = now
        loadFeed()
    }

    internal fun showDeferredShelves(visible: Set<DeferredHomeShelf>) {
        visibleDeferredShelves = visible
        if (shelfLoadJob?.isActive == true || !canLoadDeferredShelves()) return
        if (nextDeferredShelf() == null) return
        val generation = requestGeneration
        shelfLoadJob = viewModelScope.launch {
            while (generation == requestGeneration && canLoadDeferredShelves()) {
                val shelf = nextDeferredShelf() ?: break
                deferredShelfAttempts[shelf] = System.currentTimeMillis()
                _uiState.update { it.copy(deferredShelvesLoading = setOf(shelf.key)) }
                val updated = try {
                    repository.loadDeferredShelf(
                        sessionPreferences.session.value.username.takeIf(String::isNotBlank),
                        ytAuth.connection.value,
                        shelf,
                        _uiState.value.feedData,
                    )
                } catch (_: Exception) {
                    ensureActive()
                    null
                }
                ensureActive()
                if (generation != requestGeneration) break
                _uiState.update { state ->
                    if (updated == null) {
                        state.copy(deferredShelvesLoading = emptySet(), deferredShelvesFailed = state.deferredShelvesFailed + shelf.key)
                    } else {
                        state.copy(
                            feedData = shelf.mergeInto(state.feedData, updated),
                            lastCompletedFeed = state.lastCompletedFeed?.let { shelf.mergeInto(it, updated) },
                            deferredShelvesLoading = emptySet(),
                            deferredShelvesFailed = state.deferredShelvesFailed - shelf.key,
                        )
                    }
                }
            }
        }
    }

    internal fun retryDeferredShelf(shelf: DeferredHomeShelf) {
        deferredShelfAttempts.remove(shelf)
        showDeferredShelves(visibleDeferredShelves + shelf)
    }

    private fun canLoadDeferredShelves(): Boolean {
        val state = _uiState.value
        return state.homeCacheRevision != 0L && !state.isChipActive && !state.isFeedUpdating &&
            !state.isLoading && state.feedData.hasContent
    }

    private fun nextDeferredShelf(): DeferredHomeShelf? {
        val now = System.currentTimeMillis()
        val shelfUpdates = _uiState.value.feedData.deferredShelfUpdates
        return visibleDeferredShelves.firstOrNull { shelf ->
            shelfUpdates[shelf.key]?.let { now - it in 0L until HOME_FEED_FRESH_MS } != true &&
                deferredShelfAttempts[shelf]?.let { now - it in 0L until AUTOMATIC_RETRY_MS } != true
        }
    }

    fun playInfiniteRadio() {
        val state = uiState.value
        val feed = if (state.isFeedUpdating) state.feedData else state.lastCompletedFeed ?: state.feedData
        val excluded = recommendationExclusionKeys.replayCache.lastOrNull().orEmpty()
        fun candidates(tracks: List<YouTubeMusicTrack>) = tracks
            .filter { it.videoId.isNotBlank() && GeneratedTrack(it.title, it.artist).key !in excluded }
            .distinctBy { it.videoId }
        // Existing related-song engine, seeded from explicit taste before generic discovery.
        val pool = candidates(feed.ytLikedSongs).ifEmpty { candidates(feedQuickPicks(feed)) }
            .ifEmpty { candidates(feed.freshFinds) }
        val playingId = musicPlayer.state.value.current?.videoId
        pool.filterNot { it.videoId == playingId }.ifEmpty { pool }
            .randomOrNull()?.let { playTrack(it, "Infinite Radio") }
    }

    fun playMix(mix: FeedMix) = playTrack(mix.seed, mix.title)

    private fun fetchFeed(refreshing: Boolean) {
        if (_uiState.value.homeCacheRevision == 0L) return
        feedJob?.cancel()
        shelfLoadJob?.cancel()
        if (refreshing || !_uiState.value.isChipActive) {
            chipJob?.cancel()
            loadMoreJob?.cancel()
            requestGeneration++
        }
        feedJob = viewModelScope.launch {
            val self = coroutineContext[Job]
            _uiState.update {
                it.copy(
                    isLoading = it.isLoading || (!refreshing && !it.feedData.hasContent),
                    isFeedUpdating = true,
                    deferredShelvesLoading = emptySet(),
                    isRefreshing = refreshing,
                    isRefreshIndicatorVisible = refreshing,
                    error = null,
                    selectedChip = if (refreshing) null else it.selectedChip,
                    isChipLoading = if (refreshing) false else it.isChipLoading,
                    isLoadingMore = if (refreshing || !it.isChipActive) false else it.isLoadingMore,
                    homeRecommendationsUnavailable = false,
                    homeContinuationExhausted = if (refreshing) false else it.homeContinuationExhausted,
                    chipShelves = if (refreshing) emptyList() else it.chipShelves,
                    chipContinuationToken = if (refreshing) null else it.chipContinuationToken,
                    defaultContinuationToken = if (refreshing) null else it.defaultContinuationToken,
                    chipBackgroundUrl = if (refreshing) null else it.chipBackgroundUrl,
                )
            }
            try {
                val connection = ytAuth.awaitLoadedConnection()
                val username = sessionPreferences.session.value.username.takeIf(String::isNotBlank)
                val account = homeFeedAccountKey(username, connection)
                val identity = homeIdentity
                fun isCurrentAccount() = homeIdentity == identity &&
                    homeFeedAccountKey(sessionPreferences.session.value.username, ytAuth.connection.value) == account
                val data = repository.loadFeed(username) { update ->
                    ensureActive()
                    if (isCurrentAccount()) {
                        _uiState.update {
                            val (visible, pages) = retainFeedSections(it.feedData, it.pagedShelves, update)
                            it.copy(
                                feedData = visible,
                                pagedShelves = pages,
                                defaultContinuationToken = it.continuationAfterUpdate(visible.homeContinuationToken ?: it.defaultContinuationToken),
                                isLoading = false,
                                isRefreshIndicatorVisible = false,
                            )
                        }
                    }
                }
                ensureActive()
                if (!isCurrentAccount()) return@launch
                _uiState.update {
                    val (visible, pages) = retainFeedSections(it.feedData, it.pagedShelves, data)
                    it.copy(
                        isLoading = false,
                        isFeedUpdating = false,
                        isRefreshing = false,
                        isRefreshIndicatorVisible = false,
                        feedData = visible,
                        pagedShelves = pages,
                        lastCompletedFeed = data,
                        freshPagedShelfTitles = emptySet(),
                        defaultContinuationToken = it.continuationAfterUpdate(data.homeContinuationToken),
                        error = null,
                    )
                }
            } catch (_: Exception) {
                ensureActive()
                _uiState.update { state ->
                    state.copy(
                        isLoading = false,
                        isFeedUpdating = false,
                        isRefreshing = false,
                        isRefreshIndicatorVisible = false,
                        error = if (refreshing || !state.feedData.hasContent) appContext.getString(R.string.feed_update_error) else null,
                    )
                }
            } finally {
                // Every exit above the success path — cancellation mid-load
                // and the changed-identity guard — used to leave isRefreshing
                // true, and with it a pull-to-refresh spinner that spins over
                // fully-loaded content. Only the job that still owns the state
                // may clear it, so a newer feed job's flags are never reset.
                if (feedJob === self) {
                    _uiState.update { it.copy(isFeedUpdating = false, isRefreshing = false, isRefreshIndicatorVisible = false) }
                }
            }
        }
    }

    fun dismissError() = _uiState.update { it.copy(error = null) }

    /**
     * Toggles the selected mood/activity [chip].
     * Tapping the already selected chip returns to the default view.
     * Selecting a new chip cancels any in-flight requests, hides synthetic sections,
     * and displays only the chip's YTM carousel shelves.
     */
    fun onHomeChipSelected(chip: HomeChip?) = selectChip(chip)

    fun selectChip(chip: HomeChip?) = loadChip(chip, refreshing = false)

    private fun loadChip(chip: HomeChip?, refreshing: Boolean) {
        val currentSelected = _uiState.value.selectedChip
        chipJob?.cancel()
        loadMoreJob?.cancel()
        shelfLoadJob?.cancel()
        val currentGen = ++requestGeneration
        if (chip == null || (!refreshing && chip == currentSelected)) {
            musicSession = null
            _uiState.update {
                it.copy(
                    selectedChip = null,
                    isRefreshing = false,
                    isRefreshIndicatorVisible = false,
                    isChipLoading = false,
                    isLoadingMore = false,
                    deferredShelvesLoading = emptySet(),
                    chipShelves = emptyList(),
                    chipContinuationToken = null,
                    chipBackgroundUrl = null,
                    musicRequestCount = 0,
                )
            }
            return
        }

        val isMusicChip = chip.title.equals("Music", ignoreCase = true)
        musicSession = null
        cachedSessionHeardSignals = null
        _uiState.update {
            it.copy(
                selectedChip = chip,
                isRefreshing = refreshing,
                isRefreshIndicatorVisible = refreshing,
                isChipLoading = true,
                isLoadingMore = false,
                deferredShelvesLoading = emptySet(),
                chipShelves = emptyList(),
                chipContinuationToken = null,
                chipBackgroundUrl = null,
                musicRequestCount = 0,
                error = null,
            )
        }

        chipJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                    val session = if (isMusicChip) {
                        val created = MusicRecommendationSession(
                            api = innerTube,
                            chip = chip,
                            previouslyShown = discoverRepository.shownRecommendationKeys(),
                            batchSize = 12,
                        )
                        val assigned = withContext(Dispatchers.Main.immediate) {
                            ensureActive()
                            if (requestGeneration != currentGen || _uiState.value.selectedChip != chip) {
                                false
                            } else {
                                musicSession = created
                                true
                            }
                        }
                        if (!assigned) return@launch
                        created
                    } else null
                if (session != null) {
                    val cachedHome = _uiState.value.feedData.takeIf {
                        !refreshing && chip.params.isNullOrBlank() && chip.browseId.isNullOrBlank() && it.nativeShelves.isNotEmpty()
                    }
                    val preloadedPage = async(Dispatchers.IO) {
                        cachedHome?.let { HomePage(shelves = it.nativeShelves, continuationToken = it.homeContinuationToken) }
                            ?: if (!chip.params.isNullOrBlank() || !chip.browseId.isNullOrBlank()) innerTube.fetchHomeChip(chip)
                            else innerTube.fetchHomePage()
                    }
                    session.setInitialHomePage { preloadedPage.await() }
                }
                val page = if (session != null) {
                    nextMusicRecommendations(session)
                } else {
                    innerTube.fetchHomeChip(chip)
                }
                ensureActive()
                if (requestGeneration != currentGen || _uiState.value.selectedChip != chip) return@launch
                if (session != null) rememberMusicRecommendations(page.shelves)
                _uiState.update {
                    it.copy(
                        isChipLoading = false,
                        isRefreshing = false,
                        isRefreshIndicatorVisible = false,
                        chipShelves = page.shelves,
                        chipContinuationToken = page.continuationToken,
                        chipBackgroundUrl = page.backgroundUrl,
                        musicRequestCount = session?.requestCount ?: 0,
                    )
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                ensureActive()
                if (requestGeneration == currentGen) {
                    _uiState.update {
                        it.copy(
                            selectedChip = if (refreshing || isMusicChip) it.selectedChip else null,
                            isChipLoading = false,
                            isRefreshing = false,
                            isRefreshIndicatorVisible = false,
                            chipBackgroundUrl = null,
                            error = appContext.getString(com.aniket.melodify.app.R.string.feed_update_error),
                        )
                    }
                }
            }
        }
    }

    /**
     * Loads the next page of shelves when scrolling near the end of Home.
     * Enforces in-flight guard (one request at a time), stale response guard
     * (ignores completed loads if chip or feed changed), and dedupe guard
     * (never appends a shelf with matching title + first item id).
     */
    fun loadMoreHomeShelves(): Boolean {
        val state = _uiState.value
        if (state.homeCacheRevision == 0L || state.isLoadingMore || state.isChipLoading ||
            (state.isLoading && !state.isChipActive) || state.isRefreshing
        ) return false

        val isChipActive = state.selectedChip != null
        val token = if (isChipActive) {
            state.chipContinuationToken
        } else {
            state.defaultContinuationToken
        }
        if (token.isNullOrBlank()) {
            if (!isChipActive && !state.isFeedUpdating && state.feedData.hasContent) {
                loadHomeRecommendations(state)
                return true
            }
            return false
        }

        val currentGen = requestGeneration
        val activeChip = state.selectedChip
        val session = musicSession.takeIf { state.isMusicChipActive }
        _uiState.update { it.copy(isLoadingMore = true) }

        loadMoreJob?.cancel()
        loadMoreJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val nextPage = if (session != null) nextMusicRecommendations(session)
                    else innerTube.fetchHomeContinuation(token)
                ensureActive()
                if (requestGeneration != currentGen || _uiState.value.selectedChip != activeChip) return@launch

                if (session != null) rememberMusicRecommendations(nextPage.shelves)
                _uiState.update { current ->
                    if (isChipActive) {
                        if (session != null) {
                            val freshShelves = nextPage.shelves
                            return@update current.copy(
                                isLoadingMore = false,
                                chipShelves = current.chipShelves + freshShelves,
                                chipContinuationToken = nextPage.continuationToken,
                                musicRequestCount = session.requestCount,
                            )
                        }
                        val existingKeys = current.chipShelves.map(::shelfFingerprint).toSet()
                        val newShelves = nextPage.shelves.filter { it.items.isNotEmpty() && shelfFingerprint(it) !in existingKeys }
                        current.copy(
                            isLoadingMore = false,
                            chipShelves = current.chipShelves + newShelves,
                            chipContinuationToken = nextPage.continuationToken?.takeUnless { it == token },
                        )
                    } else {
                        val returned = nextPage.shelves.filter { it.items.isNotEmpty() }
                        val byTitle = returned.associateBy { it.title.trim().lowercase() }
                        val freshTitles = current.lastCompletedFeed?.nativeShelves.orEmpty()
                            .filter { it.items.isNotEmpty() }.map { it.title.trim().lowercase() }.toSet() + current.freshPagedShelfTitles
                        fun updateStale(shelves: List<HomeShelf>) = shelves.map { old ->
                            val key = old.title.trim().lowercase()
                            if (current.lastCompletedFeed != null && key !in freshTitles) {
                                byTitle[key]?.copy(title = old.title) ?: old
                            } else old
                        }
                        val native = updateStale(current.feedData.nativeShelves)
                        val pages = updateStale(current.pagedShelves)
                        val existingKeys = (native + pages).map(::shelfFingerprint).toSet()
                        val newShelves = returned.filter { shelfFingerprint(it) !in existingKeys }
                        current.copy(
                            isLoadingMore = false,
                            feedData = current.feedData.copy(nativeShelves = native),
                            pagedShelves = pages + newShelves,
                            lastCompletedFeed = current.lastCompletedFeed?.let {
                                it.copy(nativeShelves = mergeFeedShelves(it.nativeShelves, returned))
                            },
                            freshPagedShelfTitles = current.freshPagedShelfTitles + byTitle.keys,
                            defaultContinuationToken = nextPage.continuationToken?.takeUnless { it == token },
                            homeContinuationExhausted = nextPage.continuationToken.isNullOrBlank() ||
                                nextPage.continuationToken == token,
                        )
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                ensureActive()
                if (requestGeneration == currentGen) {
                    _uiState.update {
                        if (!isChipActive && it.feedData.hasContent) {
                            it.copy(isLoadingMore = false, defaultContinuationToken = null, homeContinuationExhausted = true)
                        } else {
                            it.copy(isLoadingMore = false, error = appContext.getString(com.aniket.melodify.app.R.string.feed_update_error))
                        }
                    }
                }
            }
        }
        return true
    }

    private fun loadHomeRecommendations(state: FeedUiState) {
        val generation = requestGeneration
        _uiState.update { it.copy(isLoadingMore = true, homeRecommendationsUnavailable = false) }
        loadMoreJob = viewModelScope.launch {
            try {
                val tracks = nextHomeRecommendations(state)
                ensureActive()
                if (generation != requestGeneration || _uiState.value.isChipActive) return@launch
                _uiState.update { current ->
                    val offset = current.homeRecommendations.size
                    current.copy(
                        isLoadingMore = false,
                        homeRecommendationsUnavailable = tracks.isEmpty(),
                        homeRecommendations = current.homeRecommendations + tracks.mapIndexed { index, track ->
                            HomeFeedRecommendation(offset + index, track)
                        },
                    )
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                if (generation == requestGeneration) {
                    _uiState.update { it.copy(isLoadingMore = false, homeRecommendationsUnavailable = true) }
                }
            }
        }
    }

    private suspend fun nextHomeRecommendations(state: FeedUiState): List<YouTubeMusicTrack> {
        val batchSize = HOME_RECOMMENDATION_BATCH_SIZE
        val excluded = recommendationExclusionKeys.replayCache.lastOrNull().orEmpty()
        val seen = repository.seenHomeRecommendations() + homeImpressions
        val recentPositions = state.homeRecommendations.takeLast(160).associate {
            it.track.homeRecommendationKey() to it.position
        }
        val feed = state.feedData
        val cachedDiscovery = homeDiscoveryPool
        val cached = withContext(Dispatchers.Default) {
            buildList {
                addAll(cachedDiscovery)
                addAll(feed.freshFinds)
                addAll(feed.becauseYouListenTo?.items.orEmpty())
                addAll(feed.quickPicks)
                (feed.nativeShelves + state.pagedShelves).forEach { shelf ->
                    shelf.items.filterIsInstance<HomeShelfItem.Track>().forEach { add(it.track) }
                }
                addAll(feed.charts)
                addAll(feed.ytRecentSongs)
                addAll(feed.ytLikedSongs)
            }.filter { it.videoId.isNotBlank() && GeneratedTrack(it.title, it.artist).key !in excluded }
                .distinctBy(YouTubeMusicTrack::homeRecommendationKey)
        }
        val fresh = withContext(Dispatchers.Default) {
            cached.asSequence().filter {
                val key = it.homeRecommendationKey()
                key !in seen && key !in recentPositions
            }.take(batchSize).toList()
        }
        if (fresh.size == batchSize) return fresh

        // Try new discovery material periodically. A slow provider must not stall the tail.
        val now = SystemClock.elapsedRealtime()
        val discovered = if (homeRecommendationLoadAt?.let { now - it < 15_000L } != true) {
            homeRecommendationLoadAt = now
            withTimeoutOrNull(2_500L) {
                withContext(Dispatchers.IO) {
                    discoverRepository.nextBatch(batchSize * 2, markShown = false).mapNotNull { track ->
                        val id = track.youtubeVideoIdOrNull() ?: return@mapNotNull null
                        YouTubeMusicTrack(id, track.name, track.artist, track.album, track.artworkUrl,
                            durationSeconds = track.durationMs?.div(1000)?.toInt())
                    }
                }
            }.orEmpty()
        } else emptyList()
        if (discovered.isNotEmpty()) {
            homeDiscoveryPool = (discovered + cachedDiscovery)
                .distinctBy(YouTubeMusicTrack::homeRecommendationKey).take(64)
        }

        // When the catalog offers no new songs, cycle the least recently used
        // candidates. This lets a small cache keep the feed moving offline.
        return withContext(Dispatchers.Default) {
            val recentTracks = state.homeRecommendations.takeLast(48).map { it.track }
            val last = state.homeRecommendations.lastOrNull()?.track?.homeRecommendationKey()
            (discovered + cached + recentTracks)
                .filter { GeneratedTrack(it.title, it.artist).key !in excluded }
                .distinctBy(YouTubeMusicTrack::homeRecommendationKey)
                .map { it to it.homeRecommendationKey() }
                .sortedWith(compareBy<Pair<YouTubeMusicTrack, String>> { (_, key) -> key == last }
                    .thenBy { (_, key) -> key in recentPositions }
                    .thenBy { (_, key) -> key in seen }
                    .thenBy { (_, key) -> recentPositions[key] ?: -1 })
                .take(batchSize).map { it.first }
        }
    }

    private var cachedSessionHeardSignals: Pair<Set<String>, Set<String>>? = null

    private suspend fun nextMusicRecommendations(session: MusicRecommendationSession): HomePage {
        val (keys, ids) = cachedSessionHeardSignals ?: coroutineScope {
            val heardDef = async { runCatching { songPlayStatsDao.getAll() }.getOrDefault(emptyList()) }
            val profileDef = async { withTimeoutOrNull(650L) { runCatching { tasteProfileProvider.get() }.getOrNull() } }
            val extraDef = async {
                runCatching { discoverRepository.heardLocalDiscoverySignals() }
                    .getOrDefault(emptySet<String>() to emptySet())
            }
            val heard = heardDef.await()
            val profile = profileDef.await()
            val (extraKeys, extraVideoIds) = extraDef.await()
            val profileTracks = profile?.let {
                it.topTracksRaw + it.recentTracksRaw + it.ytMusicRecentRaw +
                    it.ytMusicLikedRaw
            }.orEmpty()
            if (session.requestCount == 0) {
                val localSeeds = heard.filter { it.playCount > 0 && it.playCount >= it.skipCount }
                    .sortedByDescending { it.totalPlayTimeMs }
                    .take(24)
                    .shuffled()
                    .mapNotNull { it.videoId?.takeIf(String::isNotBlank) }
                val profileSeeds = profileTracks.mapNotNull { it.youtubeVideoIdOrNull() }
                session.enqueueSeeds((localSeeds + profileSeeds).distinct().take(12))
            }
            val resolvedKeys = buildSet {
                addAll(heard.map { GeneratedTrack(it.title, it.artist).key })
                addAll(heard.map { normalizedDiscoveryKey(it.title, it.artist) })
                addAll(profile?.topTrackKeys.orEmpty())
                addAll(profile?.recentTrackKeys.orEmpty())
                profileTracks.forEach {
                    add(it.key)
                    add(normalizedDiscoveryKey(it.name, it.artist))
                }
                addAll(extraKeys)
            }
            val resolvedIds = buildSet {
                addAll(heard.mapNotNull { it.videoId })
                addAll(profileTracks.mapNotNull { it.youtubeVideoIdOrNull() })
                addAll(extraVideoIds)
            }
            (resolvedKeys to resolvedIds).also { cachedSessionHeardSignals = it }
        }
        return session.next(
            heardKeys = keys,
            heardVideoIds = ids,
            excludedKeys = recommendationExclusionKeys.replayCache.lastOrNull().orEmpty(),
        )
    }

    private suspend fun rememberMusicRecommendations(shelves: List<HomeShelf>) {
        val tracks = shelves.flatMap { it.items }.filterIsInstance<HomeShelfItem.Track>()
            .map { GeneratedTrack(it.track.title, it.track.artist) }
        discoverRepository.rememberShownRecommendations(tracks)
    }

    private fun shelfFingerprint(shelf: HomeShelf): String {
        val firstId = when (val item = shelf.items.firstOrNull()) {
            is HomeShelfItem.Track -> item.track.videoId
            is HomeShelfItem.Playlist -> item.playlist.id
            is HomeShelfItem.PodcastEpisode -> item.videoId
            is HomeShelfItem.PodcastShow -> item.browseId
            null -> ""
        }
        return "${shelf.title.trim().lowercase()}_$firstId"
    }

    fun playPodcastEpisode(
        episode: HomeShelfItem.PodcastEpisode,
        queue: List<HomeShelfItem.PodcastEpisode> = listOf(episode),
        sourceLabel: String = "Podcasts",
    ) {
        val tracks = queue.map { it.toPlayableTrack() }
        val index = queue.indexOfFirst { it.videoId == episode.videoId }.coerceAtLeast(0)
        musicPlayer.playPodcastQueue(
            tracks = tracks,
            startIndex = index,
            startPositionMs = 0L,
            sourceLabel = episode.showName?.takeIf { it.isNotBlank() } ?: sourceLabel,
        )
    }

    fun playTrack(track: YouTubeMusicTrack, sourceLabel: String = "Feed") {
        musicPlayer.play(track.toPlayableTrack(), sourceLabel = sourceLabel, startRadio = true)
    }

    fun shuffleTracksQueue(tracks: List<YouTubeMusicTrack>, sourceLabel: String = "Feed") {
        if (tracks.isEmpty()) return
        val shuffled = tracks.shuffled()
        musicPlayer.playQueue(
            shuffled.map { it.toPlayableTrack() },
            startIndex = 0,
            sourceLabel = "$sourceLabel Shuffle",
            enableRadioContinuation = true,
        )
    }

    fun playTracksQueue(tracks: List<YouTubeMusicTrack>, startIndex: Int = 0, sourceLabel: String = "Feed") {
        if (tracks.isEmpty()) return
        val playable = tracks.map { it.toPlayableTrack() }
        musicPlayer.playQueue(
            playable,
            startIndex = startIndex.coerceIn(0, playable.lastIndex.coerceAtLeast(0)),
            sourceLabel = sourceLabel,
            enableRadioContinuation = true,
        )
    }

    private fun RecentTrack.toRecentPlayableTrack() = PlayableTrack(
        title = name,
        artist = artist.displayName,
        album = album.displayName,
        artworkUrl = artworkUrl,
        videoId = GeneratedTrack(name, artist.displayName, artworkUrl, url).youtubeVideoIdOrNull(),
    )

    private fun GeneratedTrack.toFeedPlayableTrack() = PlayableTrack(
        title = name,
        artist = artist,
        album = album,
        artworkUrl = artworkUrl,
        videoId = youtubeVideoIdOrNull(),
    )

    fun enqueueTracks(tracks: List<YouTubeMusicTrack>, @Suppress("UNUSED_PARAMETER") sourceLabel: String = "Feed") {
        enqueuePlayableTracks(tracks.map { it.toPlayableTrack() })
    }

    fun enqueueRecentTracks(tracks: List<RecentTrack>) {
        enqueuePlayableTracks(tracks.map { it.toRecentPlayableTrack() })
    }

    fun enqueueGeneratedTracks(tracks: List<GeneratedTrack>) {
        enqueuePlayableTracks(tracks.map { it.toFeedPlayableTrack() })
    }

    private fun enqueuePlayableTracks(playable: List<PlayableTrack>) {
        if (playable.isEmpty()) return
        musicPlayer.playNext(playable)
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            android.widget.Toast.makeText(
                appContext,
                appContext.getString(R.string.feed_added_to_queue_toast, playable.size),
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
    }

    fun playRecentQueue(tracks: List<RecentTrack>, startIndex: Int = 0) {
        if (tracks.isEmpty()) return
        val playable = tracks.map { it.toRecentPlayableTrack() }
        musicPlayer.playQueue(
            playable,
            startIndex = startIndex.coerceIn(0, playable.lastIndex.coerceAtLeast(0)),
            sourceLabel = "Jump Back In",
            enableRadioContinuation = true,
        )
    }

    fun playGeneratedQueue(tracks: List<GeneratedTrack>, startIndex: Int = 0, sourceLabel: String = "Heavy Rotation") {
        if (tracks.isEmpty()) return
        val playable = tracks.map { it.toFeedPlayableTrack() }
        musicPlayer.playQueue(
            playable,
            startIndex = startIndex.coerceIn(0, playable.lastIndex.coerceAtLeast(0)),
            sourceLabel = sourceLabel,
            enableRadioContinuation = true,
        )
    }

    private suspend fun filterRecommendedSongs(tracks: List<YouTubeMusicTrack>): List<YouTubeMusicTrack> {
        val excluded = discoverRepository.recommendationExclusionKeys()
        return tracks.filterNot { GeneratedTrack(it.title, it.artist).key in excluded }
    }

    fun playArtistRadio(artist: FeedArtist) {
        viewModelScope.launch {
            val seeds = try {
                innerTube.searchSongs("${artist.name} songs", limit = 5, prefetchStreams = false)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                emptyList()
            }
            val seed = seeds.firstOrNull {
                it.artist.contains(artist.name, ignoreCase = true) || artist.name.contains(it.artist, ignoreCase = true)
            } ?: seeds.firstOrNull()
            val related = seed?.let {
                try {
                    recommendationRepository.relatedFor(
                        seedVideoId = it.videoId,
                        title = it.title,
                        artist = it.artist,
                        limit = 25,
                        durationSeconds = it.durationSeconds,
                    )
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Exception) {
                    emptyList()
                }
            }.orEmpty()
            val songs = filterRecommendedSongs((listOfNotNull(seed) + related).distinctBy(YouTubeMusicTrack::videoId))
            if (songs.isNotEmpty()) {
                playTracksQueue(songs, startIndex = 0, sourceLabel = "${artist.name} Radio")
            }
        }
    }

    fun playDiscoveryQuery(title: String, query: String) {
        if (_uiState.value.launchingRadio != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(launchingRadio = title) }
            try {
                // 1. Fetch real genre discovery tracks matching this exact genre from genresRepository
                val genreTracks = try {
                    genresRepository.discoverMore(query)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Exception) {
                    emptyList()
                }

                if (genreTracks.isNotEmpty()) {
                    val playable = genreTracks.map { it.toPlayableTrack() }
                    musicPlayer.playQueue(
                        playable,
                        startIndex = 0,
                        sourceLabel = title,
                        enableRadioContinuation = true,
                    )
                } else {
                    // Fallback to exact search query for this genre
                    val searchResults = try {
                        innerTube.searchSongs("$query songs", limit = 25, prefetchStreams = false)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Exception) {
                        emptyList()
                    }
                    if (searchResults.isNotEmpty()) {
                        playTracksQueue(filterRecommendedSongs(searchResults), sourceLabel = title)
                    }
                }
            } finally {
                _uiState.update { it.copy(launchingRadio = null) }
            }
        }
    }

    fun playPlaylistSummary(summary: YouTubePlaylistSummary) {
        viewModelScope.launch {
            val result = runCatching { innerTube.fetchPlaylist(summary.id, maxTracks = 100) }
                .getOrNull()
            val tracks = result?.tracks.orEmpty()
            if (tracks.isNotEmpty()) {
                val playable = tracks.map { it.toPlayableTrack() }
                musicPlayer.playQueue(playable, startIndex = 0, sourceLabel = summary.title)
            }
        }
    }

    fun playPlaylistById(playlistId: String, title: String) {
        viewModelScope.launch {
            val result = runCatching { innerTube.fetchPlaylist(playlistId, maxTracks = 100) }
                .getOrNull()
            val tracks = result?.tracks.orEmpty()
            if (tracks.isNotEmpty()) {
                val playable = tracks.map { it.toPlayableTrack() }
                musicPlayer.playQueue(playable, startIndex = 0, sourceLabel = title)
            }
        }
    }

    fun openDiscoverMixPlaylist(tile: FeedQuickTile? = null, onOpen: (String) -> Unit) {
        viewModelScope.launch {
            var playlistId = tile?.playlistId
            if (playlistId.isNullOrBlank()) {
                val feed = _uiState.value.feedData
                val found = feed.ytSuggestedPlaylists.firstOrNull { it.title.contains("Discover Mix", ignoreCase = true) }
                    ?: feed.nativeShelves.flatMap { it.items }.filterIsInstance<com.aniket.melodify.app.data.music.HomeShelfItem.Playlist>()
                        .map { it.playlist }.firstOrNull { it.title.contains("Discover Mix", ignoreCase = true) }
                playlistId = found?.id
            }
            if (playlistId.isNullOrBlank()) {
                val mixes = runCatching { innerTube.fetchHomeMixes() }.getOrDefault(emptyList())
                playlistId = mixes.firstOrNull { it.title.contains("Discover Mix", ignoreCase = true) }?.id
            }
            if (playlistId.isNullOrBlank()) {
                val search = runCatching { innerTube.searchPlaylists("Discover Mix") }.getOrDefault(emptyList())
                playlistId = search.firstOrNull { it.title.contains("Discover Mix", ignoreCase = true) }?.id
                    ?: search.firstOrNull()?.id
            }
            onOpen(playlistId?.ifBlank { "RDMPO" } ?: "RDMPO")
        }
    }

    fun playDiscoverMix(tile: FeedQuickTile? = null) {
        viewModelScope.launch {
            var playlistId = tile?.playlistId
            if (playlistId.isNullOrBlank()) {
                val feed = _uiState.value.feedData
                val found = feed.ytSuggestedPlaylists.firstOrNull { it.title.contains("Discover Mix", ignoreCase = true) }
                    ?: feed.nativeShelves.flatMap { it.items }.filterIsInstance<com.aniket.melodify.app.data.music.HomeShelfItem.Playlist>()
                        .map { it.playlist }.firstOrNull { it.title.contains("Discover Mix", ignoreCase = true) }
                playlistId = found?.id
            }
            if (playlistId.isNullOrBlank()) {
                val mixes = runCatching { innerTube.fetchHomeMixes() }.getOrDefault(emptyList())
                playlistId = mixes.firstOrNull { it.title.contains("Discover Mix", ignoreCase = true) }?.id
            }
            if (playlistId.isNullOrBlank()) {
                val search = runCatching { innerTube.searchPlaylists("Discover Mix") }.getOrDefault(emptyList())
                playlistId = search.firstOrNull { it.title.contains("Discover Mix", ignoreCase = true) }?.id
                    ?: search.firstOrNull()?.id
            }
            if (!playlistId.isNullOrBlank()) {
                playPlaylistById(playlistId, "Discover Mix")
            } else {
                playInfiniteRadio()
            }
        }
    }

    fun playMyMix(tile: FeedQuickTile? = null) {
        viewModelScope.launch {
            val playlistId = tile?.playlistId
            val tracks = if (!playlistId.isNullOrBlank()) {
                runCatching { innerTube.fetchPlaylist(playlistId, maxTracks = 100) }.getOrNull()?.tracks.orEmpty()
            } else emptyList()
            val queue = tracks.ifEmpty {
                val recents = _uiState.value.feedData.ytRecentSongs
                val picks = _uiState.value.feedData.quickPicks
                val liked = _uiState.value.feedData.ytLikedSongs
                (recents + liked + picks).distinctBy { it.videoId }.shuffled()
            }
            if (queue.isNotEmpty()) {
                val playable = queue.map { it.toPlayableTrack() }
                musicPlayer.playQueue(playable, startIndex = 0, sourceLabel = "My Mix")
            }
        }
    }

    fun handleQuickTileClick(tile: FeedQuickTile) {
        val videoId = tile.actionVideoId ?: return
        musicPlayer.play(
            PlayableTrack(
                title = tile.title,
                artist = tile.subtitle ?: "",
                artworkUrl = tile.artworkUrl,
                videoId = videoId.takeIf(String::isNotBlank),
            ),
            sourceLabel = "Quick Picks",
        )
    }

    private fun YouTubeMusicTrack.toPlayableTrack(): PlayableTrack = PlayableTrack(
        title = title,
        artist = artist,
        album = album,
        artworkUrl = artworkUrl,
        videoId = videoId.takeIf(String::isNotBlank),
        durationMs = durationSeconds?.takeIf { it > 0 }?.times(1_000L),
    )

    private companion object {
        const val AUTOMATIC_RETRY_MS = 5L * 60 * 1_000
    }
}
