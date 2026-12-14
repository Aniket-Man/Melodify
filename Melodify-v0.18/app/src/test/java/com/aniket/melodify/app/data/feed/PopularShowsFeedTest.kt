package com.aniket.melodify.app.data.feed

import com.google.common.truth.Truth.assertThat
import com.aniket.melodify.app.data.generate.TasteProfileProvider
import com.aniket.melodify.app.data.local.MiscSettings
import com.aniket.melodify.app.data.local.SettingsPreferences
import com.aniket.melodify.app.data.music.HomeChip
import com.aniket.melodify.app.data.music.HomePage
import com.aniket.melodify.app.data.music.HomeShelf
import com.aniket.melodify.app.data.music.HomeShelfItem
import com.aniket.melodify.app.data.music.InnerTubeMusicApi
import com.aniket.melodify.app.data.music.YouTubeMusicTrack
import com.aniket.melodify.app.data.music.YouTubeMusicEntity
import com.aniket.melodify.app.data.music.YouTubeMusicEntityKind
import com.aniket.melodify.app.data.music.YtMusicTasteSignals
import com.aniket.melodify.app.data.playlist.PlaylistRepository
import com.aniket.melodify.app.data.repository.HomeRepository
import com.aniket.melodify.app.data.repository.HomeAlbum
import com.aniket.melodify.app.data.recommend.RecommendationRepository
import com.aniket.melodify.app.data.ytmusic.YtConnection
import com.aniket.melodify.app.data.ytmusic.YtMusicAuthManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.io.IOException
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class PopularShowsFeedTest {

    private val innerTube: InnerTubeMusicApi = mockk(relaxed = true)
    private val recommendationRepository: com.aniket.melodify.app.data.recommend.RecommendationRepository =
        mockk(relaxed = true)
    private val homeRepository: HomeRepository = mockk(relaxed = true)
    private val tasteProfileProvider: TasteProfileProvider = mockk(relaxed = true)
    private val ytAuth: YtMusicAuthManager = mockk(relaxed = true)
    private val playlistRepository: PlaylistRepository = mockk(relaxed = true)
    private val settingsPreferences: SettingsPreferences = mockk(relaxed = true)

    private fun createRepository(): FeedRepository {
        return FeedRepository(
            innerTube,
            recommendationRepository,
            homeRepository,
            tasteProfileProvider,
            ytAuth,
            playlistRepository,
            settingsPreferences,
            org.robolectric.RuntimeEnvironment.getApplication(),
        )
    }

    private fun createShows(count: Int): List<HomeShelfItem.PodcastShow> {
        return (1..count).map { i ->
            HomeShelfItem.PodcastShow(
                browseId = "MPSP_show_$i",
                title = "Show Number $i",
                author = "Author $i",
                artworkUrl = "https://example.com/show_$i.jpg",
            )
        }
    }

    @Before
    fun setUp() {
        coEvery { ytAuth.awaitLoadedConnection() } returns YtConnection()
        coEvery { ytAuth.connection } returns MutableStateFlow(YtConnection())
        coEvery { settingsPreferences.settings } returns MutableStateFlow(MiscSettings(podcastsEnabled = true))
        coEvery { homeRepository.fetchRecentTracks(any(), any(), any(), any()) } returns Result.success(
            com.aniket.melodify.app.data.repository.RecentTracksPage(
                nowPlaying = null,
                tracks = emptyList(),
                page = 1,
                totalPages = 1,
            )
        )
        coEvery { innerTube.fetchHomePage() } returns HomePage(
            shelves = emptyList(),
            chips = listOf(HomeChip(title = "Podcasts", params = "podcast_params_1")),
            songs = listOf(YouTubeMusicTrack("starter", "Starter", "Artist")),
        )
    }

    @Test
    fun emptyNetworkResponseKeepsPreviousDiskSnapshotAndTimestamp() = runBlocking {
        val track = YouTubeMusicTrack("old", "Old song", "Artist")
        coEvery { innerTube.fetchHomePage() } returnsMany listOf(HomePage(songs = listOf(track)), HomePage())
        val repository = createRepository()

        val first = repository.loadFeed("test_user")
        val failure = runCatching { repository.loadFeed("test_user") }.exceptionOrNull()

        assertThat(first.quickPicks).contains(track)
        assertThat(failure).isInstanceOf(IOException::class.java)
        assertThat(createRepository().getCachedFeed("test_user", YtConnection())).isEqualTo(first)
    }

    @Test
    fun refreshEmitsFreshHomePageWithoutWaitingForOtherSources() = runBlocking {
        val oldShelf = HomeShelf("Old", items = listOf(HomeShelfItem.Track(YouTubeMusicTrack("old", "Old", "Artist"))))
        val newShelf = HomeShelf("New", items = listOf(HomeShelfItem.Track(YouTubeMusicTrack("new", "New", "Artist"))))
        coEvery { innerTube.fetchHomePage() } returns HomePage(shelves = listOf(oldShelf))
        val repository = createRepository()
        val cached = repository.loadFeed("test_user")

        val homeStarted = CompletableDeferred<Unit>()
        val homePage = CompletableDeferred<HomePage>()
        val albumLookup = CompletableDeferred<Result<List<HomeAlbum>>>()
        val update = CompletableDeferred<FeedData>()
        coEvery { innerTube.fetchHomePage() } coAnswers {
            homeStarted.complete(Unit)
            homePage.await()
        }
        coEvery { homeRepository.fetchTopAlbums(any(), any(), any()) } coAnswers { albumLookup.await() }
        val load = async { repository.loadFeed("test_user") { update.complete(it) } }

        try {
            withTimeout(5_000) { homeStarted.await() }
            assertThat(update.isCompleted).isFalse()
            homePage.complete(HomePage(shelves = listOf(newShelf)))
            val fresh = withTimeout(5_000) { update.await() }
            assertThat(fresh.nativeShelves).containsExactly(newShelf)
            assertThat(fresh.quickTiles).isEqualTo(cached.quickTiles)
            assertThat(load.isCompleted).isFalse()
        } finally {
            homePage.complete(HomePage())
            albumLookup.complete(Result.success(emptyList()))
        }
        load.await()
        Unit
    }

    @Test
    fun timedOutDiscoveryDoesNotKeepFeedLoading() = runBlocking {
        val connection = YtConnection(cookies = mapOf("session" to "value"), accountName = "User")
        val discoveryCancelled = CompletableDeferred<Unit>()
        coEvery { ytAuth.awaitLoadedConnection() } returns connection
        coEvery { ytAuth.connection } returns MutableStateFlow(connection)
        coEvery { innerTube.fetchTasteSignals(any(), any(), any(), any()) } returns YtMusicTasteSignals(
            likedTracks = listOf(YouTubeMusicTrack("video", "Song", "Artist")),
        )
        coEvery { recommendationRepository.relatedFor(any(), any(), any(), 30, any()) } coAnswers {
            try {
                awaitCancellation()
            } finally {
                discoveryCancelled.complete(Unit)
            }
        }

        withTimeout(10_000) { createRepository().loadFeed("test_user") }
        assertThat(discoveryCancelled.isCompleted).isTrue()
    }

    @Test
    fun albumSourcesLoadInParallel() = runBlocking {
        val artistPageStarted = CompletableDeferred<Unit>()
        val releaseArtistPage = CompletableDeferred<Unit>()
        val albumSearchStarted = CompletableDeferred<Unit>()
        coEvery { innerTube.fetchHomePage() } returns HomePage(
            songs = listOf(YouTubeMusicTrack("video", "Song", "Artist")),
        )
        coEvery { innerTube.searchArtists("Artist", any()) } returns listOf(
            YouTubeMusicEntity(YouTubeMusicEntityKind.ARTIST, "Artist", browseId = "artist_id"),
        )
        coEvery { homeRepository.fetchTopAlbums(any(), any(), any()) } returns Result.success(
            listOf(HomeAlbum("Album", "Artist")),
        )
        coEvery { innerTube.fetchArtistPage(any(), any(), any(), any()) } coAnswers {
            artistPageStarted.complete(Unit)
            releaseArtistPage.await()
            null
        }
        coEvery { innerTube.searchAlbums(any(), any()) } coAnswers {
            albumSearchStarted.complete(Unit)
            emptyList()
        }

        val load = async { createRepository().loadFeed("test_user") }
        try {
            withTimeout(5_000) { artistPageStarted.await() }
            withTimeout(5_000) { albumSearchStarted.await() }
            assertThat(load.isCompleted).isFalse()
        } finally {
            releaseArtistPage.complete(Unit)
        }
        load.await()
        Unit
    }

    @Test
    fun homeShelvesAppearBeforeOtherFeedSourcesFinish() = runBlocking {
        val albumLookup = CompletableDeferred<Result<List<HomeAlbum>>>()
        val firstUpdate = CompletableDeferred<FeedData>()
        val shelf = HomeShelf(
            title = "For you",
            items = listOf(HomeShelfItem.Track(YouTubeMusicTrack("video", "Song", "Artist"))),
        )
        coEvery { innerTube.fetchHomePage() } returns HomePage(shelves = listOf(shelf))
        coEvery { homeRepository.fetchTopAlbums(any(), any(), any()) } coAnswers { albumLookup.await() }

        val load = async { createRepository().loadFeed("test_user") { firstUpdate.complete(it) } }
        try {
            val update = withTimeout(5_000) { firstUpdate.await() }
            assertThat(update.nativeShelves).containsExactly(shelf)
            assertThat(load.isCompleted).isFalse()
        } finally {
            albumLookup.complete(Result.success(emptyList()))
        }
        load.await()
        Unit
    }

    @Test
    fun popularShows_sampleSize_isAtMost10() = runTest {
        val raw28Shows = createShows(28)
        coEvery { innerTube.fetchHomeChip(any()) } returns HomePage(
            shelves = listOf(
                HomeShelf(
                    title = "Shows for you",
                    items = raw28Shows,
                )
            )
        )

        val repository = createRepository()
        val home = repository.loadFeed("test_user")
        coVerify(exactly = 1) { innerTube.fetchHomePage() }
        coVerify(exactly = 0) { innerTube.fetchHomeSongs() }
        coVerify(exactly = 0) { innerTube.fetchHomeMixes() }
        coVerify(exactly = 0) { innerTube.fetchCharts() }
        coVerify(exactly = 0) { innerTube.fetchNewReleases() }
        coVerify(exactly = 0) { innerTube.fetchHomeChip(any()) }
        val feed = checkNotNull(repository.loadDeferredShelf("test_user", YtConnection(), DeferredHomeShelf.PODCASTS, home))

        assertThat(feed.podcastShows).hasSize(10)
        assertThat(feed.podcastShelfTitle).isEqualTo("Shows for you")
        val ids = feed.podcastShows.map { it.showId }
        val rawIds = raw28Shows.map { it.browseId }
        assertThat(rawIds).containsAtLeastElementsIn(ids)
    }

    @Test
    fun popularShows_refreshGivesDifferentSample() = runTest {
        val raw28Shows = createShows(28)
        coEvery { innerTube.fetchHomeChip(any()) } returns HomePage(
            shelves = listOf(
                HomeShelf(
                    title = "Shows for you",
                    items = raw28Shows,
                )
            )
        )

        val repository = createRepository()
        val home = repository.loadFeed("test_user")
        suspend fun loadShows() = repository.loadDeferredShelf("test_user", YtConnection(), DeferredHomeShelf.PODCASTS, home)
        val ids1 = checkNotNull(loadShows()).podcastShows.map { it.showId }
        val ids2 = checkNotNull(loadShows()).podcastShows.map { it.showId }

        assertThat(ids1).hasSize(10)
        assertThat(ids2).hasSize(10)
        // With 28 items, choosing 10 uniformly at random has negligible probability of exact identical ordered match
        val exactlyIdentical = ids1 == ids2
        assertThat(exactlyIdentical).isFalse()
    }

    @Test
    fun popularShows_remainsCachedWithinSession() = runTest {
        val raw28Shows = createShows(28)
        coEvery { innerTube.fetchHomeChip(any()) } returns HomePage(
            shelves = listOf(
                HomeShelf(
                    title = "Shows for you",
                    items = raw28Shows,
                )
            )
        )

        val repository = createRepository()
        val home = repository.loadFeed("test_user")
        val feed = checkNotNull(repository.loadDeferredShelf("test_user", YtConnection(), DeferredHomeShelf.PODCASTS, home))
        val cached = repository.getCachedFeed("test_user", YtConnection())

        assertThat(cached).isNotNull()
        assertThat(cached?.podcastShows).isEqualTo(feed.podcastShows)
        assertThat(cached?.podcastShelfTitle).isEqualTo(feed.podcastShelfTitle)
        assertThat(repository.getCachedFeed("another_user", YtConnection())).isNull()
    }

    @Test
    fun feedRestoresFromDiskAfterProcessRestart() = runTest {
        coEvery { innerTube.fetchHomePage() } returns HomePage(
            shelves = listOf(
                HomeShelf(
                    title = "Quick picks",
                    items = listOf(
                        HomeShelfItem.Track(YouTubeMusicTrack("vid00000001", "Song", "Artist")),
                        HomeShelfItem.Playlist(com.aniket.melodify.app.data.music.YouTubePlaylistSummary("PL1", "Mix")),
                    ),
                )
            ),
            chips = listOf(HomeChip(title = "Podcasts", params = "podcast_params_1")),
        )
        coEvery { innerTube.fetchHomeChip(any()) } returns HomePage(
            shelves = listOf(HomeShelf(title = "Shows for you", items = createShows(3))),
        )

        val feed = createRepository().loadFeed("test_user")

        // A new instance has no memory cache, like a cold start.
        assertThat(createRepository().getCachedFeed("test_user", YtConnection())).isEqualTo(feed)
        assertThat(createRepository().getCachedFeed("another_user", YtConnection())).isNull()
    }

    @Test
    fun emptyPodcastResultDoesNotReplaceTheSavedFeed() = runTest {
        coEvery { innerTube.fetchHomeChip(any()) } returns HomePage(
            shelves = emptyList(),
        )

        val repository = createRepository()
        val home = repository.loadFeed("test_user")
        val shelf = repository.loadDeferredShelf("test_user", YtConnection(), DeferredHomeShelf.PODCASTS, home)

        assertThat(shelf).isNull()
        assertThat(repository.getCachedFeed("test_user", YtConnection())).isEqualTo(home)
    }
}
