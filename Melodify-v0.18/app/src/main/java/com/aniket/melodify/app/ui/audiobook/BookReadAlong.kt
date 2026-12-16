package com.aniket.melodify.app.ui.audiobook

import com.aniket.melodify.app.data.audiobook.SpeechCue
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.animation.animateContentSize
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pause
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aniket.melodify.app.data.audiobook.Audiobook
import com.aniket.melodify.app.data.audiobook.BookCursor
import com.aniket.melodify.app.data.audiobook.BookException
import com.aniket.melodify.app.data.audiobook.PdfReadPage
import com.aniket.melodify.app.data.audiobook.PreparedPage
import com.aniket.melodify.app.data.audiobook.pdfSentenceCue
import com.aniket.melodify.app.data.audiobook.markerProgress
import com.aniket.melodify.app.ui.theme.LiquidGlassPreset
import com.aniket.melodify.app.ui.theme.LocalLiquidGlass
import com.aniket.melodify.app.ui.theme.isLiquidGlassBackdropSupported
import com.aniket.melodify.app.ui.theme.liquidGlassChrome
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import com.aniket.melodify.app.data.lyrics.LyricLine
import com.aniket.melodify.app.ui.player.LyricsStyle
import com.aniket.melodify.app.ui.player.LyricsUiState
import com.aniket.melodify.app.ui.player.ModernLyricsPanel
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BookReadAlong(
    vm: AudiobooksViewModel,
    book: Audiobook,
    cursor: BookCursor,
    lyricsStyle: LyricsStyle,
    fontScale: Float,
    autoFollow: Boolean,
    originalByDefault: Boolean,
    pauseAutoHide: Boolean,
    theater: Boolean,
    onTheaterChange: (Boolean) -> Unit,
    onFontScaleChange: (Float) -> Unit,
    sharedTransport: Boolean = false,
    onControlsVisible: (Boolean) -> Unit,
    design: com.aniket.melodify.app.data.local.NowPlayingDesign,
    seekbarStyle: com.aniket.melodify.app.data.local.SeekbarStyle,
    wavySeekbar: Boolean,
) {
    val player = vm.playback.player
    val playerState by player.stateWithoutProgress.collectAsStateWithLifecycle()
    val playhead = player.progressState.collectAsStateWithLifecycle()
    val preparing by vm.playback.preparing.collectAsStateWithLifecycle()
    val error by vm.playback.error.collectAsStateWithLifecycle()
    val relink = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.relink(book, uri)
    }
    var viewed by rememberSaveable(book.id) { mutableIntStateOf(cursor.index) }
    var original by rememberSaveable(book.id) { mutableStateOf(originalByDefault) }
    var following by rememberSaveable(book.id) { mutableStateOf(autoFollow) }
    var retry by remember { mutableStateOf<(() -> Unit)?>(null) }
    var controls by remember { mutableStateOf(true) }
    val controlsCallback by rememberUpdatedState(onControlsVisible)
    LaunchedEffect(controls) { controlsCallback(controls) }
    var activity by remember { mutableIntStateOf(0) }
    val tabs = rememberSaveableStateHolder()
    val manualReadingScroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available != Offset.Zero) following = false
                return Offset.Zero
            }
        }
    }
    fun reveal() { controls = true; activity++ }
    val accessibilityActive = rememberReaderAccessibility()
    LaunchedEffect(autoFollow) { following = autoFollow }
    LaunchedEffect(theater, original, pauseAutoHide, activity, accessibilityActive) {
        controls = true
        if (!pauseAutoHide && !accessibilityActive) {
            delay(2_000)
            controls = false
        }
    }
    val pageKey = cursor.copy(index = viewed, passage = null, piece = 0)
    val pageState = produceState<Pair<BookCursor, PreparedPage?>?>(null, pageKey, playerState.isBuffering, preparing) {
        value = pageKey to vm.library.passageMetadata(book, pageKey)
    }
    val page = pageState.value?.takeIf { it.first == pageKey }?.second
    val sourceKey = book.fingerprint to viewed
    val sourceState = produceState<Pair<Pair<String?, Int>, List<String>?>?>(null, sourceKey, playerState.isBuffering, preparing, cursor) {
        value = sourceKey to vm.library.readPageSource(book, viewed)
    }
    val source = sourceState.value?.takeIf { it.first == sourceKey }?.second ?: page?.text.orEmpty()
    val currentPage = viewed == cursor.index
    val clipState = produceState<Pair<BookCursor, PreparedPage?>?>(null, cursor, playerState.isBuffering, preparing) {
        value = cursor to cursor.passage?.let { vm.library.passageMetadata(book, cursor) }
    }
    val clip = clipState.value?.takeIf { it.first == cursor }?.second
    val translation = cursor.language != book.language
    val timing = if (cursor.passage == null) page else clip
    var active by remember(book.id, cursor, timing, currentPage, preparing, playerState.isBuffering) { mutableIntStateOf(-1) }
    var cue by remember(book.id, cursor, timing, currentPage, preparing, playerState.isBuffering) { mutableStateOf<SpeechCue?>(null) }
    var exactSource by remember(book.id, cursor, timing, currentPage, preparing, playerState.isBuffering) { mutableStateOf(false) }
    LaunchedEffect(player, cursor, timing, currentPage, preparing, playerState.isBuffering) {
        if (!currentPage || preparing || playerState.isBuffering || timing?.timingsValid() != true) return@LaunchedEffect
        val narrated = timing.displayText(translation)
        player.progressState.collect { progress ->
            if (player.state.value.current != playerState.current) {
                active = -1
                cue = null
                exactSource = false
                return@collect
            }
            val paragraph = timing.paragraphAt(progress.positionMs)
            active = cursor.passage ?: paragraph
            val matched = timing.activeSourceSentence(paragraph, progress.positionMs)
            exactSource = matched != null
            cue = matched ?: narrated?.getOrNull(paragraph)?.takeUnless { translation || cursor.passage != null }?.let {
                timing.activeSentence(paragraph, progress.positionMs, it)
            }
        }
    }
    // The resolver may select the next queue entry while its WAV is still buffering.
    // Keep the last displayed page until that entry is actually ready to speak.
    LaunchedEffect(cursor.index, preparing, playerState.isBuffering) {
        if (!preparing && !playerState.isBuffering) {
            viewed = cursor.index
            following = autoFollow
        }
    }

    fun seek(paragraph: Int?) {
        val section = viewed
        val action = {
            vm.playback.play(book, chapter = section, paragraph = paragraph,
                language = cursor.language, voice = cursor.voice, preservePlayIntent = true)
        }
        retry = action
        action()
    }

    val pdfScroll = rememberScrollState()
    val pdfHorizontal = rememberScrollState()
    val clipText = clip?.displayText(translation)?.singleOrNull()
    val displayed = if (currentPage && cursor.passage != null) {
        List(source.size) { index ->
            if (index == cursor.passage) clipText.orEmpty() else if (translation) "" else source[index]
        }
    } else page?.displayText(translation)
    val timed = remember(timing, translation, currentPage, cursor, preparing) {
        val text = timing?.displayText(translation)
        if (timing != null && currentPage && !preparing && timing.timingsValid() && text != null) {
            val lines = timing.readerSegments(text).map { (start, end, line) ->
                LyricLine(timeMs = start, durationMs = (end - start).coerceAtLeast(0), text = line)
            }
            if (lines.isNotEmpty()) LyricsUiState.Success(lines = lines, isSynced = true,
                source = "PDF narration", trackKey = "${cursor.id}:$viewed:${cursor.passage}:${cursor.piece}") else null
        } else null
    }

    val glass = LocalLiquidGlass.current && isLiquidGlassBackdropSupported()
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Row(Modifier.liquidGlassChrome(MaterialTheme.shapes.large, enabled = glass,
                preset = LiquidGlassPreset.Header), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(selected = !original, onClick = { original = false; reveal() }, label = { Text("Text") })
                FilterChip(selected = original, onClick = { original = true; reveal() }, label = { Text("PDF") })
            }
            IconButton(onClick = { onTheaterChange(!theater); reveal() }) {
                Icon(if (theater) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowUp,
                    contentDescription = if (theater) "Exit Theater" else "Enter Theater")
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().nestedScroll(manualReadingScroll).pointerInput(book.id) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.changes.any { it.changedToDownIgnoreConsumed() || it.pressed }) reveal()
                }
            }
        }) {
            tabs.SaveableStateProvider(if (original) "original" else "text") {
                when {
                    original -> OriginalPage(vm, book, viewed, source,
                        displayed.orEmpty(), active, following, lyricsStyle,
                        sentence = cue, verifiedSource = exactSource, progressMs = { playhead.value.positionMs },
                        pdfScroll, pdfHorizontal, showZoom = controls, seek = ::seek,
                        findPdfAgain = { relink.launch(arrayOf("application/pdf")) })
                    timed != null -> CompositionLocalProvider(
                        com.aniket.melodify.app.ui.player.LocalReadAlongFollow provides following,
                            com.aniket.melodify.app.ui.player.LocalNarrationFocus provides true,
                    ) { ModernLyricsPanel(
                        state = playerState, player = player, lyricsState = timed,
                        lyricsStyle = lyricsStyle, lyricsFontScale = fontScale,
                        onLyricsFontScaleChange = onFontScaleChange,
                        isFullscreen = true, controlsAutoHideSeconds = 0,
                        controlsVisibleState = true,
                        bookReading = true,
                        modifier = Modifier.fillMaxSize(),
                    ) }
                    else -> Column(Modifier.align(Alignment.Center).padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(if (page != null && translation && displayed == null)
                            "This saved audio has no matching translated text. The original page is still available."
                            else "Read Along appears once this page’s narration has been prepared.")
                        if (!currentPage) Button(onClick = { seek(null) }) { Text("Go to this page") }
                    }
                }
            }
        }
        Column(Modifier.fillMaxWidth().animateContentSize().pointerInput(book.id, controls) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (controls && event.changes.any { it.pressed }) reveal()
                    }
                }
            }) {
                if (preparing || playerState.isBuffering) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(if (viewed != cursor.index) "Preparing next page…" else "Preparing page…", style = MaterialTheme.typography.labelMedium)
                }
                if (error != null) {
                    Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
                    retry?.let { TextButton(onClick = it) { Text("Retry") } }
                }
                if (controls && !sharedTransport) {
                    Text("Page ${viewed + 1} of ${book.pages}", style = MaterialTheme.typography.labelMedium)
                    com.aniket.melodify.app.ui.player.SeekBar(
                        progressState = player.progressState, isPlaying = playerState.isPlaying,
                        trackKey = "${cursor.id}:${cursor.index}:${cursor.passage}:${cursor.piece}",
                        seekbarStyle = seekbarStyle, wavyEnabled = wavySeekbar,
                        onSeek = player::seekTo, isTranslucent = glass,
                        fallbackDurationMs = playerState.durationMs,
                    )
                    com.aniket.melodify.app.ui.player.MainControls(
                        state = playerState, player = player, isTranslucent = glass, design = design,
                    )
                } else if (!sharedTransport) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = player::togglePlayPause) {
                            Icon(if (playerState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = if (playerState.isPlaying) "Pause narration" else "Play narration")
                        }
                        Box(Modifier.weight(1f)) {
                            com.aniket.melodify.app.ui.player.SeekBar(
                                progressState = player.progressState, isPlaying = playerState.isPlaying,
                                trackKey = "${cursor.id}:${cursor.index}:${cursor.passage}:${cursor.piece}",
                                seekbarStyle = seekbarStyle, wavyEnabled = false,
                                onSeek = player::seekTo, isTranslucent = glass,
                                fallbackDurationMs = playerState.durationMs,
                            )
                        }
                        IconButton(onClick = ::reveal) {
                            Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Expand playback controls")
                        }
                    }
                }
            }
    }
}

@Composable
private fun rememberReaderAccessibility(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(android.view.accessibility.AccessibilityManager::class.java) }
    var enabled by remember(manager) { mutableStateOf(manager?.isEnabled == true || manager?.isTouchExplorationEnabled == true) }
    DisposableEffect(manager) {
        val accessibility = android.view.accessibility.AccessibilityManager.AccessibilityStateChangeListener {
            enabled = it || manager?.isTouchExplorationEnabled == true
        }
        val touch = android.view.accessibility.AccessibilityManager.TouchExplorationStateChangeListener {
            enabled = it || manager?.isEnabled == true
        }
        manager?.addAccessibilityStateChangeListener(accessibility)
        manager?.addTouchExplorationStateChangeListener(touch)
        onDispose {
            manager?.removeAccessibilityStateChangeListener(accessibility)
            manager?.removeTouchExplorationStateChangeListener(touch)
        }
    }
    return enabled
}

@Composable
private fun OriginalPage(
    vm: AudiobooksViewModel,
    book: Audiobook,
    index: Int,
    source: List<String>,
    narrated: List<String>,
    active: Int,
    following: Boolean,
    lyricsStyle: LyricsStyle,
    sentence: SpeechCue?,
    verifiedSource: Boolean,
    progressMs: () -> Long,
    scroll: androidx.compose.foundation.ScrollState,
    horizontal: androidx.compose.foundation.ScrollState,
    showZoom: Boolean,
    seek: (Int) -> Unit,
    findPdfAgain: () -> Unit,
) {
    var zoom by rememberSaveable(book.id, index) { mutableFloatStateOf(1f) }
    val pageKey = Triple(book.document, index, source)
    val loaded by produceState<Triple<Triple<String?, Int, List<String>>, PdfReadPage?, String?>?>(null, pageKey) {
        value = try {
            Triple(pageKey, vm.library.originalPage(book, index, source), null)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { Triple(pageKey, null, (failure as? BookException)?.message ?: "This PDF page couldn’t open.") }
    }
    val result = loaded?.takeIf { it.first == pageKey }
    val ready = result?.second
    Column(Modifier.fillMaxSize()) {
        if (ready == null) {
            Text(result?.third ?: "Opening PDF page…", Modifier.padding(12.dp))
            if (result?.third?.contains("Find PDF again") == true) {
                TextButton(onClick = findPdfAgain) { Text("Find PDF again") }
            }
            return
        }
        if (showZoom) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(enabled = zoom > 1f, onClick = { zoom = (zoom - .5f).coerceAtLeast(1f) }) { Text("Zoom out") }
            TextButton(enabled = zoom < 2.5f, onClick = { zoom = (zoom + .5f).coerceAtMost(2.5f) }) { Text("Zoom in") }
        }
        val cue = remember(active, ready, narrated, sentence, source, verifiedSource) {
            pdfSentenceCue(active, sentence, source, ready.regions, ready.glyphs, narrated, verifiedSource)
        }
        val image = remember(ready) { ready.bitmap.asImageBitmap() }
        val highlight = MaterialTheme.colorScheme.primary
        val latestSeek by rememberUpdatedState(seek)
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val ratio = image.width.toFloat() / image.height
            val fittedWidth = minOf(maxWidth, maxHeight * ratio)
            val width = fittedWidth * zoom
            val height = width / ratio
            val density = androidx.compose.ui.platform.LocalDensity.current
            val imageHeightPx = with(density) { height.toPx() }
            val activeRects = cue.rects
            LaunchedEffect(following, index, active, ready, zoom, sentence?.start) {
                if (following && zoom > 1f && activeRects.isNotEmpty()) {
                    scroll.scrollTo((activeRects.first().top * imageHeightPx - 120).toInt().coerceIn(0, scroll.maxValue))
                }
            }
            Box(Modifier.fillMaxSize().pointerInput(book.id, index) {
                awaitEachGesture {
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.count { it.pressed } >= 2) {
                            zoom = (zoom * event.calculateZoom()).coerceIn(1f, 2.5f)
                            event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }.verticalScroll(scroll).horizontalScroll(horizontal),
                contentAlignment = Alignment.Center) {
                Box(Modifier.width(width).height(height).then(
                    if (ready.regions.isEmpty()) Modifier else Modifier.pointerInput(ready) {
                        detectTapGestures { point ->
                            val x = point.x / size.width
                            val y = point.y / size.height
                            val hit = ready.regions.indices.filter { i -> ready.regions[i].any { it.contains(x, y) } }
                            hit.singleOrNull()?.let(latestSeek)
                        }
                    },
                )) {
                    Image(image, "Original PDF page ${index + 1}", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                    if (activeRects.isNotEmpty()) {
                        PageHighlighter(activeRects, sentence.takeIf { cue.progressive }, progressMs,
                            lyricsStyle, highlight, Modifier.fillMaxSize())
                    }
                }
            }
        }
    }
}

/** Reveal a translucent marker behind the visible ink, using the audio playhead, not a timer. */
@Composable
private fun PageHighlighter(
    rects: List<com.aniket.melodify.app.data.audiobook.ReadRect>,
    sentence: SpeechCue?,
    positionMs: () -> Long,
    style: LyricsStyle,
    color: Color,
    modifier: Modifier,
) {
    val pulse = rememberPdfGlowPulse(style)
    val weights = remember(rects) { rects.map { it.right - it.left } }
    val total = remember(weights) { weights.sum() }
    Canvas(modifier.testTag("pdf-printed-marker")) {
        val fraction = sentence?.let { markerProgress(positionMs(), it.fromMs, it.untilMs) } ?: 1f
        var remaining = total * fraction
        rects.forEachIndexed { i, rect ->
            val painted = remaining.coerceIn(0f, weights[i])
            if (painted > 0f) drawRoundRect(
                color.copy(alpha = if (style == LyricsStyle.OLD) .27f else .20f + .10f * pulse.value),
                topLeft = Offset(rect.left * size.width, rect.top * size.height),
                size = Size(painted * size.width, (rect.bottom - rect.top) * size.height),
                cornerRadius = CornerRadius(2.dp.toPx()),
            )
            remaining -= weights[i]
        }
    }
}

@Composable
private fun rememberPdfGlowPulse(style: LyricsStyle): State<Float> {
    val context = LocalContext.current
    val reducedMotion = remember(context) {
        android.provider.Settings.Global.getFloat(context.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
    val active = com.aniket.melodify.app.ui.common.LocalAmbientAnimationsActive.current
    return if (!reducedMotion && active && style != LyricsStyle.OLD) {
        rememberInfiniteTransition(label = "pdf-reading-halo").animateFloat(
            initialValue = .45f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(if (style == LyricsStyle.FLOW) 1100 else 760), RepeatMode.Reverse),
            label = "pdf-glyph-intensity",
        )
    } else rememberUpdatedState(.82f)
}
