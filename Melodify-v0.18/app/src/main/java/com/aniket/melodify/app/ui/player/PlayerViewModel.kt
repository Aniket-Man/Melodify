@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.aniket.melodify.app.ui.player

import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.CheckCircle
import com.aniket.melodify.app.data.playlist.isLikedIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.combinedClickable
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import com.aniket.melodify.app.data.canvas.BestPartClipStore
import com.aniket.melodify.app.data.canvas.LoopFetchOptions
import com.aniket.melodify.app.data.canvas.LoopEngineMode
import com.aniket.melodify.app.data.canvas.LoopVideoSettings
import com.aniket.melodify.app.data.canvas.LoopSceneAnalyzer
import com.aniket.melodify.app.data.canvas.LoopRecommendationHints
import com.aniket.melodify.app.data.canvas.LoopPreparationAttempts
import com.aniket.melodify.app.data.canvas.CanvasCache
import com.aniket.melodify.app.data.canvas.planLoopPreparation
import com.aniket.melodify.app.data.canvas.prepareLoopCandidates
import com.aniket.melodify.app.data.canvas.safeToPrepareLoops
import com.aniket.melodify.app.data.canvas.LoopVideoSource
import com.aniket.melodify.app.data.canvas.CanvasArtwork
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.aniket.melodify.app.ui.common.PredictiveBackScreen
import com.aniket.melodify.app.playback.haptics.MusicHapticsConfig
import com.aniket.melodify.app.playback.haptics.MusicHapticsEngineMode
import com.aniket.melodify.app.playback.haptics.MusicHapticsIntensity
import com.aniket.melodify.app.playback.haptics.MusicHapticsMode
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.HorizontalDivider
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.graphics.lerp
import kotlin.math.cos
import kotlin.math.sin
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import kotlin.math.roundToInt
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import com.aniket.melodify.app.ui.common.adaptiveContentWidth
import com.aniket.melodify.app.ui.common.isTabletOrWideScreen
import com.aniket.melodify.app.ui.theme.LocalMd3NavBar
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AllInclusive
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.ClearAll
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.VolumeMute
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.automirrored.rounded.ArrowForwardIos
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import com.aniket.melodify.app.data.canvas.CanvasKind
import com.aniket.melodify.app.data.canvas.CanvasSource
import com.aniket.melodify.app.data.canvas.OfficialMvLoopFetcher
import com.aniket.melodify.app.data.hybrid.bestpart.BestPartLyric
import com.aniket.melodify.app.data.hybrid.bestpart.playerBestPart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.zIndex
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.palette.graphics.Palette
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import androidx.media3.common.Player
import com.aniket.melodify.app.data.generate.GeneratedTrack
import com.aniket.melodify.app.data.generate.sameSongAs
import com.aniket.melodify.app.data.lyrics.LyricsRepository
import com.aniket.melodify.app.data.lyrics.LyricsResult
import com.aniket.melodify.app.data.lyrics.LyricsSyncType
import kotlinx.coroutines.flow.update
import com.aniket.melodify.app.data.playlist.PlaylistRepository
import com.aniket.melodify.app.data.playlist.SavedPlaylist
import com.aniket.melodify.app.data.playlist.LIKED_SONGS_MODE
import com.aniket.melodify.app.playback.MusicPlayer
import com.aniket.melodify.app.playback.MusicPlayerState
import com.aniket.melodify.app.playback.PlaybackChromeState
import com.aniket.melodify.app.playback.formatSampleRateKHz
import com.aniket.melodify.app.playback.withoutProgress
import com.aniket.melodify.app.playback.isSpatialAudioCodec
import com.aniket.melodify.app.playback.qualityBadgeLabel
import com.aniket.melodify.app.playback.SignalPathReport
import com.aniket.melodify.app.playback.PlaybackProgressState
import com.aniket.melodify.app.data.artwork.ArtworkNormalizer
import com.aniket.melodify.app.playback.PlayableTrack
import com.aniket.melodify.app.playback.isLocalTrack
import com.aniket.melodify.app.playback.toGeneratedTrack
import com.aniket.melodify.app.playback.resolve.MetadataLog
import com.aniket.melodify.app.ui.common.ArtworkImage
import com.aniket.melodify.app.ui.common.ArtworkViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import com.aniket.melodify.app.ui.common.ExpressiveInlineLoadingIndicator
import com.aniket.melodify.app.ui.common.ExpressiveMotion
import com.aniket.melodify.app.ui.common.PlaylistCover
import com.aniket.melodify.app.ui.common.TrackContextMenuSheet
import com.aniket.melodify.app.ui.common.TrackMenuCapabilities
import com.aniket.melodify.app.ui.common.TrackMenuTarget
import com.aniket.melodify.app.ui.common.GroupGap
import com.aniket.melodify.app.ui.common.TopCurvedSectionClipShape
import com.aniket.melodify.app.ui.common.groupPositionFor
import com.aniket.melodify.app.ui.common.groupShape
import com.aniket.melodify.app.ui.theme.LocalLiquidGlass
import com.aniket.melodify.app.ui.theme.LocalIsDarkTheme
import com.aniket.melodify.app.ui.theme.LiquidGlassSurface
import com.aniket.melodify.app.ui.theme.liquidGlass
import com.aniket.melodify.app.ui.theme.liquidGlassChrome
import com.aniket.melodify.app.ui.theme.liquidGlassContainerColor
import com.aniket.melodify.app.ui.theme.liquidGlassSource
import com.aniket.melodify.app.ui.theme.isLiquidGlassBackdropSupported
import com.aniket.melodify.app.ui.theme.LocalLiquidGlassBackdrop
import com.aniket.melodify.app.ui.theme.LocalLiquidGlassOverlayBackdrop
import com.aniket.melodify.app.ui.theme.LiquidGlassPreset
import com.aniket.melodify.app.ui.theme.Backdrop
import com.aniket.melodify.app.ui.theme.rememberLayerBackdrop
import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.scale
import kotlinx.coroutines.isActive
import java.nio.IntBuffer
import kotlin.time.Duration.Companion.seconds
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.math.abs


@HiltViewModel
class PlayerViewModel @Inject constructor(
    val player: MusicPlayer,
    private val playlistRepository: PlaylistRepository,
    private val lyricsRepository: LyricsRepository,
    @ApplicationContext private val appContext: Context,
    private val networkMonitor: com.aniket.melodify.app.data.network.NetworkMonitor,
    private val canvasRepository: com.aniket.melodify.app.data.canvas.CanvasRepository,
    private val mvLoopFetcher: OfficialMvLoopFetcher,
    private val settingsPreferences: com.aniket.melodify.app.data.local.SettingsPreferences,
    val navigator: com.aniket.melodify.app.ui.navigation.ArtistAlbumNavigator,
    val genreExplorer: com.aniket.melodify.app.ui.genres.GenreExplorer,
    val mixLauncher: com.aniket.melodify.app.ui.generate.MixLauncher,
    private val ytMusicLibraryManager: com.aniket.melodify.app.data.ytmusic.YtMusicLibraryManager,
    private val trackLikeController: com.aniket.melodify.app.data.playlist.TrackLikeController,
    private val downloadManager: com.aniket.melodify.app.data.download.TrackDownloadManager,
    private val routeNavigator: com.aniket.melodify.app.ui.navigation.AppRouteNavigator,
    private val localMusicLibrary: com.aniket.melodify.app.data.localmusic.LocalMusicLibrary,
    private val localOfflineRepository: com.aniket.melodify.app.data.localmusic.LocalOfflineRepository,
) : ViewModel() {
    val navEvents = navigator.events
    val state = player.state
    val chromeState = player.chromeState
    val progressState = player.progressState
    /**
     * Sampled copy for the collapsed player's 3 dp bar / ring. Collecting the
     * 60 ms [progressState] from composition scheduled a Compose frame 15x/s
     * even when the sampled value had not changed.
     */
    @OptIn(FlowPreview::class)
    val miniProgressState: StateFlow<PlaybackProgressState> = player.progressState
        .sample(250)
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), player.progressState.value)
    val fullPlayerState = player.state
        .map { it.withoutProgress() }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, player.state.value.withoutProgress())
    val settings: StateFlow<com.aniket.melodify.app.data.local.MiscSettings> = settingsPreferences.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), com.aniket.melodify.app.data.local.MiscSettings())
    val activeDownloads = downloadManager.downloads
        .map { map -> map.values.filter { !it.isFinished && it.error == null } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun openAudiobookDetails(id: String) {
        routeNavigator.navigateTo("audiobooks?bookId=${android.net.Uri.encode(id)}")
    }

    fun navigateToDownloads() {
        routeNavigator.navigateTo(com.aniket.melodify.app.ui.navigation.Screen.Downloads.route)
    }
    private val _customPlaylists = MutableStateFlow<List<SavedPlaylist>>(emptyList())
    val customPlaylists = _customPlaylists.asStateFlow()
    val offlinePlaylists = localOfflineRepository.playlists
    private var customPlaylistsLoaded = false
    val likedTrackKeys = trackLikeController.likedTrackKeys

    // Account controls project the same state as the heart. A second status read
    // could arrive after a tap and make the next request perform the opposite action.
    val youTubeLiked: StateFlow<Boolean?> = combine(
        player.chromeState,
        likedTrackKeys,
        trackLikeController.youTubeConnection,
    ) { state, keys, _ ->
        state.current?.takeIf(trackLikeController::canUseYouTubeLike)
            ?.let { trackLikeController.isLiked(it, keys) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun toggleYouTubeLike(track: PlayableTrack) = toggleLiked(track)

    private val _toastMessage = MutableSharedFlow<String>()
    val toastMessage = _toastMessage.asSharedFlow()

    private fun recordingOffsetKey(track: PlayableTrack): String =
        com.aniket.melodify.app.data.hybrid.RecordingLyricsOffsets.key(lyricsTrackKey(track))

    val liveLyricsOffsetMs: StateFlow<Long> = combine(
        state.map { it.current }.distinctUntilChanged().map { it?.let(::recordingOffsetKey) },
        settingsPreferences.recordingLyricsOffsets,
        settingsPreferences.settings.map { it.lyricsOffsetMs }.distinctUntilChanged(),
    ) { key, offsets, pref ->
        com.aniket.melodify.app.data.hybrid.RecordingLyricsOffsets.effective(key, offsets, pref)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, 0L)

    fun openArtist(name: String, browseId: String? = null) {
        navigator.openArtist(name, browseId)
    }

    fun openAlbum(title: String, artist: String = "", browseId: String? = null) {
        navigator.openAlbum(title, artist, browseId)
    }

    fun setPlayerAutoplay(enabled: Boolean) {
        viewModelScope.launch { settingsPreferences.setAutoplaySimilarEnabled(enabled) }
    }

    fun setLyricsOffsetMs(offsetMs: Long) {
        val track = state.value.current ?: return
        val key = recordingOffsetKey(track)
        viewModelScope.launch {
            settingsPreferences.setRecordingLyricsOffset(key, offsetMs)
        }
    }

    fun setLyricsFontScale(scale: Float) {
        viewModelScope.launch {
            settingsPreferences.setLyricsFontScale(scale)
        }
    }

    fun setLyricsCentered(centered: Boolean) {
        viewModelScope.launch {
            settingsPreferences.setLyricsCentered(centered)
        }
    }

    fun setLyricsStyle(style: LyricsStyle) {
        viewModelScope.launch {
            settingsPreferences.setLyricsStyle(style)
        }
    }

    private val _lyricsState = MutableStateFlow<LyricsUiState>(LyricsUiState.Idle)
    val lyricsState = _lyricsState.asStateFlow()

    private val _lyricsProviderStatuses = MutableStateFlow<Map<com.aniket.melodify.app.data.local.LyricsProvider, LyricsSyncType>>(emptyMap())
    val lyricsProviderStatuses = _lyricsProviderStatuses.asStateFlow()
    private var probeLyricsJob: Job? = null

    private var currentTrackLyricsKey: String? = null
    private var lyricsJob: Job? = null
    private var lyricsPrefetchJob: Job? = null
    private var spotLyricsOverride: Pair<com.aniket.melodify.app.data.local.LyricsProvider?, Set<com.aniket.melodify.app.data.local.LyricsProvider>> = Pair(null, emptySet())

    internal data class PlayerVisuals(
        val key: String? = null,
        val album: CanvasArtwork? = null,
        val loop: CanvasArtwork? = null,
        val loopResolved: Boolean = false,
    )

    private val clips = BestPartClipStore(appContext)
    private val _visuals = MutableStateFlow(PlayerVisuals())
    internal val visuals = _visuals.asStateFlow()
    // The cover-only channel is retained for existing artwork consumers.
    val canvasState = _visuals.map { it.album }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private var canvasJob: Job? = null
    private var loopRetryJob: Job? = null
    private var visualGeneration = 0L
    private val loopResolutionMutex = Mutex()
    private val loopAttempts = LoopPreparationAttempts(android.os.SystemClock::elapsedRealtime)

    private data class LoopPlaybackSnapshot(
        val current: PlayableTrack?,
        val upcoming: List<PlayableTrack>,
        val canPrepare: Boolean,
    )

    private data class PreparationRequest(
        val tracks: List<PlayableTrack>,
        val config: LoopVideoSettings,
        val allowed: Boolean,
    )

    internal fun visualTrackKey(track: PlayableTrack): String =
        track.playbackUrl?.takeIf { track.isLocalTrack() && it.isNotBlank() }?.let { "local|$it" }
            ?: track.videoId?.takeIf(String::isNotBlank)?.let { "id|$it" }
            ?: "meta|${track.artist}|${track.title}|${track.album.orEmpty()}"

    private fun stillShowing(key: String): Boolean =
        _visuals.value.key == key && player.chromeState.value.current?.let(::visualTrackKey) == key

    private fun localLoop(uri: Uri) = CanvasArtwork(url = uri.toString(), source = CanvasSource.LOCAL_CLIP)

    private fun syncedLoopLyrics(track: PlayableTrack): List<BestPartLyric>? {
        val lyrics = (_lyricsState.value as? LyricsUiState.Success)
            ?.takeIf { it.isSynced && it.trackKey == lyricsTrackKey(track) } ?: return null
        return lyrics.lines.map { line -> BestPartLyric(line.timeMs, line.text) }
    }

    internal fun suggestedLoopAnchor(track: PlayableTrack): Long? {
        val lyrics = syncedLoopLyrics(track) ?: return null
        return playerBestPart(null, lyrics, track.durationMs ?: 0L)?.startMs
    }

    internal suspend fun saveSongLoop(key: String, source: Uri, startMs: Long): Boolean {
        if (!stillShowing(key)) return false
        val options = settings.value.loopVideoSettings.fetchOptions
        val output = clips.prepare("user|$key", source, startMs, options.durationMs, options.quality) ?: return false
        if (stillShowing(key) && settings.value.songLoopEnabled) {
            _visuals.value = _visuals.value.copy(loop = localLoop(output), loopResolved = true)
        }
        return true
    }

    fun onCanvasPlaybackFailed(failed: CanvasArtwork) {
        val snapshot = _visuals.value
        fun CanvasArtwork?.isFailed() = this != null && source == failed.source &&
            failed.url in listOf(url, tallUrl, wideUrl, fallbackUrl)
        when {
            snapshot.loop.isFailed() -> {
                canvasRepository.forgetUnplayableArtwork(failed)
                _visuals.value = snapshot.copy(loop = null, loopResolved = true)
                val generation = visualGeneration
                val track = player.chromeState.value.current
                val key = snapshot.key
                val config = settings.value
                // One alternate playback source per generation, not an infinite retry.
                if (key != null && track != null && config.songLoopEnabled &&
                    config.loopVideoSettings.source != LoopVideoSource.SAVED_ONLY &&
                    (config.canvasOverCellular || !networkMonitor.isOnCellular()) &&
                    loopRetryJob == null && failed.source != CanvasSource.LOCAL_CLIP
                ) {
                    _visuals.value = _visuals.value.copy(loopResolved = false)
                    loopRetryJob = viewModelScope.launch {
                        val alternative = loopResolutionMutex.withLock {
                            if (failed.source == CanvasSource.SPOTIFY) {
                                resolveMvLoop(key, track, config.loopVideoSettings.fetchOptions)
                            } else {
                                canvasRepository.canvasFor(track, cellularAllowed = config.canvasOverCellular, kind = CanvasKind.SONG_LOOP)
                            }
                        }
                        if (visualGeneration == generation && stillShowing(key) && _visuals.value.loop == null) {
                            _visuals.value = _visuals.value.copy(loop = alternative, loopResolved = true)
                        }
                    }
                }
            }
            snapshot.album.isFailed() -> {
                canvasRepository.forgetUnplayableArtwork(failed)
                _visuals.value = snapshot.copy(album = null)
            }
        }
    }

    private suspend fun resolveMvLoop(key: String, track: PlayableTrack, options: LoopFetchOptions): CanvasArtwork? =
        mvLoopFetcher.fetch(key, track, syncedLoopLyrics(track).orEmpty(), options)?.let {
            CanvasArtwork(url = it.toString(), source = CanvasSource.OFFICIAL_MV)
        }


    private suspend fun resolveSongLoop(
        key: String, track: PlayableTrack, loopOptions: LoopFetchOptions,
        cellular: Boolean, onlineVisualsAllowed: Boolean,
    ): CanvasArtwork? {
        val saved = clips.cached("user|$key")
        val legacy = if (loopOptions.source == LoopVideoSource.SAVED_ONLY ||
            (loopOptions.quality == 720 && loopOptions.durationSeconds == 10)) clips.cached(key) else null
        suspend fun spotify() = canvasRepository.canvasFor(track, cellularAllowed = cellular, kind = CanvasKind.SONG_LOOP)
        suspend fun musicVideo(): CanvasArtwork? {
            val cached = clips.cached(loopOptions.cacheKey(key))
            if (cached != null) return CanvasArtwork(url = cached.toString(), source = CanvasSource.OFFICIAL_MV)
            val old = (clips.cached(loopOptions.classicalCacheKey(key))
                ?: clips.cached(loopOptions.legacyCacheKey(key) + "|ai-rank-v1|${loopOptions.engine}")
                ?: clips.cached(loopOptions.legacyCacheKey(key))
                ?: clips.cached(loopOptions.legacyCacheKey(key).replaceFirst("mv-v5|","mv-v4|"))
                ?: clips.cached("mv-v2|${loopOptions.quality}|${loopOptions.durationSeconds}|$key"))
                ?.let { CanvasArtwork(url = it.toString(), source = CanvasSource.OFFICIAL_MV) }
            return if (onlineVisualsAllowed) resolveMvLoop(key, track, loopOptions) ?: old else old
        }
        return saved?.let(::localLoop) ?: when (loopOptions.source) {
            LoopVideoSource.SAVED_ONLY -> legacy?.let(::localLoop)
            LoopVideoSource.MUSIC_VIDEO_FIRST -> musicVideo() ?: (if (onlineVisualsAllowed) spotify() else null)
            LoopVideoSource.AUTO -> legacy?.let(::localLoop) ?:
                clips.cached(loopOptions.cacheKey(key))?.let {
                    CanvasArtwork(url = it.toString(), source = CanvasSource.OFFICIAL_MV)
                } ?: (if (onlineVisualsAllowed) spotify() else null) ?: musicVideo()
            LoopVideoSource.CANVAS_FIRST ->
                (if (onlineVisualsAllowed) spotify() else null) ?: musicVideo()
        } ?: legacy?.let(::localLoop)
    }

    private fun startPredictiveLoops() {
        viewModelScope.launch {
            combine(
                settingsPreferences.settings.map { it.loopVideoSettings.let { settings -> settings.cacheLimitMb to settings.preferRemovableCache } }.distinctUntilChanged(),
                _visuals.map { it.loop?.url }.distinctUntilChanged(),
            ) { limit, path -> limit to path }.collect { (limit, path) ->
                clips.configureCacheLimit(limit.first, path?.let(Uri::parse), limit.second)
            }
        }
        viewModelScope.launch {
            val playback = combine(
                fullPlayerState.map { state ->
                    LoopPlaybackSnapshot(
                        state.current,
                        player.peekUpcomingIndices(10).mapNotNull { state.queue.getOrNull(it) },
                        !state.isBuffering && !state.isCrossfading && (state.current == null || state.isPlaying &&
                            state.current?.mediaType == com.aniket.melodify.app.playback.MediaType.SONG),
                    )
                }.distinctUntilChanged(),
                _visuals.map { it.key to it.loopResolved }.distinctUntilChanged(),
            ) { state, visuals ->
                state.copy(canPrepare = state.canPrepare && (state.current == null ||
                    visuals.first == state.current?.let(::visualTrackKey) && visuals.second))
            }.distinctUntilChanged()
            val routes = combine(networkMonitor.isOnline, networkMonitor.activeRoute.map {
                it.isCellular to it.isUnmetered
            }.distinctUntilChanged()) { online, route -> Triple(online, route.first, route.second) }
            val resources = flow {
                while (true) {
                    emit(safeToPrepareLoops(appContext))
                    delay(3_000)
                }
            }.flowOn(Dispatchers.Default).distinctUntilChanged()
            combine(
                playback,
                settingsPreferences.settings.map { Triple(it.songLoopEnabled, it.canvasOverCellular, it.loopVideoSettings.normalized()) }.distinctUntilChanged(),
                LoopRecommendationHints.tracks,
                routes,
                resources,
            ) { state, flags, recommended, route, resourceOk ->
                val config = flags.third
                val allowed = flags.first && state.canPrepare && route.first && resourceOk &&
                    (route.third || (flags.second && config.prefetchOverCellular && route.second))
                PreparationRequest(
                    planLoopPreparation(state.current, state.upcoming, recommended, config), config, allowed,
                )
            }.distinctUntilChanged().collectLatest { request ->
                if (!request.allowed) return@collectLatest
                // Give current audio and its read-ahead buffer a head start.
                delay(2_000)
                val options = request.config.fetchOptions
                prepareLoopCandidates(
                    request.tracks, loopAttempts,
                    attemptKey = { "${options.cacheKey(visualTrackKey(it))}|${options.source}|${options.engine}" },
                    allowed = { safeToPrepareLoops(appContext) },
                ) { track ->
                    // collectLatest cancels obsolete queue work; a shared gate
                    // prevents simultaneous foreground/background clip export.
                    withTimeoutOrNull(180_000) {
                        loopResolutionMutex.withLock {
                            val artwork = resolveSongLoop(visualTrackKey(track), track, options,
                                cellular = request.config.prefetchOverCellular, onlineVisualsAllowed = true)
                                ?: return@withLock false
                            val uri = Uri.parse(artwork.url)
                            if (uri.scheme == "file") {
                                val file = uri.path?.let { java.io.File(it) } ?: return@withLock false
                                LoopSceneAnalyzer.analyze(file, context = appContext,
                                    useAi = options.engine != LoopEngineMode.CLASSIC,
                                    usePose = options.engine == LoopEngineMode.ADVANCED)?.usable == true
                            } else {
                                CanvasCache.warmProgressive(appContext, artwork)
                            }
                        }
                    } ?: false
                }
            }
        }
    }

    private companion object {
        /** Spinner only appears when loading actually takes time; cache
         *  hits resolve well inside this window with no flash. */
        const val LOADING_SPINNER_DELAY_MS = 250L
        const val LYRICS_PREFETCH_COUNT = 5

    }

    init {
        player.restoreSessionIfNeeded()
        startPredictiveLoops()
        viewModelScope.launch {
            playlistRepository.changes.collect {
                if (customPlaylistsLoaded) refreshCustomPlaylists()
            }
        }
        viewModelScope.launch {
            ytMusicLibraryManager.playlists.collect {
                if (customPlaylistsLoaded) refreshCustomPlaylists()
            }
        }
        viewModelScope.launch {
            combine(
                player.chromeState.map { it.current }.distinctUntilChanged(),
                settingsPreferences.settings.map { it.wordByWordLyrics }.distinctUntilChanged(),
            ) { track, wordByWord -> track to wordByWord }.collect { (track, wordByWord) ->
                val songKey = track?.let(::lyricsTrackKey)
                val key = songKey?.let { "$it|$wordByWord" }
                if (key != currentTrackLyricsKey) {
                    // Only the last field (word-by-word) differs on a same-song refresh.
                    val songChanged = songKey != currentTrackLyricsKey?.substringBeforeLast('|')
                    currentTrackLyricsKey = key
                    spotLyricsOverride = Pair(null, emptySet())
                    probeLyricsJob?.cancel()
                    _lyricsProviderStatuses.value = emptyMap()
                    if (track != null) {
                        if (songChanged) {
                            _lyricsState.value = LyricsUiState.Loading
                            player.preloadBestPart(track)
                        }
                        loadLyrics(track, forceRefresh = false)
                    } else {
                        lyricsJob?.cancel()
                        _lyricsState.value = LyricsUiState.Idle
                    }
                }
            }
        }
        viewModelScope.launch {
            combine(
                player.chromeState.map { it.current }.distinctUntilChanged(),
                settingsPreferences.settings.map {
                    Triple(it.canvasEnabled, it.songLoopEnabled, it.canvasOverCellular) to it.loopVideoSettings.fetchOptions
                }.distinctUntilChanged(),
                networkMonitor.isCellular,
            ) { track, toggles, onCellular -> Triple(track, toggles, onCellular) }.collect { (track, toggles, onCellular) ->
                val (basic, loopOptions) = toggles
                val (albumEnabled, loopEnabled, cellular) = basic
                val generation = ++visualGeneration
                val onlineVisualsAllowed = cellular || !onCellular
                val key = track?.let(::visualTrackKey)
                val previous = _visuals.value
                canvasJob?.cancel()
                loopRetryJob?.cancel()
                loopRetryJob = null
                _visuals.value = PlayerVisuals(key = key, loopResolved = !loopEnabled)
                if (track == null || key == null || (!albumEnabled && !loopEnabled) ||
                    track.mediaType != com.aniket.melodify.app.playback.MediaType.SONG
                ) return@collect

                if (albumEnabled && onlineVisualsAllowed) {
                    _visuals.value = _visuals.value.copy(album =
                        canvasRepository.cachedAlbumMotion(track, cellularAllowed = cellular)
                        ?: previous.album.takeIf { previous.key == key && onlineVisualsAllowed })
                }
                canvasJob = viewModelScope.launch {
                    // Separate children and state slots: a ready URL is not a visible frame.
                    if (albumEnabled && onlineVisualsAllowed) launch {
                        val art = canvasRepository.canvasFor(track, cellularAllowed = cellular,
                            kind = CanvasKind.ALBUM_MOTION)
                        if (art != null && visualGeneration == generation && stillShowing(key)) _visuals.value = _visuals.value.copy(album = art)
                    }
                    if (loopEnabled) launch {
                        val loop = loopResolutionMutex.withLock {
                            resolveSongLoop(key, track, loopOptions, cellular, onlineVisualsAllowed)
                        }
                        if (visualGeneration == generation && stillShowing(key)) {
                            val existing = _visuals.value.loop
                            _visuals.value = _visuals.value.copy(
                                loop = existing?.takeIf { it.source == CanvasSource.LOCAL_CLIP } ?: loop,
                                loopResolved = true,
                            )
                        }
                    }
                }
            }
        }
    }

    private suspend fun refreshCustomPlaylists() {
        try {
            val local = playlistRepository.getAll()
                .filter { it.mode == "custom" || it.mode == LIKED_SONGS_MODE }
                .sortedByDescending { it.mode == LIKED_SONGS_MODE }
            val remote = ytMusicLibraryManager.playlists.value.filterNot { r ->
                local.any { l ->
                    (l.remotePlaylistId != null && l.remotePlaylistId == r.remotePlaylistId) ||
                    l.title.equals(r.title, ignoreCase = true)
                }
            }
            _customPlaylists.value = (local + remote).distinctBy { it.id }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            customPlaylistsLoaded = false
            android.util.Log.e("PlayerViewModel", "Couldn't refresh playlists", error)
        }
    }

    fun prepareCustomPlaylists() {
        if (customPlaylistsLoaded) return
        customPlaylistsLoaded = true
        viewModelScope.launch { refreshCustomPlaylists() }
    }

    fun selectLyricsProvider(provider: com.aniket.melodify.app.data.local.LyricsProvider) {
        val track = player.state.value.current ?: return
        spotLyricsOverride = Pair(provider, emptySet())
        loadLyrics(track, forceRefresh = true, overrideProvider = provider, excludedProviders = emptySet())
    }

    fun tryAnotherLyricsSource() {
        val track = player.state.value.current ?: return
        val currentSource = (_lyricsState.value as? LyricsUiState.Success)?.source
        val currentProvider = com.aniket.melodify.app.data.lyrics.providerForSource(currentSource)
        val newExcluded = if (currentProvider != null) {
            spotLyricsOverride.second + currentProvider
        } else {
            spotLyricsOverride.second
        }
        spotLyricsOverride = Pair(null, newExcluded)
        loadLyrics(track, forceRefresh = true, overrideProvider = null, excludedProviders = newExcluded)
    }

    fun probeLyricsProviders() {
        val track = player.state.value.current ?: return
        probeLyricsJob?.cancel()
        val durationSeconds = if (player.state.value.durationMs > 0) {
            (player.state.value.durationMs / 1000).toInt()
        } else {
            track.durationMs?.takeIf { it > 0 }?.let { (it / 1000).toInt() }
        }
        probeLyricsJob = viewModelScope.launch {
            lyricsRepository.probeAllProviders(
                title = track.title,
                artist = track.artist,
                album = track.album,
                durationSeconds = durationSeconds,
                videoId = track.videoId,
                onStatusUpdated = { provider, status ->
                    _lyricsProviderStatuses.update { current ->
                        current + (provider to status)
                    }
                },
            )
        }
    }

    fun loadLyrics(
        track: PlayableTrack,
        forceRefresh: Boolean = false,
        overrideProvider: com.aniket.melodify.app.data.local.LyricsProvider? = spotLyricsOverride.first,
        excludedProviders: Set<com.aniket.melodify.app.data.local.LyricsProvider> = spotLyricsOverride.second,
    ) {
        val knownStatuses = lyricsRepository.getKnownProviderStatuses(track.title, track.artist, track.videoId)
        if (knownStatuses.isNotEmpty()) {
            _lyricsProviderStatuses.update { current -> current + knownStatuses }
        }
        if (track.mediaType != com.aniket.melodify.app.playback.MediaType.SONG) {
            // Podcast episodes have no lyrics: skip every provider instead of
            // burning a lookup on a title that can never match.
            lyricsJob?.cancel()
            lyricsJob = null
            _lyricsState.value = LyricsUiState.Idle
            return
        }
        lyricsJob?.cancel()
        lyricsPrefetchJob?.cancel()
        lyricsJob = viewModelScope.launch {
            MetadataLog.started("lyrics", track.videoId)
            // Hold the previous track's lyrics instead of flashing the
            // spinner on every change: cache hits resolve in milliseconds,
            // so the indicator only appears when loading actually takes time.
            val loadingIndicator = launch {
                delay(LOADING_SPINNER_DELAY_MS)
                _lyricsState.value = LyricsUiState.Loading
            }
            try {
                // The track's own duration first: it is what upcoming songs are prefetched with, so the
                // lyrics cache (keyed by duration) hits when one of them starts playing.
                val durationSeconds = track.durationMs?.takeIf { it > 0 }?.let { (it / 1000).toInt() }
                    ?: player.state.value.durationMs.takeIf { it > 0 }?.let { (it / 1000).toInt() }
                val wordByWord = settingsPreferences.settings.first().wordByWordLyrics

                val result = try {
                    val resolvedLrc = withContext(Dispatchers.IO) {
                        val resolvedLocalUrl = com.aniket.melodify.app.data.generate.LocalAudioFormats
                            .importedPathOrNull(track.playbackUrl)
                        resolvedLocalUrl?.let { localMusicLibrary.lrcUriFor(it) }
                            ?: resolvedLocalUrl?.let(com.aniket.melodify.app.data.generate.LocalAudioFormats::lrcPathFor)
                    }
                    lyricsRepository.getLyrics(
                        title = track.title,
                        artist = track.artist,
                        album = track.album,
                        durationSeconds = durationSeconds,
                        forceRefresh = forceRefresh,
                        wordByWord = wordByWord,
                        videoId = track.videoId,
                        localLrcPath = resolvedLrc,
                        localAudioUrl = track.playbackUrl.takeIf { track.isLocalTrack() },
                        overrideProvider = overrideProvider,
                        excludedProviders = excludedProviders,
                        onPartialResult = { partial ->
                            coroutineContext.ensureActive()
                            publishLyrics(partial, wanted = track)
                        },
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    LyricsResult.Error(error.message ?: "Couldn't load lyrics")
                }
                coroutineContext.ensureActive()
                if (result is LyricsResult.Success || _lyricsState.value !is LyricsUiState.Success) {
                    publishLyrics(result, wanted = track)
                }
                if (!forceRefresh) prefetchUpcomingLyrics(wordByWord)
            } finally {
                loadingIndicator.cancel()
            }
        }
    }

    /**
     * Loads the next songs' lyrics one at a time after the current song's, so a skip or the next
     * song shows them at once from the cache. Restarted (and the old run cancelled) on every track.
     */
    private fun prefetchUpcomingLyrics(wordByWord: Boolean) {
        lyricsPrefetchJob?.cancel()
        lyricsPrefetchJob = viewModelScope.launch {
            val state = player.state.value
            val upcoming = state.queue
                .drop(state.currentIndex + 1)
                .take(LYRICS_PREFETCH_COUNT)
                .filter { it.mediaType == com.aniket.melodify.app.playback.MediaType.SONG && !it.isLocalTrack() }
            for (next in upcoming) {
                try {
                    lyricsRepository.getLyrics(
                        title = next.title,
                        artist = next.artist,
                        album = next.album,
                        durationSeconds = next.durationMs?.takeIf { it > 0 }?.let { (it / 1000).toInt() },
                        wordByWord = wordByWord,
                        videoId = next.videoId,
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    // A miss here just means the song loads its lyrics normally when it plays.
                }
            }
        }
    }

    private fun isWantedLyricsTrack(wanted: PlayableTrack?): Boolean {
        if (wanted == null) return true
        val current = player.state.value.current ?: return false
        return if (!wanted.videoId.isNullOrBlank() || !current.videoId.isNullOrBlank()) {
            !wanted.videoId.isNullOrBlank() && wanted.videoId == current.videoId
        } else {
            val wantedLocal = com.aniket.melodify.app.data.generate.LocalAudioFormats.importedPathOrNull(wanted.playbackUrl)
            val currentLocal = com.aniket.melodify.app.data.generate.LocalAudioFormats.importedPathOrNull(current.playbackUrl)
            current.title.equals(wanted.title, ignoreCase = true) &&
                current.artist.equals(wanted.artist, ignoreCase = true) &&
                (wantedLocal == null || currentLocal == null || wantedLocal == currentLocal)
        }
    }

    private suspend fun publishLyrics(result: LyricsResult, wanted: PlayableTrack? = null) {
        // A superseded fetch (user skipped while it was in flight) must
        // never paint the previous song's lyrics over the new one. The job
        // cancel covers most of it; this covers the already-posted tail.
        val resolvedTrack = withContext(Dispatchers.Main.immediate) {
            if (!isWantedLyricsTrack(wanted)) return@withContext null
            wanted ?: player.state.value.current
        }
        if (wanted != null && resolvedTrack == null) return

        when (result) {
            is LyricsResult.Success -> {
                val (uiState, preparedLines) = withContext(Dispatchers.Default) {
                    val lines = if (result.isSynced && result.lines.isNotEmpty() && !result.isInstrumental) {
                        com.aniket.melodify.app.ui.player.normalizeWordSpacing(
                            com.aniket.melodify.app.data.lyrics.LyricsRepository.normalizeLyricTiming(
                                com.aniket.melodify.app.data.lyrics.LyricsSanitizer.sanitize(result.lines),
                            ),
                        )
                    } else result.lines.filterNot {
                        com.aniket.melodify.app.data.lyrics.LyricsSanitizer.shouldSuppress(it.text)
                    }
                    val plain = com.aniket.melodify.app.data.lyrics.LyricsSanitizer.sanitizePlain(result.plainLyrics)
                    val state = LyricsUiState.Success(
                        lines = lines,
                        isSynced = result.isSynced,
                        isWordSynced = result.isWordSynced || lines.any { it.hasSyllables },
                        plainLyrics = plain,
                        isInstrumental = result.isInstrumental,
                        source = result.source,
                        trackKey = resolvedTrack?.let(::lyricsTrackKey),
                    )
                    state to lines
                }
                withContext(Dispatchers.Main.immediate) {
                    if (!isWantedLyricsTrack(wanted)) return@withContext
                    val prov = com.aniket.melodify.app.data.lyrics.providerForSource(result.source)
                    if (prov != null) {
                        val status = when {
                            result.isWordSynced -> LyricsSyncType.WORD_SYNC
                            result.isSynced && result.lines.isNotEmpty() -> LyricsSyncType.LINE_SYNC
                            !result.plainLyrics.isNullOrBlank() || result.lines.isNotEmpty() -> LyricsSyncType.NO_SYNC
                            else -> LyricsSyncType.NO_LYRICS
                        }
                        _lyricsProviderStatuses.update { it + (prov to status) }
                    }
                    if (result.isSynced && !result.isInstrumental) {
                        // The OriginOS music card shows the same lyrics as this screen.
                        resolvedTrack?.let {
                            com.aniket.melodify.app.playback.OriginOsMusicCard.publishPlayerLyrics(it, preparedLines)
                        }
                    }
                    _lyricsState.value = uiState
                }
            }
            is LyricsResult.Empty -> {
                withContext(Dispatchers.Main.immediate) {
                    if (isWantedLyricsTrack(wanted)) _lyricsState.value = LyricsUiState.Empty
                }
            }
            is LyricsResult.Error -> {
                withContext(Dispatchers.Main.immediate) {
                    if (isWantedLyricsTrack(wanted)) _lyricsState.value = LyricsUiState.Error(result.message)
                }
            }
        }
    }

    fun retryLyrics() {
        val track = player.state.value.current ?: return
        loadLyrics(track, forceRefresh = true)
    }

    fun addToPlaylists(
        playlistIds: Set<Long>,
        duplicatePlaylistIds: Set<Long>,
        track: PlayableTrack,
    ) {
        if (playlistIds.isEmpty()) return
        val move = takeQuickMove(track)
        viewModelScope.launch {
            try {
                val generatedTrack = track.toGeneratedTrack()
                var remoteChanged = false
                val addedIds = mutableListOf<Long>()
                playlistIds.forEach { playlistId ->
                    val allowDuplicate = playlistId in duplicatePlaylistIds
                    try {
                        if (playlistId < 0L) {
                            val added = ytMusicLibraryManager.addTrack(playlistId, generatedTrack, allowDuplicate)
                            remoteChanged = remoteChanged || added
                            if (added) addedIds += playlistId
                        } else {
                            val added = playlistRepository.addTrack(
                                id = playlistId,
                                track = generatedTrack,
                                allowDuplicate = allowDuplicate,
                            )
                            if (added) addedIds += playlistId
                        }
                    } catch (e: Exception) {
                        android.util.Log.w("PlayerViewModel", "Failed adding track to playlist $playlistId", e)
                    }
                }
                addedIds.forEach { settingsPreferences.recordPlaylistAdd(it) }
                move?.let { finishQuickMove(it, addedIds.firstOrNull { id -> id != it.playlistId }) }
                if (remoteChanged || (move?.added == true && move.playlistId < 0L)) {
                    ytMusicLibraryManager.refresh()
                    refreshCustomPlaylists()
                }
                _toastMessage.emit(if (addedIds.isNotEmpty()) "Added to playlist" else "Couldn't add to playlist")
            } catch (e: Exception) {
                android.util.Log.e("PlayerViewModel", "Error adding track to playlists", e)
                _toastMessage.emit("Couldn't add to playlist")
            }
        }
    }

    suspend fun findDuplicatePlaylistIds(playlistIds: Set<Long>, track: PlayableTrack): Set<Long> {
        val generatedTrack = track.toGeneratedTrack()
        val localDuplicates = _customPlaylists.value
            .filter { playlist ->
                playlist.id in playlistIds &&
                    playlist.remotePlaylistId == null &&
                    playlist.tracks.any {
                        it.key == generatedTrack.key ||
                            (it.name.equals(generatedTrack.name, ignoreCase = true) && it.artist.equals(generatedTrack.artist, ignoreCase = true))
                    }
            }
            .mapTo(mutableSetOf(), SavedPlaylist::id)
        val remoteIds = playlistIds.filterTo(mutableSetOf()) { it < 0L }
        return localDuplicates + ytMusicLibraryManager.findDuplicatePlaylistIds(remoteIds, generatedTrack)
    }

    suspend fun findCachedDuplicatePlaylistIds(playlistIds: Set<Long>, track: PlayableTrack): Set<Long> {
        val generatedTrack = track.toGeneratedTrack()
        val remoteIds = playlistIds.filterTo(mutableSetOf()) { it < 0L }
        return ytMusicLibraryManager.findCachedDuplicatePlaylistIds(remoteIds, generatedTrack)
    }

    fun createPlaylistAndAdd(title: String, track: PlayableTrack) {
        if (title.isBlank()) return
        val move = takeQuickMove(track)
        viewModelScope.launch {
            runCatching {
                val playlist = playlistRepository.createCustom(title)
                if (playlistRepository.addTrack(playlist.id, track.toGeneratedTrack())) {
                    settingsPreferences.recordPlaylistAdd(playlist.id)
                }
                move?.let { finishQuickMove(it, playlist.id) }
                _toastMessage.emit("Added to playlist")
            }
        }
    }

    /** One queue swipe: where the song went, and whether it was new there. */
    data class QuickAdd(val track: PlayableTrack, val playlistId: Long, val title: String, val added: Boolean)

    /** Armed by "Change": the next pick for this song moves it there and makes that the quick playlist. */
    private var pendingQuickMove: QuickAdd? = null

    /**
     * Adds [track] to the quick playlist without duplicating it. Resolves to null when
     * there is no quick playlist yet, it was deleted, or the add failed: the caller
     * opens the picker. Runs in [viewModelScope] so leaving the queue can't cut the
     * write off between the insert and its saved count.
     */
    internal fun saveQueueAsPlaylist(title: String, queue: List<PlayableTrack>): Deferred<String?> =
        viewModelScope.async {
            if (title.isBlank() || queue.isEmpty()) return@async null
            try {
                val saved = playlistRepository.save(
                    title = title.trim().take(80), subtitle = "Saved from queue",
                    mode = "custom", tracks = queue.map { it.toGeneratedTrack() },
                )
                playlistRepository.getById(saved.id)?.takeIf { it.tracks.isNotEmpty() }?.title
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }

    fun quickAddToPlaylist(track: PlayableTrack): Deferred<QuickAdd?> = viewModelScope.async {
        try {
            // Device files without a videoId only go into offline playlists: let the picker handle them.
            if (track.videoId.isNullOrBlank() && track.isLocalTrack()) return@async null
            val id = settingsPreferences.quickPlaylistId() ?: return@async null
            refreshCustomPlaylists()
            val playlist = _customPlaylists.value.firstOrNull { it.id == id } ?: return@async null
            if (findDuplicatePlaylistIds(setOf(id), track).isNotEmpty()) {
                return@async QuickAdd(track, id, playlist.title, added = false)
            }
            val generated = track.toGeneratedTrack()
            val added = if (id < 0L) ytMusicLibraryManager.addTrack(id, generated) else playlistRepository.addTrack(id, generated)
            if (!added) {
                // The repository's videoId check can catch a copy the name check above missed.
                return@async if (id >= 0L && playlistRepository.getById(id)?.tracks?.any { it.sameSongAs(generated) } == true) {
                    QuickAdd(track, id, playlist.title, added = false)
                } else null
            }
            settingsPreferences.recordPlaylistAdd(id)
            QuickAdd(track, id, playlist.title, added = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("PlayerViewModel", "Quick add to playlist failed", e)
            null
        }
    }

    fun beginQuickPlaylistChange(from: QuickAdd) {
        pendingQuickMove = from
    }

    fun cancelQuickPlaylistChange() {
        pendingQuickMove = null
    }

    private fun takeQuickMove(track: PlayableTrack): QuickAdd? =
        pendingQuickMove?.takeIf { it.track == track }.also { pendingQuickMove = null }

    /** Picking the old playlist again leaves everything as it was. */
    private suspend fun finishQuickMove(move: QuickAdd, targetId: Long?) {
        if (targetId == null || targetId == move.playlistId) return
        settingsPreferences.setQuickPlaylistId(targetId)
        // Only undo our own add: a song that was already there before the swipe stays.
        if (!move.added) return
        val generated = move.track.toGeneratedTrack()
        val removed = runCatching {
            val remote = move.playlistId < 0L
            val before = (if (remote) ytMusicLibraryManager.loadDetail(move.playlistId) else playlistRepository.getById(move.playlistId))
                ?.tracks.orEmpty()
            val index = before.indexOfFirst { it.sameSongAs(generated) }
            if (index < 0) return@runCatching true // already gone
            // Both return the unchanged playlist when the removal fails, so compare sizes.
            val after = if (remote) ytMusicLibraryManager.removeTrack(move.playlistId, index) else playlistRepository.removeTrack(move.playlistId, index)
            after != null && after.tracks.size < before.size
        }.onFailure { android.util.Log.w("PlayerViewModel", "Couldn't remove moved song from ${move.playlistId}", it) }
            .getOrDefault(false)
        if (!removed) _toastMessage.emit("Couldn't remove it from ${move.title}")
    }

    fun addToOfflinePlaylists(playlistIds: Set<String>, track: PlayableTrack) {
        val url = track.playbackUrl?.takeIf { it.isNotBlank() } ?: return
        if (playlistIds.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                var added = false
                playlistIds.forEach { playlistId ->
                    if (localOfflineRepository.addTracksToPlaylist(playlistId, listOf(url)) > 0) {
                        added = true
                    }
                }
                _toastMessage.emit(if (added) "Added to offline playlist" else "Already in offline playlist")
            }
        }
    }

    fun createOfflinePlaylistAndAdd(title: String, track: PlayableTrack) {
        val clean = title.trim()
        val url = track.playbackUrl?.takeIf { it.isNotBlank() } ?: return
        if (clean.isBlank()) return
        viewModelScope.launch {
            runCatching {
                localOfflineRepository.createPlaylist(clean, listOf(url))
                _toastMessage.emit("Added to offline playlist")
            }
        }
    }

    fun toggleLiked(track: PlayableTrack) {
        viewModelScope.launch {
            try {
                val liked = trackLikeController.toggle(track)
                _toastMessage.emit(if (liked) "Added to Liked Songs" else "Removed from Liked Songs")
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                android.util.Log.e("PlayerViewModel", "Like toggle failed", error)
                // emit, not tryEmit: this flow has no buffer, so tryEmit was always dropped.
                _toastMessage.emit("Couldn't update Liked Songs")
            }
        }
    }

    fun like(track: PlayableTrack) {
        viewModelScope.launch {
            try {
                trackLikeController.like(track)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                android.util.Log.e("PlayerViewModel", "Like failed", error)
                _toastMessage.emit("Couldn't update Liked Songs")
            }
        }
    }
}

internal fun lyricsTrackKey(track: PlayableTrack): String {
    val base = "${track.videoId ?: ""}|${track.artist}|${track.title}"
    val localPath = com.aniket.melodify.app.data.generate.LocalAudioFormats.importedPathOrNull(track.playbackUrl)
    return if (localPath != null) "$base|$localPath" else base
}
