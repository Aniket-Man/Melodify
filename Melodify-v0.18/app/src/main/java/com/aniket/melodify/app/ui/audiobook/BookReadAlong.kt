package com.aniket.melodify.app.ui.audiobook

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import com.aniket.melodify.app.data.audiobook.SpeechCue
import com.aniket.melodify.app.data.audiobook.TimingPrecision
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.DragInteraction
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aniket.melodify.app.data.audiobook.Audiobook
import com.aniket.melodify.app.data.audiobook.BookCursor
import com.aniket.melodify.app.data.audiobook.BookException
import com.aniket.melodify.app.data.audiobook.PdfReadPage
import com.aniket.melodify.app.data.audiobook.PreparedPage
import com.aniket.melodify.app.data.audiobook.pdfGlowCue
import com.aniket.melodify.app.ui.theme.LiquidGlassPreset
import com.aniket.melodify.app.ui.theme.LocalLiquidGlass
import com.aniket.melodify.app.ui.theme.isLiquidGlassBackdropSupported
import com.aniket.melodify.app.ui.theme.liquidGlassChrome
import com.aniket.melodify.app.ui.theme.liquidGlassSource
import com.aniket.melodify.app.ui.theme.rememberLayerBackdrop
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.aniket.melodify.app.data.lyrics.LyricLine
import com.aniket.melodify.app.ui.player.LyricsStyle
import com.aniket.melodify.app.ui.player.LyricsUiState
import com.aniket.melodify.app.ui.player.ModernLyricsPanel
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    onOptions: () -> Unit,
    onFontScaleChange: (Float) -> Unit,
    dismiss: () -> Unit,
) {
    val player = vm.playback.player
    val playerState by player.stateWithoutProgress.collectAsStateWithLifecycle()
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
        if (theater && !pauseAutoHide && !accessibilityActive) {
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
    LaunchedEffect(player, cursor, timing, currentPage, preparing, playerState.isBuffering) {
        if (!currentPage || preparing || playerState.isBuffering || timing?.timingsValid() != true) return@LaunchedEffect
        val narrated = timing.displayText(translation)
        player.progressState.collect { progress ->
            if (player.state.value.current != playerState.current) {
                active = -1
                cue = null
                return@collect
            }
            val paragraph = timing.paragraphAt(progress.positionMs)
            active = cursor.passage ?: paragraph
            cue = narrated?.getOrNull(paragraph)?.let {
                timing.activeCue(paragraph, progress.positionMs, it, progress.durationMs)
            }
        }
    }
    LaunchedEffect(cursor.index, following) {
        if (following) viewed = cursor.index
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
    LaunchedEffect(pdfScroll, pdfHorizontal) {
        kotlinx.coroutines.coroutineScope {
            launch { pdfScroll.interactionSource.interactions.collect { if (it is DragInteraction.Start) following = false } }
            launch { pdfHorizontal.interactionSource.interactions.collect { if (it is DragInteraction.Start) following = false } }
        }
    }
    val clipText = clip?.displayText(translation)?.singleOrNull()
    val displayed = if (currentPage && cursor.passage != null) {
        List(source.size) { index ->
            if (index == cursor.passage) clipText.orEmpty() else if (translation) "" else source[index]
        }
    } else page?.displayText(translation)
    val timed = remember(page, displayed, currentPage, cursor.id, viewed) {
        if (cursor.passage == null && page != null && displayed != null && page.timingsValid() && currentPage && !preparing) {
            LyricsUiState.Success(
                lines = displayed.mapIndexed { i, line -> LyricLine(
                    timeMs = page.startsMs[i],
                    durationMs = page.startsMs.getOrNull(i + 1)?.let { it - page.startsMs[i] } ?: 0,
                    text = line,
                ) },
                isSynced = true, source = "PDF narration", trackKey = "${cursor.id}:$viewed",
            )
        } else null
    }

    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val palette = MaterialTheme.colorScheme
        val glass = LocalLiquidGlass.current && isLiquidGlassBackdropSupported()
        val backdrop = rememberLayerBackdrop { drawRect(palette.surface); drawContent() }
        Surface(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().liquidGlassSource(backdrop.takeIf { glass })) {
                    Box(Modifier.fillMaxWidth().height(115.dp).background(palette.secondaryContainer.copy(alpha = if (glass) .35f else 0f)))
                }
                Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
                    FlowRow(Modifier.fillMaxWidth().liquidGlassChrome(MaterialTheme.shapes.large, enabled = glass,
                        preset = LiquidGlassPreset.Header, backdrop = backdrop),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.Center) {
                        TextButton(onClick = dismiss) { Text("Close Read Along") }
                        FilterChip(selected = !original, onClick = { original = false; reveal() }, label = { Text("Text") })
                        FilterChip(selected = original, onClick = { original = true; reveal() }, label = { Text("Original PDF") })
                        if (controls) {
                            TextButton(onClick = { onTheaterChange(!theater); reveal() }) {
                                Text(if (theater) "Exit Theater" else "Theater")
                            }
                            IconButton(onClick = onOptions) { Icon(Icons.Rounded.MoreVert, "Audiobook options") }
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
                                    pdfScroll, pdfHorizontal, showZoom = controls, seek = ::seek,
                                    findPdfAgain = { relink.launch(arrayOf("application/pdf")) })
                                currentPage && source.isNotEmpty() && (cursor.passage != null || timing?.cues?.isNotEmpty() == true) -> PassageText(
                                    if (cursor.passage == null) page?.text ?: source else source,
                                    displayed.orEmpty(), active, cue, following, translation, book.language,
                                    cursor.language, fontScale, lyricsStyle, onManualScroll = { following = false }, seek = ::seek,
                                )
                                timed != null -> CompositionLocalProvider(
                                    com.aniket.melodify.app.ui.player.LocalReadAlongFollow provides following,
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
                    if (controls || preparing || error != null) {
                        Column(Modifier.fillMaxWidth().pointerInput(book.id) {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    if (event.changes.any { it.pressed }) reveal()
                                }
                            }
                        }) {
                            if (preparing || playerState.isBuffering) {
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                Text("Preparing page…", style = MaterialTheme.typography.labelMedium)
                            }
                            if (error != null) {
                                Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
                                retry?.let { TextButton(onClick = it) { Text("Retry") } }
                            }
                            if (!following || !currentPage) TextButton(onClick = {
                                viewed = cursor.index; following = true; reveal()
                            }) { Text("Back to audio") }
                            if (controls) {
                                Text("Page ${viewed + 1} of ${book.pages}", style = MaterialTheme.typography.labelMedium)
                                BookSeekBar(player)
                                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    TextButton(enabled = cursor.index > 0, onClick = {
                                        vm.playback.play(book, chapter = cursor.index - 1, preservePlayIntent = true); reveal()
                                    }) { Text("Previous") }
                                    IconButton(onClick = { player.seekTo((player.progressState.value.positionMs - 10_000).coerceAtLeast(0)); reveal() }) {
                                        Icon(Icons.Rounded.Replay10, "Back 10 seconds")
                                    }
                                    TextButton(onClick = { player.togglePlayPause(); reveal() }) { Text(if (playerState.isPlaying) "Pause" else "Play") }
                                    IconButton(onClick = {
                                        val p = player.progressState.value
                                        player.seekTo((p.positionMs + 10_000).coerceAtMost(p.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)); reveal()
                                    }) { Icon(Icons.Rounded.Forward10, "Forward 10 seconds") }
                                    TextButton(enabled = cursor.index + 1 < book.sectionCount, onClick = {
                                        vm.playback.play(book, chapter = cursor.index + 1, preservePlayIntent = true); reveal()
                                    }) { Text("Next") }
                                }
                            }
                        }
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
private fun PassageText(
    source: List<String>, spoken: List<String>, active: Int, cue: SpeechCue?, follow: Boolean, translated: Boolean,
    originalLanguage: String, narrationLanguage: String, fontScale: Float, lyricsStyle: LyricsStyle,
    onManualScroll: () -> Unit, seek: (Int) -> Unit,
) {
    val list = rememberLazyListState()
    val latestScroll by rememberUpdatedState(onManualScroll)
    LaunchedEffect(list) {
        list.interactionSource.interactions.collect { if (it is DragInteraction.Start) latestScroll() }
    }
    LaunchedEffect(active, follow, source.size) {
        if (follow && active in source.indices) list.scrollToItem(active + 1)
    }
    LazyColumn(state = list, modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Text(
                if (translated) "${languageName(narrationLanguage)} narration · ${languageName(originalLanguage)} PDF"
                else "${languageName(originalLanguage)} · Original narration",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }
        itemsIndexed(source) { index, original ->
            var showOriginal by rememberSaveable(original) { mutableStateOf(false) }
            val selected = active == index
            val text = spoken.getOrNull(index)?.takeIf(String::isNotBlank)
            val colors = MaterialTheme.colorScheme
            val highlight = cue?.takeIf { selected && text != null && it.start in text.indices && it.end <= text.length }
            val glow = if (selected && lyricsStyle != LyricsStyle.OLD)
                Shadow(colors.primary.copy(alpha = .48f), blurRadius = if (lyricsStyle == LyricsStyle.HALO) 10f else 6f)
            else null
            Surface(
                shape = MaterialTheme.shapes.large,
                color = if (selected && highlight == null) colors.secondaryContainer else colors.surface,
                modifier = Modifier.fillMaxWidth().semantics { if (selected) stateDescription = "Now reading" },
            ) {
                Column(Modifier.padding(12.dp)) {
                    if (selected) Text(
                        when (highlight?.precision) {
                            TimingPrecision.WORD -> "Now reading · Word timing"
                            TimingPrecision.SENTENCE -> "Now reading · Sentence timing"
                            else -> "Now reading · Paragraph timing"
                        }, style = MaterialTheme.typography.labelMedium,
                    )
                    SelectionContainer {
                        val body = text ?: if (translated) "Translation available when prepared" else original
                        Text(buildAnnotatedString {
                            append(body)
                            if (highlight != null) addStyle(SpanStyle(
                                color = colors.onPrimaryContainer, background = colors.primaryContainer,
                                fontWeight = FontWeight.SemiBold, shadow = glow,
                            ), highlight.start, highlight.end)
                        }, style = MaterialTheme.typography.bodyLarge.copy(
                            fontSize = (17 * fontScale).sp, lineHeight = (27 * fontScale).sp,
                            shadow = glow.takeIf { highlight == null },
                        ))
                    }
                    Row {
                        TextButton(onClick = { seek(index) }) { Text("Listen here") }
                        if (translated) TextButton(onClick = { showOriginal = !showOriginal }) {
                            Text("${if (showOriginal) "Hide" else "Show"} ${languageName(originalLanguage)}")
                        }
                    }
                    if (showOriginal) SelectionContainer { Text(original, style = MaterialTheme.typography.bodyMedium) }
                }
            }
        }
    }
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
        val cue = remember(active, ready, narrated) { pdfGlowCue(active, ready.regions, narrated) }
        cue.spokenPassage?.let { passage ->
            key(index, active, passage) { SpokenPassageGlow(passage, lyricsStyle) }
        }
        val image = remember(ready) { ready.bitmap.asImageBitmap() }
        val highlight = MaterialTheme.colorScheme.primary
        val latestSeek by rememberUpdatedState(seek)
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val width = maxWidth * zoom
            val height = width * (image.height.toFloat() / image.width)
            val density = androidx.compose.ui.platform.LocalDensity.current
            val imageHeightPx = with(density) { height.toPx() }
            val activeRects = cue.rects
            LaunchedEffect(following, index, active, ready, zoom) {
                if (following && activeRects.isNotEmpty()) {
                    scroll.scrollTo((activeRects.first().top * imageHeightPx - 120).toInt().coerceIn(0, scroll.maxValue))
                }
            }
            Box(Modifier.fillMaxSize().verticalScroll(scroll).horizontalScroll(horizontal)) {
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
                        PdfGlyphGlow(ready.bitmap, activeRects, lyricsStyle, highlight, Modifier.fillMaxSize())
                    }
                }
            }
        }
    }
}

/** Masks the original dark glyph pixels. Never paint a colored rectangle over a PDF. */
@Composable
private fun PdfGlyphGlow(
    bitmap: android.graphics.Bitmap,
    rects: List<com.aniket.melodify.app.data.audiobook.ReadRect>,
    style: LyricsStyle,
    color: Color,
    modifier: Modifier,
) {
    val pulse = rememberPdfGlowPulse(style)
    // Discard the old mask immediately on seek, passage change, or confidence recovery.
    val mask by key(bitmap, rects) { pdfGlyphMask(bitmap, rects) }
    val image = mask ?: return
    Box(modifier) {
        Image(image, null, Modifier.fillMaxSize().blur(if (style == LyricsStyle.HALO) 7.dp else 4.dp)
            .graphicsLayer { alpha = pulse.value }, contentScale = ContentScale.FillBounds,
            colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(color))
        Image(image, null, Modifier.fillMaxSize().graphicsLayer {
            alpha = if (style == LyricsStyle.OLD) .62f else .42f + .45f * pulse.value
        }, contentScale = ContentScale.FillBounds,
            colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(color))
    }
}

@Composable
private fun SpokenPassageGlow(passage: String, style: LyricsStyle) {
    val colors = MaterialTheme.colorScheme
    val pulse = rememberPdfGlowPulse(style)
    Surface(
        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
        color = colors.surfaceVariant,
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text("Now reading", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
            Text(
                passage,
                modifier = Modifier.heightIn(max = 104.dp).verticalScroll(rememberScrollState()),
                color = colors.onSurface,
                style = MaterialTheme.typography.bodyLarge.copy(
                    shadow = Shadow(colors.primary.copy(alpha = .3f + .45f * pulse.value),
                        blurRadius = if (style == LyricsStyle.HALO) 14f else 8f),
                ),
            )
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

@Composable
private fun pdfGlyphMask(
    bitmap: android.graphics.Bitmap,
    rects: List<com.aniket.melodify.app.data.audiobook.ReadRect>,
): State<androidx.compose.ui.graphics.ImageBitmap?> =
    produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, bitmap, rects) {
        value = null
        value = withContext(Dispatchers.Default) {
            val w = bitmap.width
            val h = bitmap.height
            if (w < 1 || h < 1 || w.toLong() * h > 8_000_000L) return@withContext null
            val target = IntArray(w * h)
            rects.forEach { rect ->
                val l = (rect.left * w).toInt().coerceIn(0, w - 1)
                val r = (rect.right * w).toInt().coerceIn(l + 1, w)
                val t = (rect.top * h).toInt().coerceIn(0, h - 1)
                val b = (rect.bottom * h).toInt().coerceIn(t + 1, h)
                val row = IntArray(r - l)
                for (y in t until b) {
                    bitmap.getPixels(row, 0, row.size, l, y, row.size, 1)
                    for (x in row.indices) {
                        val pixel = row[x]
                        val luminance = (android.graphics.Color.red(pixel) * 54 +
                            android.graphics.Color.green(pixel) * 183 + android.graphics.Color.blue(pixel) * 19) / 256
                        val ink = (215 - luminance).coerceIn(0, 185)
                        val index = y * w + l + x
                        target[index] = maxOf(android.graphics.Color.alpha(target[index]), ink) shl 24
                    }
                }
            }
            android.graphics.Bitmap.createBitmap(target, w, h, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap()
        }
    }
