package com.aniket.melodify.app.ui.player

import android.app.Activity
import android.content.pm.ActivityInfo
import android.os.SystemClock
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.unit.sp
import com.aniket.melodify.app.ui.common.ExpressiveMotion
import kotlinx.coroutines.Job
import android.content.ContextWrapper
import android.util.Log
import android.view.SurfaceView
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.runtime.mutableDoubleStateOf
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import com.aniket.melodify.app.playback.ChunkedRangeDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import com.aniket.melodify.app.R
import com.aniket.melodify.app.data.music.startupVideoRendition
import com.aniket.melodify.app.data.music.YouTubeVideoStream
import com.aniket.melodify.app.data.music.TextMatch
import com.aniket.melodify.app.data.video.SyncedVideoRepository
import com.aniket.melodify.app.data.video.VideoSearchCandidate
import com.aniket.melodify.app.data.video.VideoSyncPoint
import com.aniket.melodify.app.data.video.videoSyncPosition
import com.aniket.melodify.app.data.video.extractYoutubeVideoId
import com.aniket.melodify.app.playback.MusicPlayer
import com.aniket.melodify.app.playback.PlayableTrack
import com.aniket.melodify.app.ui.common.EdgeToEdgeDialogWindow
import com.aniket.melodify.app.ui.common.ExpressiveLoadingIndicator
import com.aniket.melodify.app.ui.common.adaptiveContentWidth
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.abs

private const val TAG = "SyncedVideoViewModel"
internal const val SYNCED_VIDEO_USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"


sealed interface SyncedVideoUiState {
    data object Loading : SyncedVideoUiState
    data class Ready(
        val bundle: com.aniket.melodify.app.data.music.SyncedVideoStreamBundle,
        val activeStream: YouTubeVideoStream,
        val selectedHeight: Int? = null,
        val adaptiveFailed: Boolean = false,
        val syncPoints: List<VideoSyncPoint> = emptyList(),
    ) : SyncedVideoUiState {
        val stream: YouTubeVideoStream get() = activeStream
        val isAuto: Boolean get() = selectedHeight == null || selectedHeight <= 0
        private val adaptiveUri: String?
            get() = bundle.adaptiveManifestUri.takeIf { isAuto && !adaptiveFailed }
        val usesAdaptive: Boolean get() = adaptiveUri != null
        val playbackUri: String get() = adaptiveUri ?: activeStream.url
        val playbackMimeType: String?
            get() = if (usesAdaptive) MimeTypes.APPLICATION_MPD else activeStream.mimeType?.takeIf { it.isNotBlank() }
        val currentQualityLabel: String
            get() = if (isAuto) "Auto" else activeStream.displayQuality
    }
    data class Error(val message: String, val noMatchingVideo: Boolean = false) : SyncedVideoUiState
}

sealed interface VideoPickerUiState {
    data object Hidden : VideoPickerUiState
    data object Loading : VideoPickerUiState
    data class Results(val candidates: List<VideoSearchCandidate>, val savedVideoId: String?) : VideoPickerUiState
    data class Error(val message: String) : VideoPickerUiState
}

@HiltViewModel
class SyncedVideoViewModel @Inject constructor(
    private val videoRepository: SyncedVideoRepository,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context,
) : ViewModel() {
    private val _uiState = MutableStateFlow<SyncedVideoUiState>(SyncedVideoUiState.Loading)
    val uiState: StateFlow<SyncedVideoUiState> = _uiState.asStateFlow()

    private val _isVideoActive = MutableStateFlow(false)
    val isVideoActive: StateFlow<Boolean> = _isVideoActive.asStateFlow()

    private val videoPrefs by lazy { appContext.getSharedPreferences(VIDEO_PREFS_NAME, android.content.Context.MODE_PRIVATE) }
    private val videoOverridePrefs by lazy {
        appContext.getSharedPreferences(VIDEO_OVERRIDE_PREFS_NAME, android.content.Context.MODE_PRIVATE)
    }
    private val _videoPickerState = MutableStateFlow<VideoPickerUiState>(VideoPickerUiState.Hidden)
    val videoPickerState: StateFlow<VideoPickerUiState> = _videoPickerState.asStateFlow()
    private var linkRefreshesLeft = 0
    private var refreshLinks: ((String?) -> Unit)? = null
    private var alignJob: Job? = null
    private var alignedVideoId: String? = null
    private var currentAudioVideoId: String? = null
    private data class VideoPickerRequest(
        val title: String,
        val artist: String,
        val audioVideoId: String?,
        val durationMs: Long?,
    )
    private var videoPickerRequest: VideoPickerRequest? = null
    private var videoSearchJob: Job? = null

    private var currentKey: String? = null
    private var requestedTrack: Triple<String, String, String?>? = null
    private val bitChordPlaybackDelegate = lazy { BitChordVideoPlayback(viewModelScope, this) }
    internal val bitChordPlayback by bitChordPlaybackDelegate

    internal fun isVideoForTrack(track: PlayableTrack): Boolean =
        requestedTrack == Triple(track.title, track.artist, track.videoId)

    @OptIn(UnstableApi::class)
    internal fun onPlaybackTrackChanged(track: PlayableTrack?) {
        if (track != null && isVideoForTrack(track)) return
        if (requestedTrack == null) return
        setVideoActive(false)
        loadJob?.cancel()
        alignJob?.cancel()
        requestedTrack = null
        currentKey = null
        refreshLinks = null
        alignedVideoId = null
        currentAudioVideoId = null
        _uiState.value = SyncedVideoUiState.Loading
        clearWarmVideo()
        if (_playerInitialized && player.currentMediaItem != null) {
            player.playWhenReady = false
            player.stop()
            player.clearMediaItems()
        }
    }

    internal fun stopBitChordPlayback() {
        if (bitChordPlaybackDelegate.isInitialized()) bitChordPlayback.stop()
    }
    private var loadJob: kotlinx.coroutines.Job? = null
    private var warmedVideoUri: String? = null
    private var autoStartupUri: String? = null
    private var autoStartupJob: Job? = null
    private var openedAwaitingLoad = false

    /** Shared HTTP factory for video streams – reused across cover and fullscreen players. */
    val httpFactory: OkHttpDataSource.Factory = OkHttpDataSource.Factory(videoMediaHttp(appContext))

    private var _playerInitialized = false

    /** Shared ExoPlayer surviving composition exits. Released only when ViewModel is cleared. */
    @OptIn(UnstableApi::class)
    val player: ExoPlayer by lazy {
        _playerInitialized = true
        val defaultDataSourceFactory = DefaultDataSource.Factory(appContext, httpFactory)
        val chunkedFactory = DataSource.Factory {
            ChunkedRangeDataSource(defaultDataSourceFactory.createDataSource(), chunkSize = 256 * 1024L)
        }
        adaptiveVideoPlayerBuilder(appContext, chunkedFactory)
            .setLoadControl(DefaultLoadControl.Builder()
                .setBufferDurationsMs(2_000, 8_000, 450, 1_000)
                .setTargetBufferBytes(8 * 1024 * 1024)
                .build())
            .build()
            .apply {
                volume = 0f
                videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                    .build()
                addListener(object : Player.Listener {
                    override fun onRenderedFirstFrame() {
                        onVisibleVideoFrame()
                    }
                })
            }
    }

    fun setVideoActive(active: Boolean) {
        openedAwaitingLoad = active
        _isVideoActive.value = active
        if (active) {
            warmedVideoUri = null
        } else {
            alignJob?.cancel()
            alignedVideoId = null
            autoStartupJob?.cancel()
            autoStartupJob = null
            stopBitChordPlayback()
        }
    }

    fun isVideoUnavailableFor(
        title: String,
        artist: String,
        videoId: String?,
        durationMs: Long?,
        state: SyncedVideoUiState,
    ): Boolean {
        // Runs on every FullPlayer recomposition; the key costs two Unicode
        // normalizations and a prefs read, so only build it when it can matter.
        if ((state as? SyncedVideoUiState.Error)?.noMatchingVideo != true) return false
        val selectedVideoId = savedVideoOverride(title, artist)
        return currentKey == videoRequestKey(title, artist, videoId, durationMs, selectedVideoId)
    }

    // Browsing Home should never start video work. This runs only for the selected song.
    @OptIn(UnstableApi::class)
    internal suspend fun preloadVideo(track: PlayableTrack, audio: MusicPlayer, bitChord: Boolean) {
        if (_isVideoActive.value || !canLoadVideoInBackground()) return
        if (!isVideoForTrack(track) || loadJob?.isActive != true && _uiState.value !is SyncedVideoUiState.Ready) {
            loadVideo(track.title, track.artist, track.videoId, track.durationMs)
        }
        val resolved = withTimeoutOrNull(12_000L) { uiState.first { it !is SyncedVideoUiState.Loading } }
            as? SyncedVideoUiState.Ready ?: return
        if (!canLoadVideoInBackground() || _isVideoActive.value || !isVideoForTrack(track) ||
            audio.state.value.current?.let(::lyricsTrackKey) != lyricsTrackKey(track) ||
            !audio.state.value.isPlaying || audio.state.value.isBuffering
        ) return

        if (bitChord) restoreBitChordVideoQuality(resolved.bundle)
        if (_isVideoActive.value || !isVideoForTrack(track) ||
            audio.state.value.current?.let(::lyricsTrackKey) != lyricsTrackKey(track)
        ) return
        val ready = _uiState.value as? SyncedVideoUiState.Ready ?: return
        val target = videoSyncPosition(audio.currentPositionMs(), ready.bundle.introOffsetMs, ready.syncPoints)
        // ExoPlayer buffers a bounded window. Keep its session until the selected track changes.
        if (!isVideoPrepared(ready)) {
            player.playWhenReady = false
            prepareVideo(ready, target.positionMs)
            warmedVideoUri = ready.playbackUri
        }
    }

    @OptIn(UnstableApi::class)
    internal fun isVideoPrepared(ready: SyncedVideoUiState.Ready): Boolean =
        player.currentMediaItem?.localConfiguration?.uri?.toString() == ready.playbackUri &&
            player.playbackState != Player.STATE_IDLE

    @OptIn(UnstableApi::class)
    internal fun prepareVideo(ready: SyncedVideoUiState.Ready, positionMs: Long) {
        val headers = ready.activeStream.requestHeaders
        httpFactory.setUserAgent(headers["User-Agent"] ?: SYNCED_VIDEO_USER_AGENT)
        httpFactory.setDefaultRequestProperties(headers)
        autoStartupJob?.cancel()
        autoStartupJob = null
        val startup = if (ready.usesAdaptive) startupVideoRendition(ready.bundle.availableStreams) else null
        autoStartupUri = ready.playbackUri.takeIf { startup != null }
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setMaxVideoSize(startup?.width ?: Int.MAX_VALUE, startup?.height ?: Int.MAX_VALUE)
            .build()

        val media = MediaItem.Builder().setUri(ready.playbackUri)
            .apply { ready.playbackMimeType?.let { setMimeType(it) } }
            .build()
        player.setMediaItem(media, positionMs)
        player.prepare()
    }

    private fun canLoadVideoInBackground(): Boolean =
        appContext.getSystemService(android.net.ConnectivityManager::class.java)
            ?.isActiveNetworkMetered == false &&
            appContext.getSystemService(android.os.PowerManager::class.java)?.isPowerSaveMode != true

    internal fun onPlaybackBackgrounded() {
        alignJob?.cancel()
        alignedVideoId = null
        clearWarmVideo()
    }

    @OptIn(UnstableApi::class)
    private fun clearWarmVideo() {
        val uri = warmedVideoUri ?: return
        warmedVideoUri = null
        if (!_isVideoActive.value && player.currentMediaItem?.localConfiguration?.uri?.toString() == uri) {
            player.stop()
            player.clearMediaItems()
        }
    }

    @OptIn(UnstableApi::class)
    private fun onVisibleVideoFrame() {
        if (!_isVideoActive.value) return
        val ready = _uiState.value as? SyncedVideoUiState.Ready ?: return
        val uri = player.currentMediaItem?.localConfiguration?.uri?.toString()
        if (uri != ready.playbackUri) return
        if (uri == autoStartupUri && autoStartupJob?.isActive != true) {
            autoStartupJob = viewModelScope.launch {
                // Uncap Auto only after it has a visible picture and time to build a buffer.
                delay(1_200L)
                if (_isVideoActive.value && autoStartupUri == uri &&
                    player.currentMediaItem?.localConfiguration?.uri?.toString() == uri
                ) {
                    autoStartupUri = null
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)
                        .build()
                }
            }
        }
        if (alignedVideoId == ready.bundle.videoId) return
        alignedVideoId = ready.bundle.videoId
        val audioVideoId = currentAudioVideoId
        alignJob?.cancel()
        alignJob = viewModelScope.launch {
            delay(1_800L)
            fun apply(points: List<VideoSyncPoint>) {
                points.firstOrNull()?.let { first ->
                    applyVideoAlignment(ready.bundle.videoId, audioVideoId, first.offsetMs, points)
                }
            }
            val points = videoRepository.measureContentAlignment(
                ready.bundle,
                audioVideoId,
                extended = canLoadVideoInBackground(),
                onInitialAlignment = { withContext(Dispatchers.Main.immediate) { apply(it) } },
            )
            apply(points)
        }
    }

    private fun applyVideoAlignment(
        videoId: String,
        audioVideoId: String?,
        offset: Long,
        points: List<VideoSyncPoint> = emptyList(),
    ) {
        val current = _uiState.value as? SyncedVideoUiState.Ready ?: return
        if (current.bundle.videoId == videoId && currentAudioVideoId == audioVideoId &&
            (points.isNotEmpty() || current.syncPoints.isEmpty()) &&
            (current.bundle.introOffsetMs != offset || current.syncPoints != points)
        ) {
            _uiState.value = current.copy(
                bundle = current.bundle.copy(introOffsetMs = offset),
                syncPoints = points,
            )
        }
    }

    internal fun loadSelectedTrackVideo(track: PlayableTrack) {
        if (isVideoForTrack(track) && (_uiState.value is SyncedVideoUiState.Ready || loadJob?.isActive == true)) {
            openedAwaitingLoad = false
            return
        }
        loadVideo(track.title, track.artist, track.videoId, track.durationMs)
    }

    fun loadVideo(title: String, artist: String, videoId: String?, durationMs: Long? = null) {
        requestedTrack = Triple(title, artist, videoId)
        val selectedVideoId = savedVideoOverride(title, artist)
        val key = videoRequestKey(title, artist, videoId, durationMs, selectedVideoId)
        // The video view only calls this once shown, so opening it on a new song also
        // changes the key. Only a track change under an already open video should close it.
        val justOpened = openedAwaitingLoad
        openedAwaitingLoad = false
        // A resolve can take several seconds; a second one would reload the player when it lands.
        if (currentKey == key && (_uiState.value is SyncedVideoUiState.Ready || loadJob?.isActive == true)) return
        loadJob?.cancel()
        alignJob?.cancel()
        alignedVideoId = null
        currentAudioVideoId = videoId

        if (currentKey != null && currentKey != key) {
            // Track changed – reset video toggle and stop player
            if (!justOpened) _isVideoActive.value = false
            clearWarmVideo()
            if (_playerInitialized) {
                player.stop()
                player.clearMediaItems()
            }
        }
        currentKey = key
        linkRefreshesLeft = MAX_LINK_REFRESHES_PER_SONG
        refreshLinks = { avoidClientName -> resolveStream(title, artist, videoId, durationMs, selectedVideoId, avoidClientName) }
        resolveStream(title, artist, videoId, durationMs, selectedVideoId, avoidClientName = null)
    }

    private fun videoRequestKey(
        title: String,
        artist: String,
        videoId: String?,
        durationMs: Long?,
        selectedVideoId: String?,
    ): String = "$title|$artist|$videoId|$durationMs|$selectedVideoId"

    private fun resolveStream(
        title: String,
        artist: String,
        videoId: String?,
        durationMs: Long?,
        selectedVideoId: String?,
        avoidClientName: String?,
    ) {
        loadJob = viewModelScope.launch {
            _uiState.value = SyncedVideoUiState.Loading
            videoRepository.resolveVideo(
                title,
                artist,
                videoId,
                expectedDurationMs = durationMs,
                avoidClientName = avoidClientName,
                selectedVideoId = selectedVideoId,
            )
                .onSuccess { resolved ->
                    ensureActive()
                    // resolveVideo already includes a saved offset. A network hint can arrive later.
                    _uiState.value = SyncedVideoUiState.Ready(
                        bundle = resolved,
                        activeStream = resolved.defaultStream,
                        selectedHeight = null,
                        syncPoints = videoRepository.savedSyncPoints(resolved, videoId),
                    )
                    if (videoId != resolved.videoId && resolved.introOffsetMs == 0L &&
                        videoRepository.savedOffsetMs(resolved, videoId) == null
                    ) {
                        val hint = videoRepository.fetchIntroOffsetMs(resolved.videoId)
                        ensureActive()
                        if (hint != null && videoRepository.savedOffsetMs(resolved, videoId) == null) {
                            applyVideoAlignment(resolved.videoId, videoId, hint)
                        }
                    }
                }
                .onFailure { error ->
                    ensureActive()
                    _uiState.value = SyncedVideoUiState.Error(
                        message = error.message ?: "Unable to resolve video stream",
                        noMatchingVideo = error.message?.startsWith("No verified music video found") == true,
                    )
                }
        }
    }

    suspend fun restoreBitChordVideoQuality(bundle: com.aniket.melodify.app.data.music.SyncedVideoStreamBundle) {
        val height = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            videoPrefs.getInt("bitchord_video_height", 0)
        }.takeIf { it > 0 }
        val ready = _uiState.value as? SyncedVideoUiState.Ready ?: return
        if (ready.bundle.videoId != bundle.videoId || ready.bundle.defaultStream.url != bundle.defaultStream.url ||
            ready.adaptiveFailed
        ) return
        if (height != null && height != ready.selectedHeight && bundle.availableStreams.any { it.height == height }) {
            selectQuality(height)
        }
    }

    fun holdBitChordVideoQuality(height: Int?) {
        videoPrefs.edit().putInt("bitchord_video_height", height ?: 0).apply()
        selectQuality(height)
    }

    fun selectQuality(height: Int?) {
        val current = _uiState.value as? SyncedVideoUiState.Ready ?: return
        val targetStream = if (height == null || height <= 0) {
            current.bundle.defaultStream
        } else {
            current.bundle.availableStreams.firstOrNull { (it.height ?: 0) == height }
                ?: current.bundle.availableStreams.minByOrNull { abs((it.height ?: 0) - height) }
                ?: current.bundle.defaultStream
        }
        _uiState.value = current.copy(
            activeStream = targetStream,
            selectedHeight = height,
        )
    }

    /** A chosen quality falls back to Auto; a failed Auto stream surfaces Retry instead of a black frame. */
    fun onVideoPlaybackError() {
        val ready = _uiState.value as? SyncedVideoUiState.Ready ?: return
        if (ready.selectedHeight != null) {
            selectQuality(null)
            return
        }
        videoRepository.invalidate(ready.bundle.videoId)
        if (_playerInitialized) {
            player.stop()
            player.clearMediaItems()
        }
        // Links can die mid-song, so get new ones. The sync loop and load effect resume at the audio's position.
        if (linkRefreshesLeft > 0) {
            linkRefreshesLeft--
            Log.w(TAG, "Refreshing video links after ${ready.bundle.clientName} failed ($linkRefreshesLeft refreshes left)")
            refreshLinks?.invoke(ready.bundle.clientName)
            return
        }
        if (ready.usesAdaptive) {
            // The default stream passed its probe, so try it before giving up.
            _uiState.value = ready.copy(adaptiveFailed = true)
            return
        }
        if (fallBackToLowerStream(ready)) return
        _uiState.value = SyncedVideoUiState.Error(appContext.getString(R.string.video_stream_unavailable))
    }

    /** New links can't help a decoder that refuses the track, so this skips straight to other streams. */
    fun onNoVideoTrackSelected(playingUri: String?) {
        val ready = _uiState.value as? SyncedVideoUiState.Ready ?: return
        if (playingUri != ready.playbackUri) return
        Log.w(TAG, "No decoder took ${ready.activeStream.height}p (${ready.activeStream.codec}), adaptive=${ready.usesAdaptive}")
        if (ready.usesAdaptive) {
            _uiState.value = ready.copy(adaptiveFailed = true)
            return
        }
        if (fallBackToLowerStream(ready)) return
        if (_playerInitialized) player.stop()
        _uiState.value = SyncedVideoUiState.Error(appContext.getString(R.string.video_stream_unavailable))
    }

    private fun fallBackToLowerStream(ready: SyncedVideoUiState.Ready): Boolean {
        val failed = ready.activeStream
        val remaining = ready.bundle.availableStreams.filter { it.url != failed.url }
        val failedHeight = failed.height ?: 0
        val next = remaining.filter { (it.height ?: 0) < failedHeight }.maxByOrNull { it.height ?: 0 }
            ?: remaining.firstOrNull()
            ?: return false
        Log.w(TAG, "Video stream ${failed.height}p (${failed.codec}) failed; trying ${next.height}p (${next.codec})")
        _uiState.value = ready.copy(
            bundle = ready.bundle.copy(
                availableStreams = remaining,
                defaultStream = if (ready.bundle.defaultStream.url == failed.url) next else ready.bundle.defaultStream,
            ),
            activeStream = next,
            selectedHeight = null,
            adaptiveFailed = true,
        )
        return true
    }

    fun retry(title: String, artist: String, videoId: String?, durationMs: Long? = null) {
        videoRepository.invalidate(videoId)
        currentKey = null
        loadVideo(title, artist, videoId, durationMs)
    }

    fun openVideoPicker(title: String, artist: String, videoId: String?, durationMs: Long?) {
        videoSearchJob?.cancel()
        val request = VideoPickerRequest(title, artist, videoId, durationMs)
        videoPickerRequest = request
        _videoPickerState.value = VideoPickerUiState.Loading
        videoSearchJob = viewModelScope.launch {
            val candidates = runCatching {
                videoRepository.searchVideoCandidates(title, artist, durationMs)
            }.getOrElse { error ->
                if (videoPickerRequest == request) {
                    _videoPickerState.value = VideoPickerUiState.Error(error.message ?: "Could not search videos")
                }
                return@launch
            }
            if (videoPickerRequest != request || _videoPickerState.value != VideoPickerUiState.Loading) return@launch
            _videoPickerState.value = VideoPickerUiState.Results(
                candidates = candidates,
                savedVideoId = savedVideoOverride(title, artist),
            )
        }
    }

    fun dismissVideoPicker() {
        videoSearchJob?.cancel()
        videoSearchJob = null
        _videoPickerState.value = VideoPickerUiState.Hidden
        videoPickerRequest = null
    }

    fun selectVideo(candidate: VideoSearchCandidate) {
        saveVideoOverride(candidate.videoId)
    }

    fun selectVideoUrl(input: String): Boolean {
        val videoId = extractYoutubeVideoId(input) ?: return false
        saveVideoOverride(videoId)
        return true
    }

    private fun saveVideoOverride(videoId: String) {
        val request = videoPickerRequest ?: return
        videoOverridePrefs.edit().putString(videoOverrideKey(request.title, request.artist), videoId).apply()
        dismissVideoPicker()
        currentKey = null
        loadVideo(request.title, request.artist, request.audioVideoId, request.durationMs)
    }

    fun clearVideoOverride() {
        val request = videoPickerRequest ?: return
        videoOverridePrefs.edit().remove(videoOverrideKey(request.title, request.artist)).apply()
        dismissVideoPicker()
        currentKey = null
        loadVideo(request.title, request.artist, request.audioVideoId, request.durationMs)
    }

    private fun savedVideoOverride(title: String, artist: String): String? =
        videoOverridePrefs.getString(videoOverrideKey(title, artist), null)

    private fun videoOverrideKey(title: String, artist: String): String =
        "${TextMatch.normalize(title)}|${TextMatch.normalize(artist)}"

    @OptIn(UnstableApi::class)
    override fun onCleared() {
        super.onCleared()
        stopBitChordPlayback()
        if (_playerInitialized) {
            player.release()
        }
    }
}
