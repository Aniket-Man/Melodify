package com.aniket.melodify.app.ui.player

import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import com.aniket.melodify.app.data.video.VideoSyncPosition
import com.aniket.melodify.app.data.video.videoSyncPosition
import com.aniket.melodify.app.playback.MusicPlayer
import com.aniket.melodify.app.playback.PlayableTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.abs

internal val LocalSharedSyncedVideo = staticCompositionLocalOf<SyncedVideoViewModel?> { null }
internal val LocalPlayerVideoCardVisible = compositionLocalOf { true }

internal enum class BitChordVideoPlacement { MINI, CARD, FULLSCREEN }

private data class VideoAudioClock(
    val track: PlayableTrack?,
    val playing: Boolean,
    val speed: Float,
)

private data class VideoSyncInput(
    val state: SyncedVideoUiState,
    val active: Boolean,
    val clock: VideoAudioClock,
    val seekEpoch: Long,
)

/** Audio owns the timeline across both Now Playing output paths. */
@OptIn(UnstableApi::class)
internal suspend fun runSyncedVideoClock(
    viewModel: SyncedVideoViewModel,
    audio: MusicPlayer,
    hasOutput: () -> Boolean = { true },
    beforePlayback: suspend (SyncedVideoUiState.Ready) -> Unit = {},
    onStream: (uri: String, preparing: Boolean) -> Unit = { _, _ -> },
) {
    val video = viewModel.player
    var lastSeekEpoch = audio.videoSyncSeek.value
    var lastTarget: VideoSyncPosition? = null
    var observedUri: String? = null
    var lastBufferedSeekAt = 0L
    val clock = audio.stateWithoutProgress.map {
        VideoAudioClock(it.current, it.isPlaying && !it.isBuffering, it.speed)
    }.distinctUntilChanged()

    fun playbackSpeed(speed: Float) {
        val safeSpeed = speed.coerceIn(0.1f, 4f)
        if (abs(video.playbackParameters.speed - safeSpeed) > 0.005f) {
            video.playbackParameters = PlaybackParameters(safeSpeed)
        }
    }

    combine(viewModel.uiState, viewModel.isVideoActive, clock, audio.videoSyncSeek, ::VideoSyncInput)
        .collectLatest { input ->
            val ready = input.state as? SyncedVideoUiState.Ready
            val (track, playing, speed) = input.clock
            if (!input.active || ready == null || track == null || !viewModel.isVideoForTrack(track)) {
                video.playWhenReady = false
                observedUri = null
                lastTarget = null
                return@collectLatest
            }
            beforePlayback(ready)
            if (viewModel.uiState.value != ready) return@collectLatest

            fun targetPosition() = videoSyncPosition(
                audio.currentPositionMs(), ready.bundle.introOffsetMs, ready.syncPoints,
            )

            val target = targetPosition()
            val explicitSeek = lastSeekEpoch != input.seekEpoch
            lastSeekEpoch = input.seekEpoch
            val firstUse = observedUri != ready.playbackUri
            observedUri = ready.playbackUri
            val alignmentChanged = lastTarget?.offsetMs?.let { abs(it - target.offsetMs) > 150L } == true
            val enteredGap = lastTarget?.canAdvance == true && !target.canAdvance
            val reused = viewModel.isVideoPrepared(ready)
            onStream(ready.playbackUri, !reused)
            val drift = abs(video.currentPosition - target.positionMs)
            if (!reused) {
                viewModel.prepareVideo(ready, target.positionMs)
            } else if (explicitSeek || (firstUse || alignmentChanged || enteredGap) && drift > 120L) {
                video.seekTo(target.positionMs)
            }
            lastTarget = target
            playbackSpeed(speed)
            video.playWhenReady = playing && target.canAdvance
            if (!playing) return@collectLatest

            while (true) {
                delay(if (video.playbackState == Player.STATE_READY) 200L else 80L)
                if (!hasOutput() || video.playbackState != Player.STATE_READY) continue
                val next = targetPosition()
                val previous = lastTarget
                lastTarget = next
                val difference = video.currentPosition - next.positionMs
                val newSection = previous != null && abs(previous.offsetMs - next.offsetMs) > 150L
                val holdingAtCut = previous?.canAdvance == true && !next.canAdvance
                if ((newSection || holdingAtCut) && abs(difference) > 120L) {
                    video.seekTo(next.positionMs)
                    playbackSpeed(speed)
                    video.playWhenReady = next.canAdvance
                    continue
                }
                if (!next.canAdvance) {
                    video.playWhenReady = false
                    continue
                }
                val now = SystemClock.elapsedRealtime()
                // Network stalls can leave the audio beyond the loaded video. Seeking
                // there after every stall repeats the buffering that caused the drift.
                if (difference < -450L && next.positionMs + 400L <= video.bufferedPosition &&
                    now - lastBufferedSeekAt > 1_500L
                ) {
                    video.seekTo(next.positionMs)
                    lastBufferedSeekAt = now
                    playbackSpeed(speed)
                } else {
                    val correction = if (abs(difference) <= 80L) 0f else (difference / 2_500f).coerceIn(-0.15f, 0.12f)
                    playbackSpeed(speed * (1f - correction))
                }
                // Let the audio close a large lead without seeking behind the video buffer.
                val aheadTolerance = if (video.playWhenReady) 650L else 180L
                video.playWhenReady = difference < aheadTolerance
            }
        }
}

internal data class BitChordVideoFrame(
    val rendered: Boolean = false,
    val buffering: Boolean = false,
    val size: VideoSize = VideoSize.UNKNOWN,
)

@OptIn(UnstableApi::class)
internal class BitChordVideoPlayback(
    private val scope: CoroutineScope,
    private val viewModel: SyncedVideoViewModel,
) : Player.Listener {
    private val player get() = viewModel.player
    private val surfaces = linkedMapOf<VideoTexture, BitChordVideoPlacement>()
    private var output: VideoTexture? = null
    private var syncJob: Job? = null
    private var listening = false
    private var detachJob: Job? = null
    private var clearJob: Job? = null
    private var pausedFrameJob: Job? = null
    private var loadedUri: String? = null
    private var qualitySource: Pair<String, String>? = null

    fun attach(view: VideoTexture, placement: BitChordVideoPlacement, audio: MusicPlayer) {
        if (surfaces.put(view, placement) == placement) return
        selectOutput(audio)
    }

    fun detach(view: VideoTexture, audio: MusicPlayer) {
        if (surfaces.remove(view) == null) return
        selectOutput(audio)
    }

    private fun selectOutput(audio: MusicPlayer) {
        val next = surfaces.entries.maxByOrNull { it.value }?.key
        if (next === output) return
        val previous = output
        output = next
        pausedFrameJob?.cancel()
        // Keep the viewport's last frame during the Compose collapse / rotation.
        // An outgoing view can only detach its own texture.
        if (next == null) {
            previous?.surface?.let(player::clearVideoSurface)
            detachJob = scope.launch {
                delay(180L)
                syncJob?.cancel()
                syncJob = null
                player.playWhenReady = false
            }
            clearJob = scope.launch {
                delay(4_000L)
                stop()
            }
            return
        }

        detachJob?.cancel()
        clearJob?.cancel()
        next.frame.value = BitChordVideoFrame(size = player.videoSize)
        player.setVideoSurface(next.surface)
        if (player.playbackState == Player.STATE_READY && !player.playWhenReady) {
            // Some decoders wait for another sample when handed a new surface while paused.
            pausedFrameJob = scope.launch {
                delay(350L)
                if (output === next && !next.frame.value.rendered && !player.playWhenReady &&
                    player.playbackState == Player.STATE_READY
                ) {
                    player.seekTo(player.currentPosition)
                }
            }
        }
        if (syncJob != null) return

        if (!listening) {
            player.addListener(this)
            listening = true
        }
        syncJob = scope.launch {
            runSyncedVideoClock(
                viewModel = viewModel,
                audio = audio,
                hasOutput = { output != null },
                beforePlayback = { ready ->
                    val source = ready.bundle.videoId to ready.bundle.defaultStream.url
                    if (qualitySource != source) {
                        viewModel.restoreBitChordVideoQuality(ready.bundle)
                        qualitySource = source
                    }
                },
                onStream = { uri, preparing ->
                    loadedUri = uri
                    if (preparing) updateFrame { it.copy(rendered = false, buffering = true) }
                },
            )
        }
    }

    fun stop() {
        if (!listening && surfaces.isEmpty()) return
        detachJob?.cancel()
        clearJob?.cancel()
        pausedFrameJob?.cancel()
        syncJob?.cancel()
        syncJob = null
        surfaces.clear()
        output?.surface?.let(player::clearVideoSurface)
        output = null
        player.removeListener(this)
        listening = false
        if (loadedUri != null && loadedUri == player.currentMediaItem?.localConfiguration?.uri?.toString()) {
            player.playWhenReady = false
            player.stop()
            player.clearMediaItems()
        }
        loadedUri = null
    }

    private fun updateFrame(update: (BitChordVideoFrame) -> BitChordVideoFrame) {
        output?.frame?.let { it.value = update(it.value) }
    }

    override fun onVideoSizeChanged(videoSize: VideoSize) = updateFrame { it.copy(size = videoSize) }

    override fun onPlaybackStateChanged(playbackState: Int) = updateFrame {
        it.copy(buffering = playbackState == Player.STATE_BUFFERING)
    }

    override fun onPlayerError(error: PlaybackException) {
        if (!viewModel.isVideoActive.value || (output == null && detachJob?.isActive != true)) return
        Log.w("SyncedVideo", "Video player error: ${error.message}", error)
        viewModel.onVideoPlaybackError()
    }

    override fun onTracksChanged(tracks: Tracks) {
        if (viewModel.isVideoActive.value && output != null && !tracks.isEmpty &&
            !tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)
        ) {
            viewModel.onNoVideoTrackSelected(player.currentMediaItem?.localConfiguration?.uri?.toString())
        }
    }
}

internal class VideoTexture(
    context: Context,
    val frame: MutableState<BitChordVideoFrame>,
    private val playback: BitChordVideoPlayback,
    private val audio: MusicPlayer,
    private val placement: BitChordVideoPlacement,
) : TextureView(context), TextureView.SurfaceTextureListener {
    var cropToFill = placement == BitChordVideoPlacement.MINI
    var surface: Surface? = null
        private set

    init {
        isOpaque = false
        surfaceTextureListener = this
    }

    fun showVideo(show: Boolean) {
        eligible = show
        updateOutput()
    }

    private var eligible = false

    private fun updateOutput() {
        if (eligible && surface != null) playback.attach(this, placement, audio)
        else playback.detach(this, audio)
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        surface = Surface(texture)
        fitVideo()
        updateOutput()
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        fitVideo()
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
        val current = frame.value
        if (!current.rendered) frame.value = current.copy(rendered = true)
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        playback.detach(this, audio)
        surface?.release()
        surface = null
        return true
    }

    fun fitVideo() {
        if (width == 0 || height == 0) return
        val videoAspect = videoAspectRatio(frame.value.size)
        val scale = if (videoAspect == null) 1f else videoAspect / (width.toFloat() / height)
        val scaleX = if (cropToFill) maxOf(1f, scale) else minOf(1f, scale)
        val scaleY = if (cropToFill) maxOf(1f, 1f / scale) else minOf(1f, 1f / scale)
        setTransform(Matrix().apply { setScale(scaleX, scaleY, width / 2f, height / 2f) })
    }
}

@Composable
internal fun BitChordVideoSurface(
    viewModel: SyncedVideoViewModel,
    audio: MusicPlayer,
    track: PlayableTrack,
    placement: BitChordVideoPlacement,
    modifier: Modifier = Modifier,
    cropToFill: Boolean = placement == BitChordVideoPlacement.MINI,
    onFrame: (BitChordVideoFrame) -> Unit = {},
) {
    val foreground = rememberIsForeground()
    val visible = foreground && (placement != BitChordVideoPlacement.CARD || LocalPlayerVideoCardVisible.current)
    val playback = viewModel.bitChordPlayback
    val frame = remember { mutableStateOf(BitChordVideoFrame()) }
    val currentFrame = frame.value
    val show = visible && viewModel.isVideoActive.value && viewModel.isVideoForTrack(track)
    AndroidView(
        modifier = modifier,
        factory = { VideoTexture(it, frame, playback, audio, placement) },
        update = {
            it.cropToFill = cropToFill
            it.showVideo(show)
            it.fitVideo()
        },
        onRelease = { it.showVideo(false) },
    )
    SideEffect { onFrame(currentFrame) }
}

@Composable
internal fun BitChordMiniVideo(
    viewModel: SyncedVideoViewModel,
    audio: MusicPlayer,
    track: PlayableTrack,
) {
    val active by viewModel.isVideoActive.collectAsStateWithLifecycle()
    if (!active) return
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    if (state is SyncedVideoUiState.Ready && viewModel.isVideoForTrack(track)) {
        BitChordVideoSurface(viewModel, audio, track, BitChordVideoPlacement.MINI, Modifier.fillMaxSize())
    }
}
