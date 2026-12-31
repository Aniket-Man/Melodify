package com.aniket.melodify.app.ui.player

import android.content.Context
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.SurfaceTexture
import android.os.Build
import android.util.Log
import android.view.TextureView
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.Tracks
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.aniket.melodify.app.data.canvas.CANVAS_UA
import com.aniket.melodify.app.data.canvas.CanvasArtwork
import com.aniket.melodify.app.data.canvas.CanvasSource
import com.aniket.melodify.app.data.canvas.CanvasCache
import com.aniket.melodify.app.data.canvas.LoopVideoSettings
import com.aniket.melodify.app.data.canvas.LoopFramingPlan
import com.aniket.melodify.app.data.canvas.LoopEngineMode
import com.aniket.melodify.app.data.canvas.LoopFramingMode
import com.aniket.melodify.app.data.canvas.LoopVideoFallback
import com.aniket.melodify.app.data.canvas.LoopFocus
import com.aniket.melodify.app.data.canvas.LoopSceneAnalyzer
import com.aniket.melodify.app.data.canvas.calculateLoopTransform
import java.io.File
import kotlinx.coroutines.delay
import java.util.Locale

private const val LOG_TAG = "CanvasArtworkPlayer"
private const val SURFACE_REPAINT_WAIT_MS = 700L
private const val FADE_IN_DURATION_MS = 320

internal val LocalCanvasPlaybackFailure = staticCompositionLocalOf<(CanvasArtwork) -> Unit> { {} }

enum class CanvasContentMode {
    CROP,
    FIT_PORTRAIT,
    /** Preserve the entire video regardless of orientation. */
    FIT_CENTER,
}

@OptIn(UnstableApi::class)
@Composable
fun CanvasArtworkPlayer(
    canvas: CanvasArtwork,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    contentMode: CanvasContentMode = CanvasContentMode.CROP,
    alignPortraitTop: Boolean = false,
    onAspectRatioChanged: (Float) -> Unit = {},
    portraitRevealBounds: IntSize = IntSize.Zero,
    presentationAlpha: () -> Float = { 1f },
    onRenderedChanged: (Boolean) -> Unit = {},
    onCoverChanged: (Float) -> Unit = {},
    bottomFade: Float = 0f,
    bottomFadeEndPx: Float? = null,
    pausedForTransition: Boolean = false,
    loopSettings: LoopVideoSettings? = null,
    loopPlan: LoopFramingPlan? = null,
) {
    val appContext = LocalContext.current

    // The retained player and TextureView callbacks must keep the same state delegates across songs.
    var activeUrl by remember { mutableStateOf(canvas.url) }
    var frameRendered by remember { mutableStateOf(false) }
    var videoAspect by remember { mutableFloatStateOf(0f) }
    var sourceSize by remember { mutableStateOf(IntSize.Zero) }
    var containerBounds by remember { mutableStateOf(IntSize.Zero) }
    var videoSurfaceView by remember { mutableStateOf<TextureView?>(null) }
    var frameCounter by remember { mutableIntStateOf(0) }
    var surfaceEpoch by remember { mutableIntStateOf(0) }

    val latestCanvas by rememberUpdatedState(canvas)
    val latestMode by rememberUpdatedState(contentMode)
    val latestPinTop by rememberUpdatedState(alignPortraitTop)
    val latestLoopSettings by rememberUpdatedState(loopSettings)
    val latestLoopPlan by rememberUpdatedState(loopPlan)
    val latestPresentationAlpha by rememberUpdatedState(presentationAlpha)
    val notifyAspect by rememberUpdatedState(onAspectRatioChanged)
    val notifyRendered by rememberUpdatedState(onRenderedChanged)
    val notifyCover by rememberUpdatedState(onCoverChanged)
    val notifyFailure by rememberUpdatedState(LocalCanvasPlaybackFailure.current)

    val exoPlayer = remember { buildCanvasExoPlayer(appContext) }
    fun applyFraming(view: TextureView): Boolean {
        val settings = latestLoopSettings
        if (settings == null) { view.clipBounds = null; return view.updateScaleMatrix(videoAspect, latestMode, latestPinTop) }
        val plan = latestLoopPlan.takeIf { activeUrl == latestCanvas.url }
        val position = exoPlayer.currentPosition
        val w = view.width.toFloat()
        val h = view.height.toFloat()
        val content = plan?.content ?: com.aniket.melodify.app.data.canvas.LoopRegion()
        val transform = plan?.transformAt(position,w,h,videoAspect,settings,
            sourceSize.width.toFloat(),sourceSize.height.toFloat())
            ?: calculateLoopTransform(w,h,videoAspect,settings)
            ?: return false
        view.setTransform(Matrix().apply {
            setScale(transform.scaleX, transform.scaleY)
            postTranslate(transform.translateX, transform.translateY)
        })
        // Clip embedded bars when the user explicitly requests original-fit composition.
        val left = (view.width*transform.scaleX*content.left+transform.translateX).toInt().coerceIn(0,view.width)
        val top = (view.height*transform.scaleY*content.top+transform.translateY).toInt().coerceIn(0,view.height)
        val right = kotlin.math.ceil(view.width*transform.scaleX*content.right+transform.translateX).toInt().coerceIn(left,view.width)
        val bottom = kotlin.math.ceil(view.height*transform.scaleY*content.bottom+transform.translateY).toInt().coerceIn(top,view.height)
        (view.parent as? MaskContainerView)?.extendEdges(view, activeUrl,
            settings.framing == LoopFramingMode.SMART && (right-left < view.width-1 || bottom-top < view.height-1))
        view.clipBounds = if (left==0 && top==0 && right==view.width && bottom==view.height) null
            else android.graphics.Rect(left,top,right,bottom)
        return true
    }

    LaunchedEffect(loopSettings?.quality, loopSettings?.sourceQualityBoost) {
        loopSettings?.let {
            val cap = if (it.sourceQualityBoost) 2160 else it.quality
            val longSide = (cap * 16f / 9f).toInt() + 16
            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_VIDEO).setMaxVideoSize(longSide, longSide).build()
            selectLoopRendition(exoPlayer, exoPlayer.currentTracks, cap)
        }
    }

    val motionSource = LocalCanvasMotionSource.current
    val currentCanvasLoaded = activeUrl == canvas.url || activeUrl == canvas.fallbackUrl
    DisposableEffect(motionSource, videoSurfaceView, frameRendered, currentCanvasLoaded) {
        val surface = videoSurfaceView?.takeIf { frameRendered && currentCanvasLoaded }
        if (surface != null) motionSource?.surface = surface
        onDispose {
            if (motionSource != null && motionSource.surface === surface) motionSource.surface = null
        }
    }

    DisposableEffect(exoPlayer) {
        val playbackListener = object : Player.Listener {
            override fun onVideoSizeChanged(size: VideoSize) {
                sourceSize = if (size.unappliedRotationDegrees % 180 != 0) IntSize(size.height,size.width)
                    else IntSize(size.width,size.height)
                val effectiveWidth = size.width * size.pixelWidthHeightRatio
                val ratio = if (effectiveWidth.isFinite() && effectiveWidth > 0f && size.height > 0) {
                    if (size.unappliedRotationDegrees % 180 != 0) size.height / effectiveWidth else effectiveWidth / size.height
                } else {
                    0f
                }
                if (ratio != videoAspect) {
                    frameRendered = false
                }
                videoAspect = ratio
                notifyAspect(ratio)
                videoSurfaceView?.let { applyFraming(it) }
            }

            override fun onTracksChanged(tracks: Tracks) {
                latestLoopSettings?.let { selectLoopRendition(exoPlayer, tracks, if (it.sourceQualityBoost) 2160 else it.quality) }
            }

            override fun onPlayerError(error: PlaybackException) {
                val backupUrl = latestCanvas.fallbackUrl
                if (backupUrl != null && backupUrl != activeUrl) {
                    Log.d(LOG_TAG, "Primary canvas error, falling back to: $backupUrl")
                    activeUrl = backupUrl
                } else {
                    Log.w(LOG_TAG, "Canvas playback error: ${error.message}")
                    frameRendered = false
                    notifyFailure(latestCanvas)
                }
            }
        }
        exoPlayer.addListener(playbackListener)
        onDispose {
            exoPlayer.removeListener(playbackListener)
            exoPlayer.release()
        }
    }

    LaunchedEffect(canvas) {
        activeUrl = canvas.url
    }

    LaunchedEffect(activeUrl) {
        frameRendered = false
        videoAspect = 0f
        notifyAspect(0f)

        val mediaBuilder = MediaItem.Builder().setUri(activeUrl)
        detectMimeType(activeUrl)?.let { mime -> mediaBuilder.setMimeType(mime) }
        exoPlayer.setMediaItem(mediaBuilder.build())
        exoPlayer.prepare()
    }

    // Paused music or the shade over the player: stop decoding the Canvas video too.
    val shouldPlay = isPlaying && rememberPlayerWindowActive() && !pausedForTransition
    LaunchedEffect(shouldPlay) {
        exoPlayer.playWhenReady = shouldPlay
    }

    LaunchedEffect(surfaceEpoch) {
        if (surfaceEpoch == 0) return@LaunchedEffect
        frameRendered = false
        val snapshotTick = frameCounter
        if (exoPlayer.playbackState != Player.STATE_IDLE) {
            exoPlayer.seekTo(exoPlayer.currentPosition)
        }
        delay(SURFACE_REPAINT_WAIT_MS)
        if (frameCounter == snapshotTick) {
            frameRendered = false
        }
    }

    LaunchedEffect(frameRendered) {
        notifyRendered(frameRendered)
    }

    val revealAlpha by animateFloatAsState(
        targetValue = if (frameRendered) 1f else 0f,
        animationSpec = tween(durationMillis = FADE_IN_DURATION_MS),
        label = "canvasAlpha",
    )

    LaunchedEffect(Unit) {
        snapshotFlow { revealAlpha * latestPresentationAlpha() }
            .collect { effectiveAlpha -> notifyCover(effectiveAlpha) }
    }

    DisposableEffect(Unit) {
        onDispose {
            notifyRendered(false)
            notifyCover(0f)
            notifyAspect(0f)
        }
    }

    AndroidView(
        modifier = modifier.onSizeChanged { newSize -> containerBounds = newSize },
        factory = { viewCtx ->
            val surfaceView = TextureView(viewCtx)
            surfaceView.layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            surfaceView.isOpaque = false
            surfaceView.alpha = 0f
            exoPlayer.setVideoTextureView(surfaceView)

            val overlay = LoopSeamOverlay(viewCtx)
            val wrappedListener = surfaceView.surfaceTextureListener
            surfaceView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                private var awaitingNewSurface = false

                override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                    wrappedListener?.onSurfaceTextureAvailable(surface, width, height)
                    if (awaitingNewSurface) {
                        awaitingNewSurface = false
                        surfaceEpoch++
                    }
                }

                override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                    wrappedListener?.onSurfaceTextureSizeChanged(surface, width, height)
                    if (latestMode == CanvasContentMode.FIT_PORTRAIT && videoAspect in 0f..1f) {
                        frameRendered = false
                    }
                }

                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                    awaitingNewSurface = true
                    overlay.clear()
                    frameRendered = false
                    return wrappedListener?.onSurfaceTextureDestroyed(surface) ?: true
                }

                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
                    wrappedListener?.onSurfaceTextureUpdated(surface)
                    if (frameRendered) {
                        val config = latestLoopSettings
                        overlay.frame(surfaceView, exoPlayer.currentPosition, exoPlayer.duration, activeUrl,
                            config?.seamless == true && latestCanvas.source == CanvasSource.OFFICIAL_MV &&
                                activeUrl == latestCanvas.url && activeUrl.startsWith("file:"))
                        if (latestLoopPlan != null && config?.framing == LoopFramingMode.SMART && config.trackSubject) {
                            videoSurfaceView?.let { applyFraming(it) }
                        }
                        return
                    }

                    val matrixApplied = videoSurfaceView?.let { applyFraming(it) } == true
                    val isPortraitFit = latestMode == CanvasContentMode.FIT_PORTRAIT &&
                        videoAspect > 0f && videoAspect < 1f
                    val view = videoSurfaceView
                    // The actual surface can differ from the requested reveal bounds
                    // (e.g. fractional dp rounding or inset changes). Its fitted matrix
                    // is already based on the real size; never hide decoded frames forever.
                    val boundsMatched = !isPortraitFit ||
                        (view != null && view.width > 0 && view.height > 0)

                    if (matrixApplied && boundsMatched) {
                        frameRendered = true
                        frameCounter++
                    }
                }
            }

            surfaceView.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ -> applyFraming(view as TextureView) }
            videoSurfaceView = surfaceView
            MaskContainerView(viewCtx).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                addView(surfaceView)
                addView(overlay, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
        },
        update = { container ->
            val surfaceView = container.getChildAt(0) as TextureView
            videoSurfaceView = surfaceView
            surfaceView.alpha = if (videoAspect <= 0f) {
                0f
            } else {
                revealAlpha * presentationAlpha()
            }
            (container.getChildAt(1) as? LoopSeamOverlay)?.let { overlay ->
                overlay.alpha = surfaceView.alpha
                overlay.synchronizeSource(activeUrl, frameRendered && latestLoopSettings?.seamless == true)
            }
            applyFraming(surfaceView)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                surfaceView.applyApi31BottomFade(bottomFade, containerBounds, bottomFadeEndPx)
            } else {
                container.fadeRatio = bottomFade
                container.fadeLimitPx = bottomFadeEndPx
            }
        },
    )
}

@OptIn(UnstableApi::class)
private fun buildCanvasExoPlayer(context: Context): ExoPlayer {
    val httpSource = DefaultHttpDataSource.Factory()
        .setUserAgent(CANVAS_UA)
        .setAllowCrossProtocolRedirects(true)
    // Local generated files are already cached; wrap only HTTP to avoid copying them again.
    val cachedSource = DefaultDataSource.Factory(context, CanvasCache.dataSourceFactory(context, httpSource))

    val player = ExoPlayer.Builder(context)
        .setMediaSourceFactory(DefaultMediaSourceFactory(cachedSource))
        .build()

    player.volume = 0f
    player.repeatMode = Player.REPEAT_MODE_ONE
    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
        .setForceHighestSupportedBitrate(true)
        .setMaxVideoSize(2048, 2048)
        .build()
    return player
}

/** Choose the best supported rendition within the short-side cap. A fixed provider
 * clip has no alternative rendition; keep it native rather than claiming an upscale. */
@OptIn(UnstableApi::class)
private fun selectLoopRendition(player: ExoPlayer, tracks: Tracks, quality: Int) {
    val longSide = (quality * 16f / 9f).toInt() + 16
    val candidates = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }.flatMap { group ->
        (0 until group.length).filter { i ->
            val f = group.getTrackFormat(i)
            group.isTrackSupported(i) && minOf(f.width, f.height) in 1..quality && maxOf(f.width, f.height) <= longSide
        }.map { i -> group to i }
    }
    val selected = candidates.maxWithOrNull(compareBy<Pair<Tracks.Group, Int>> {
        val f = it.first.getTrackFormat(it.second)
        minOf(f.width, f.height)
    }.thenBy { it.first.getTrackFormat(it.second).bitrate }) ?: return
    val override = TrackSelectionOverride(selected.first.mediaTrackGroup, selected.second)
    if (player.trackSelectionParameters.overrides[selected.first.mediaTrackGroup] != override) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setOverrideForType(override).build()
    }
}

private fun TextureView.updateScaleMatrix(
    clipAspect: Float,
    mode: CanvasContentMode,
    pinPortraitTop: Boolean,
): Boolean {
    if (width <= 0 || height <= 0 || !clipAspect.isFinite() || clipAspect <= 0f) {
        setTransform(Matrix())
        return false
    }

    val containerAspect = width.toFloat() / height.toFloat()
    val anchorX = width / 2f
    val anchorY = if (pinPortraitTop && clipAspect < 1f) 0f else height / 2f
    val fitInside = mode == CanvasContentMode.FIT_CENTER ||
        (mode == CanvasContentMode.FIT_PORTRAIT && clipAspect < 1f)
    val scaleHorizontal = if (fitInside) clipAspect <= containerAspect else clipAspect > containerAspect

    val transform = Matrix()
    if (scaleHorizontal) {
        transform.setScale(clipAspect / containerAspect, 1f, anchorX, anchorY)
    } else {
        transform.setScale(1f, containerAspect / clipAspect, anchorX, anchorY)
    }
    setTransform(transform)
    return true
}

@RequiresApi(Build.VERSION_CODES.S)
private fun TextureView.applyApi31BottomFade(
    ratio: Float,
    bounds: IntSize,
    limitPx: Float?,
) {
    val endY = limitPx?.coerceIn(0f, bounds.height.toFloat()) ?: bounds.height.toFloat()
    if (ratio <= 0.001f || endY <= 0f) {
        setRenderEffect(null)
        return
    }
    val shader = buildFadeGradient(endY, ratio.coerceAtMost(1f))
    try {
        val effect = RenderEffect.createBlendModeEffect(
            RenderEffect.createOffsetEffect(0f, 0f),
            RenderEffect.createShaderEffect(shader),
            BlendMode.DST_IN,
        )
        setRenderEffect(effect)
    } catch (_: Throwable) {
    }
}

private class MaskContainerView(context: Context) : FrameLayout(context) {
    private var stamp = 0L
    private var source: String? = null
    private val tiny by lazy { android.graphics.Bitmap.createBitmap(12,12,android.graphics.Bitmap.Config.ARGB_8888) }
    private val soft by lazy { android.graphics.drawable.BitmapDrawable(resources,tiny).apply { setFilterBitmap(true) } }
    fun extendEdges(view: TextureView,url: String?,enabled: Boolean) {
        if (!enabled || source != url) {
            background = null
            source = url
            stamp = 0L
        }
        if (!enabled || !view.isAvailable) return
        val now = android.os.SystemClock.uptimeMillis()
        if (now-stamp >= 160L) {
            stamp = now
            // Low-pass the decoded texture, without another video decoder.
            if (runCatching { view.getBitmap(tiny) }.getOrNull() != null) {
                background = soft
                invalidate()
            }
        }
        background?.alpha = (view.alpha*155).toInt().coerceIn(0,155)
    }
    var fadeRatio: Float = 0f
        set(value) {
            val normalized = value.coerceIn(0f, 1f)
            if (normalized == field) return
            field = normalized
            cachedShader = null
            invalidate()
        }

    var fadeLimitPx: Float? = null
        set(value) {
            if (value == field) return
            field = value
            cachedShader = null
            invalidate()
        }

    private val alphaMaskPaint = Paint().apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
    private var cachedShader: LinearGradient? = null
    private var shaderForHeight = 0

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cachedShader = null
    }

    override fun dispatchDraw(canvas: Canvas) {
        val ratio = fadeRatio
        val endY = fadeLimitPx?.coerceIn(0f, height.toFloat()) ?: height.toFloat()
        if (ratio <= 0.001f || endY <= 0f) {
            super.dispatchDraw(canvas)
            return
        }

        var shader = cachedShader
        if (shader == null || shaderForHeight != height) {
            shader = buildFadeGradient(endY, ratio)
            cachedShader = shader
            shaderForHeight = height
        }
        alphaMaskPaint.shader = shader

        val saveId = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
        super.dispatchDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), alphaMaskPaint)
        canvas.restoreToCount(saveId)
    }
}

private fun buildFadeGradient(endY: Float, ratio: Float): LinearGradient =
    LinearGradient(
        0f,
        endY * (1f - ratio),
        0f,
        endY,
        Color.BLACK,
        Color.TRANSPARENT,
        Shader.TileMode.CLAMP,
    )

private fun detectMimeType(url: String): String? {
    val cleanPath = url.substringBefore('?').lowercase(Locale.ROOT)
    return when {
        cleanPath.endsWith(".m3u8") -> MimeTypes.APPLICATION_M3U8
        cleanPath.endsWith(".mp4") -> MimeTypes.VIDEO_MP4
        else -> null
    }
}

/**
 * Decode only after the locally available framing analysis is ready; remote
 * curated loops have no offline samples and retain their native composition.
 */
@Composable
internal fun SongLoopBackground(
    canvas: CanvasArtwork,
    isPlaying: Boolean,
    presentationAlpha: () -> Float,
    pausedForTransition: Boolean,
    modifier: Modifier = Modifier,
    onCoverage: (Float) -> Unit = {},
    settings: LoopVideoSettings = LoopVideoSettings(),
) {
    val failure = LocalCanvasPlaybackFailure.current
    val context = LocalContext.current.applicationContext
    val file = remember(canvas.url) {
        runCatching { android.net.Uri.parse(canvas.url).takeIf { it.scheme == "file" }?.path?.let(::File) }
            .getOrNull()
    }
    var coverage by remember(canvas.url) { mutableFloatStateOf(0f) }
    var plan by remember(canvas.url, settings.engine) { mutableStateOf<LoopFramingPlan?>(null) }
    var analyzed by remember(canvas.url, settings.engine) { mutableStateOf(file == null) }
    val analyze = file != null
    LaunchedEffect(canvas.url, analyze, settings.engine) {
        if (analyze && !analyzed) {
            plan = LoopSceneAnalyzer.analyze(file, context = context, useAi = settings.engine != LoopEngineMode.CLASSIC,
                usePose = settings.engine == LoopEngineMode.ADVANCED,
                reusePublishedFraming = canvas.source == CanvasSource.OFFICIAL_MV)
            analyzed = true
        }
    }
    val rejected = analyze && analyzed && settings.framing == LoopFramingMode.SMART && plan?.usable == false && settings.fallback != LoopVideoFallback.FIT
    LaunchedEffect(rejected) {
        if (rejected) failure(canvas)
    }
    if (rejected || (analyze && !analyzed)) return
    val config = if (analyze && settings.framing == LoopFramingMode.SMART && plan?.usable == false && settings.fallback == LoopVideoFallback.FIT) {
        settings.copy(framing = LoopFramingMode.ORIGINAL)
    } else settings
    androidx.compose.foundation.layout.Box(modifier.onSizeChanged { LoopSceneAnalyzer.reportViewport(it.width,it.height) }) {
        // The underlay is deliberately opaque at full coverage even in Original mode;
        // a fitted clip must not expose a second moving video in its margins.
        androidx.compose.foundation.layout.Box(
            Modifier.fillMaxSize().graphicsLayer { alpha = coverage }
                .background(androidx.compose.ui.graphics.Color.Black),
        )
        CanvasArtworkPlayer(
            canvas = canvas,
            isPlaying = isPlaying,
            contentMode = CanvasContentMode.CROP,
            presentationAlpha = presentationAlpha,
            onCoverChanged = { coverage = it; onCoverage(it) },
            pausedForTransition = pausedForTransition,
            modifier = Modifier.fillMaxSize(),
            loopSettings = config,
            loopPlan = plan,
        )
        val darkness = settings.darkness
        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().graphicsLayer { alpha = coverage }.background(
            androidx.compose.ui.graphics.Brush.verticalGradient(
                0f to androidx.compose.ui.graphics.Color.Black.copy(alpha = darkness * .55f),
                .23f to androidx.compose.ui.graphics.Color.Transparent,
                .50f to androidx.compose.ui.graphics.Color.Black.copy(alpha = darkness * .20f),
                .78f to androidx.compose.ui.graphics.Color.Black.copy(alpha = (darkness * 1.30f).coerceAtMost(.95f)),
                1f to androidx.compose.ui.graphics.Color.Black.copy(alpha = (darkness * 1.65f).coerceAtMost(.98f)),
            ),
        ))
        if (canvas.source == CanvasSource.OFFICIAL_MV && coverage > .85f) {
            var show by remember(canvas.url) { mutableStateOf(true) }
            LaunchedEffect(canvas.url) { kotlinx.coroutines.delay(4500L); show = false }
            val count = remember(canvas.url) {
                Regex("-merged([2-6])-").find(file?.name.orEmpty())?.groupValues?.get(1)
            }
            var studio by remember(canvas.url) { mutableStateOf(false) }
            if (studio && file != null) LoopStudio(file) { studio=false }
            if (!studio) androidx.compose.material3.Text(
                text = if (show) (count?.let { "$it clips merged" } ?: "Single clip") + " · Loop Studio" else "Loop Studio",
                color = androidx.compose.ui.graphics.Color.White,
                modifier = Modifier.align(androidx.compose.ui.Alignment.TopCenter)
                    .padding(top = 96.dp).background(androidx.compose.ui.graphics.Color.Black.copy(alpha=.65f),
                        androidx.compose.foundation.shape.RoundedCornerShape(16.dp)).clickable(enabled=file!=null) { studio=true }
                    .padding(horizontal=12.dp,vertical=7.dp)
            )
        }
    }
}

