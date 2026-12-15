package com.aniket.melodify.app.ui.player

/*
 * Adapted from BitChord (GPL-3.0), sharedUi/src/jvmSharedMain/kotlin/
 * com/music/bitchord/ui/player/{NowPlayingScreen,PlayerControls,ThinSlider}.kt.
 * Portrait control stack, scrubber, transport, volume row, and animated queue
 * capsule use those Compose layouts; Melodify supplies track state and actions.
 */
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AllInclusive
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import com.aniket.melodify.app.R
import com.aniket.melodify.app.playback.MusicPlayer
import com.aniket.melodify.app.data.local.SeekbarStyle
import com.aniket.melodify.app.playback.MusicPlayerState
import com.aniket.melodify.app.playback.PlaybackProgressState
import kotlinx.coroutines.flow.StateFlow

private val ScrubberLabelLift = 9.dp

@Composable
internal fun MelodifyReferenceControls(
    state: MusicPlayerState,
    progressState: StateFlow<PlaybackProgressState>,
    player: MusicPlayer,
    activeTab: FullPlayerTab,
    accent: Color,
    onTabChange: (FullPlayerTab) -> Unit,
    onAudioControls: () -> Unit,
    autoplaySimilarEnabled: Boolean,
    onToggleAutoplay: () -> Unit,
    onOpenQuality: () -> Unit,
    seekbarStyle: SeekbarStyle,
    wavySeekbarEnabled: Boolean,
    modifier: Modifier = Modifier,
    miniLyrics: @Composable () -> Unit = {},
) {
    val track = state.current ?: return
    val foreground = LocalPlayerForeground.current
    var showOutput by remember { mutableStateOf(false) }
    var showTimer by remember { mutableStateOf(false) }

    // NowPlayingScreen portrait footer, shared by the artwork, lyrics, and queue panes.
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        miniLyrics()
        val seekTo: (Long) -> Unit = { target ->
            val active = player.state.value.current
            if (active != null && lyricsTrackKey(active) == lyricsTrackKey(track)) player.seekTo(target)
        }
        if (seekbarStyle == SeekbarStyle.DEFAULT && !wavySeekbarEnabled) {
            BitChordPlayerScrubber(
                progressState = progressState,
                trackKey = lyricsTrackKey(track),
                fallbackDurationMs = track.durationMs ?: state.durationMs,
                onSeek = seekTo,
                accent = accent,
            )
        } else {
            SeekBar(
                progressState = progressState,
                isPlaying = state.isPlaying,
                trackKey = lyricsTrackKey(track),
                onSeek = seekTo,
                seekbarStyle = seekbarStyle,
                wavyEnabled = wavySeekbarEnabled,
                fallbackDurationMs = track.durationMs ?: state.durationMs,
                isTranslucent = true,
                primaryColor = accent,
                secondaryColor = accent,
                tertiaryColor = accent,
                telemetry = state.deckBlendTelemetry,
            )
        }
        BitChordAudioLabel(state, onOpenQuality)
        Spacer(Modifier.height(8.dp))
        BitChordTransportRow(state, player)
        Spacer(Modifier.height(12.dp))
        BitChordVolumeRow(value = { state.appVolume }, onValueChange = player::setAppVolume)
        Spacer(Modifier.height(6.dp))
        BitChordPlayerActionRow(
            lyricsOpen = activeTab == FullPlayerTab.LYRICS,
            isBook = state.current?.mediaType == com.aniket.melodify.app.playback.MediaType.AUDIOBOOK_SECTION,
            queueOpen = activeTab == FullPlayerTab.QUEUE,
            shuffleEnabled = state.shuffleEnabled,
            repeatMode = state.repeatMode,
            autoplayEnabled = autoplaySimilarEnabled,
            onToggleLyrics = { onTabChange(if (activeTab == FullPlayerTab.LYRICS) FullPlayerTab.NOW_PLAYING else FullPlayerTab.LYRICS) },
            onToggleQueue = { onTabChange(if (activeTab == FullPlayerTab.QUEUE) FullPlayerTab.NOW_PLAYING else FullPlayerTab.QUEUE) },
            onToggleShuffle = player::toggleShuffle,
            onCycleRepeat = player::cycleRepeatMode,
            onToggleAutoplay = onToggleAutoplay,
            onOpenOutput = { showOutput = true },
        )
        TextButton(onClick = { showOutput = true }) {
            Text(
                if (state.isCasting) "Casting" else "This device",
                style = MaterialTheme.typography.labelSmall,
                color = foreground.copy(alpha = 0.70f),
            )
        }
    }
    if (showOutput) {
        AlertDialog(
            onDismissRequest = { showOutput = false },
            title = { Text("Audio output") },
            text = {
                Column {
                    Text(if (state.isCasting) "Casting" else "Playing on this device")
                    PlayerCastMenuRow(player)
                    TextButton(onClick = { showOutput = false; onAudioControls() }) { Text("Audio settings") }
                    TextButton(onClick = { showOutput = false; showTimer = true }) { Text("Sleep timer") }
                }
            },
            confirmButton = { TextButton(onClick = { showOutput = false }) { Text(stringResource(R.string.common_close)) } },
        )
    }
    if (showTimer) {
        AlertDialog(
            onDismissRequest = { showTimer = false },
            title = { Text("Sleep timer") },
            text = {
                Column {
                    listOf(15, 30, 45, 60, 0).forEach { minutes ->
                        TextButton(onClick = { player.setSleepTimerMinutes(minutes); showTimer = false }) {
                            Text(if (minutes == 0) "Turn off" else "$minutes minutes")
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showTimer = false }) { Text(stringResource(R.string.common_close)) } },
        )
    }
}

@Composable
private fun BitChordAudioLabel(state: MusicPlayerState, onOpenQuality: () -> Unit) {
    val label = playbackAudioLabel(state) ?: return
    Text(
        text = label,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenQuality)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.labelSmall,
        color = LocalPlayerForeground.current.copy(alpha = 0.80f),
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

/** BitChord places the elapsed time and duration below the track. */
@Composable
internal fun BitChordPlayerScrubber(
    progressState: StateFlow<PlaybackProgressState>,
    trackKey: String,
    fallbackDurationMs: Long,
    onSeek: (Long) -> Unit,
    accent: Color,
) {
    val sample = progressState.collectAsStateWithLifecycle()
    val durationMs by remember(sample, fallbackDurationMs) {
        derivedStateOf { sample.value.durationMs.takeIf { it > 0L } ?: fallbackDurationMs }
    }
    var scrubbing by remember(trackKey) { mutableStateOf(false) }
    var selected by remember(trackKey) { mutableFloatStateOf(0f) }
    // BitChord separates the rapidly changing playhead from the rest of the player.
    // The fraction is consumed by Canvas, while the labels only observe whole seconds.
    val shown: () -> Float = remember(sample, trackKey, durationMs) {
        { if (scrubbing) selected else scrubFillFraction(sample.value.positionMs, durationMs) }
    }
    val shownSeconds by remember(sample, trackKey, durationMs) {
        derivedStateOf {
            scrubClock(if (scrubbing) scrubSeekMs(selected, durationMs) else sample.value.positionMs, durationMs).elapsedSeconds
        }
    }
    Column(Modifier.fillMaxWidth()) {
        BitChordThinSlider(
            value = shown,
            onValueChange = { scrubbing = true; selected = it },
            onValueChangeFinished = { if (scrubbing && durationMs > 0) onSeek(scrubSeekMs(selected, durationMs)); scrubbing = false },
            onCancel = { scrubbing = false },
            description = "Playback position",
            gestureKey = trackKey,
            enabled = durationMs > 0,
            activeColor = accent,
        )
        val timeColor = LocalPlayerForeground.current.copy(alpha = 0.70f)
        Row(
            modifier = Modifier.fillMaxWidth().offset(y = -ScrubberLabelLift),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(formatTime(shownSeconds * 1000), style = MaterialTheme.typography.labelMedium, color = timeColor)
            Text(if (durationMs > 0L) formatTime(durationMs) else "--:--",
                style = MaterialTheme.typography.labelMedium, color = timeColor)
        }
    }
}

/** PlayerControls.kt/TransportRow: equal three-button geometry and in-place loading state. */
@Composable
internal fun BitChordTransportRow(state: MusicPlayerState, player: MusicPlayer) {
    val playSize = 58.dp
    val playTouch = 76.dp
    val skipSize = 44.dp
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val inlineSeek = maxWidth >= 296.dp
        Column {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround, verticalAlignment = Alignment.CenterVertically) {
                BitChordGlyph(Icons.Rounded.SkipPrevious, stringResource(R.string.hybrid_previous), skipSize, 60.dp, player::previous)
                if (inlineSeek) TenSecondSeekButton(state, player, forward = false)
                if (state.isBuffering) {
                    Box(Modifier.size(playTouch), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = LocalPlayerForeground.current, strokeWidth = 3.dp, modifier = Modifier.size(30.dp))
                    }
                } else {
                    BitChordGlyph(
                        if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        stringResource(if (state.isPlaying) R.string.wave_widget_pause else R.string.wave_widget_play),
                        playSize, playTouch, player::togglePlayPause,
                    )
                }
                if (inlineSeek) TenSecondSeekButton(state, player, forward = true)
                BitChordGlyph(Icons.Rounded.SkipNext, stringResource(R.string.hybrid_next), skipSize, 60.dp, player::next)
            }
            if (!inlineSeek) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    TenSecondSeekButton(state, player, forward = false)
                    TenSecondSeekButton(state, player, forward = true)
                }
            }
        }
    }
}

/** PlayerControls.kt/VolumeRow: the source's two speaker glyphs around its weighted ThinSlider. */
@Composable
private fun BitChordVolumeRow(value: () -> Float, onValueChange: (Float) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.AutoMirrored.Rounded.VolumeDown, null, tint = LocalPlayerForeground.current.copy(alpha = 0.70f), modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        BitChordThinSlider(value, onValueChange, {}, "App volume", modifier = Modifier.weight(1f), idleHeight = 6.dp, activeHeight = 10.dp)
        Spacer(Modifier.width(10.dp))
        Icon(Icons.AutoMirrored.Rounded.VolumeUp, null, tint = LocalPlayerForeground.current.copy(alpha = 0.70f), modifier = Modifier.size(20.dp))
    }
}

/** PlayerControls.kt/PlayerActionRow: fixed edge buttons, animated centre capsule. */
@Composable
private fun BitChordPlayerActionRow(
    lyricsOpen: Boolean,
    isBook: Boolean,
    queueOpen: Boolean,
    shuffleEnabled: Boolean,
    repeatMode: Int,
    autoplayEnabled: Boolean,
    onToggleLyrics: () -> Unit,
    onToggleQueue: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onToggleAutoplay: () -> Unit,
    onOpenOutput: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.align(Alignment.CenterStart)) {
            BitChordGlyph(Icons.Rounded.FormatQuote, if (isBook) "Read Along" else stringResource(R.string.player_lyrics), 22.dp, 48.dp, onToggleLyrics, lyricsOpen)
        }
        AnimatedContent(
            targetState = queueOpen,
            transitionSpec = {
                (fadeIn(tween(180, delayMillis = 140)) togetherWith fadeOut(tween(140)))
                    .using(SizeTransform(clip = false) { _, _ -> tween(220) })
            },
            label = "playerBottomPill",
        ) { showQueueModes ->
            if (showQueueModes && !isBook) {
                Row(
                    modifier = Modifier.background(Color.White.copy(alpha = 0.15f), RoundedCornerShape(50)),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BitChordGlyph(Icons.Rounded.Shuffle, stringResource(if (shuffleEnabled) R.string.player_shuffle_on else R.string.player_shuffle_off),
                        20.dp, 48.dp, onToggleShuffle, shuffleEnabled)
                    VerticalDivider(Modifier.height(16.dp), color = Color.White.copy(alpha = 0.16f))
                    BitChordGlyph(if (repeatMode == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                        stringResource(when (repeatMode) { Player.REPEAT_MODE_ONE -> R.string.player_repeat_one; Player.REPEAT_MODE_ALL -> R.string.player_repeat_all; else -> R.string.player_repeat_off }),
                        20.dp, 48.dp, onCycleRepeat, repeatMode != Player.REPEAT_MODE_OFF)
                    VerticalDivider(Modifier.height(16.dp), color = Color.White.copy(alpha = 0.16f))
                    BitChordGlyph(Icons.Rounded.AllInclusive, if (autoplayEnabled) "Turn autoplay off" else "Turn autoplay on",
                        20.dp, 48.dp, onToggleAutoplay, autoplayEnabled)
                }
            } else {
                BitChordGlyph(Icons.AutoMirrored.Rounded.VolumeUp, "Audio output and options", 22.dp, 48.dp, onOpenOutput)
            }
        }
        Box(Modifier.align(Alignment.CenterEnd)) {
            BitChordGlyph(Icons.Rounded.QueueMusic, stringResource(R.string.hybrid_up_next), 22.dp, 48.dp, onToggleQueue, queueOpen)
        }
    }
}

@Composable
private fun BitChordGlyph(icon: ImageVector, label: String, size: Dp, touch: Dp, onClick: () -> Unit, active: Boolean = false) {
    IconButton(onClick = hapticClick(action = onClick), modifier = Modifier.size(touch).semantics { selected = active }) {
        Icon(icon, label, tint = LocalPlayerForeground.current.copy(alpha = if (active || size > 22.dp) 1f else 0.80f),
            modifier = if (active) Modifier.size(size + 10.dp).background(Color.White.copy(alpha = 0.20f), RoundedCornerShape(8.dp)).padding(5.dp)
            else Modifier.size(size))
    }
}

/** ThinSlider.kt: one pointer loop for both taps and drags, animated thumb-free capsule. */
@Composable
private fun BitChordThinSlider(
    value: () -> Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    description: String,
    modifier: Modifier = Modifier,
    onCancel: () -> Unit = {},
    gestureKey: Any = Unit,
    enabled: Boolean = true,
    idleHeight: Dp = 6.dp,
    activeHeight: Dp = 10.dp,
    activeColor: Color = LocalPlayerForeground.current.copy(alpha = 0.92f),
    inactiveColor: Color = LocalPlayerForeground.current.copy(alpha = 0.26f),
) {
    var dragging by remember(gestureKey) { mutableStateOf(false) }
    val change by rememberUpdatedState(onValueChange)
    val finish by rememberUpdatedState(onValueChangeFinished)
    val cancel by rememberUpdatedState(onCancel)
    val height = animateDpAsState(
        targetValue = if (dragging) activeHeight else idleHeight,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "sliderHeight",
    )
    val spokenProgress by remember(value, gestureKey) {
        derivedStateOf { scrubAccessibilityFraction(value()) }
    }
    Box(
        modifier = modifier.fillMaxWidth().height(activeHeight + 22.dp)
            .semantics {
                contentDescription = description
                progressBarRangeInfo = ProgressBarRangeInfo(spokenProgress, 0f..1f)
                if (enabled) setProgress {
                    change(it.coerceIn(0f, 1f))
                    finish()
                    true
                }
            }
            .pointerInput(gestureKey, enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = true)
                    if (size.width <= 0) return@awaitEachGesture
                    dragging = true
                    change((down.position.x / size.width).coerceIn(0f, 1f))
                    down.consume()
                    var completed = false
                    try {
                        while (true) {
                            val pointer = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (!pointer.pressed) {
                                pointer.consume()
                                completed = true
                                break
                            }
                            if (pointer.positionChanged()) {
                                change((pointer.position.x / size.width).coerceIn(0f, 1f))
                                pointer.consume()
                            }
                        }
                    } finally {
                        dragging = false
                        if (completed) finish() else cancel()
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.matchParentSize()) {
            // Neither the thickness spring nor the playhead forces a layout pass.
            val bar = height.value.toPx().coerceAtMost(size.height)
            val top = Offset(0f, (size.height - bar) / 2f)
            val radius = CornerRadius(bar / 2f)
            drawRoundRect(color = inactiveColor, topLeft = top, size = Size(size.width, bar), cornerRadius = radius)
            val filled = size.width * value().coerceIn(0f, 1f)
            if (filled > 0f) {
                drawRoundRect(color = activeColor, topLeft = top,
                    size = Size(filled.coerceAtLeast(bar).coerceAtMost(size.width), bar),
                    cornerRadius = radius)
            }
        }
    }
}
