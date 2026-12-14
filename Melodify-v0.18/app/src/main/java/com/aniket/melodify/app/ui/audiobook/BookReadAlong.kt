package com.aniket.melodify.app.ui.audiobook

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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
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
import com.aniket.melodify.app.ui.theme.LiquidGlassPreset
import com.aniket.melodify.app.ui.theme.LocalLiquidGlass
import com.aniket.melodify.app.ui.theme.isLiquidGlassBackdropSupported
import com.aniket.melodify.app.ui.theme.liquidGlassChrome
import com.aniket.melodify.app.ui.theme.liquidGlassSource
import com.aniket.melodify.app.ui.theme.rememberLayerBackdrop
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
    glow: Boolean,
    autoFollow: Boolean,
    originalByDefault: Boolean,
    dismiss: () -> Unit,
) {
    val player = vm.playback.player
    val playerState by player.stateWithoutProgress.collectAsStateWithLifecycle()
    val preparing by vm.playback.preparing.collectAsStateWithLifecycle()
    val error by vm.playback.error.collectAsStateWithLifecycle()
    var viewed by rememberSaveable(book.id) { mutableIntStateOf(cursor.index) }
    var original by rememberSaveable(book.id) { mutableStateOf(originalByDefault) }
    var following by rememberSaveable(book.id) { mutableStateOf(autoFollow) }
    var expanded by rememberSaveable(book.id, viewed) { mutableIntStateOf(-1) }
    var retry by remember { mutableStateOf<(() -> Unit)?>(null) }
    val pageKey = cursor.copy(index = viewed)
    val pageState = produceState<Pair<BookCursor, PreparedPage?>?>(null, pageKey, playerState.isBuffering, preparing) {
        value = pageKey to withContext(Dispatchers.IO) {
            vm.library.preparedPage(book, viewed, cursor.language, cursor.voice)
        }
    }
    val page = pageState.value?.takeIf { it.first == pageKey }?.second
    val currentPage = viewed == cursor.index
    var active by remember(book.id, cursor, page, currentPage) { mutableIntStateOf(-1) }
    LaunchedEffect(player, cursor, page, currentPage) {
        if (page != null && page.timingsValid() && currentPage) {
            player.progressState.collect { progress ->
                // Updating this state only changes the UI when the active paragraph changes.
                active = page.paragraphAt(progress.positionMs)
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

    val list = rememberLazyListState()
    val pdfScroll = rememberScrollState()
    val pdfHorizontal = rememberScrollState()
    LaunchedEffect(list, pdfScroll, pdfHorizontal) {
        kotlinx.coroutines.coroutineScope {
            launch { list.interactionSource.interactions.collect { if (it is DragInteraction.Start) following = false } }
            launch { pdfScroll.interactionSource.interactions.collect { if (it is DragInteraction.Start) following = false } }
            launch { pdfHorizontal.interactionSource.interactions.collect { if (it is DragInteraction.Start) following = false } }
        }
    }
    LaunchedEffect(active, following, original, page) {
        if (following && !original && active >= 0 && page != null && page.text.isNotEmpty()) list.scrollToItem(active)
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
                    Row(Modifier.fillMaxWidth().liquidGlassChrome(MaterialTheme.shapes.large, enabled = glass,
                        preset = LiquidGlassPreset.Header, backdrop = backdrop), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = dismiss) { Text("Player") }
                        Text("Read Along", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                        Text("${viewed + 1} / ${book.pages}", style = MaterialTheme.typography.labelLarge)
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!original, { original = false }, label = { Text("Text") })
                        FilterChip(original, { original = true }, label = { Text("Original PDF") })
                        if (!following || !currentPage) TextButton(onClick = {
                            viewed = cursor.index
                            following = true
                        }) { Text("Back to audio") }
                    }
                    Text(if (original) "Original · ${languageName(book.language)}"
                        else "Narration · ${languageName(cursor.language)}", style = MaterialTheme.typography.labelLarge)
                    if (preparing || playerState.isBuffering) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (error != null) {
                        Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
                        retry?.let { TextButton(onClick = it) { Text("Retry") } }
                    }
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        if (original) {
                            OriginalPage(vm, book, viewed, page?.text.orEmpty(), active, following, glow,
                                pdfScroll, pdfHorizontal,
                                seek = { i -> if (page?.seekStart(i) != null) seek(i) },
                            )
                        } else {
                            val translated = cursor.language != book.language
                            val displayed = page?.displayText(translated)
                            val originalFallback = translated && page != null && displayed == null
                            if (page == null) {
                                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text("Prepare this page to read along with its audio.")
                                    Button(onClick = { seek(null) }) { Text("Go to this page") }
                                }
                            } else LazyColumn(state = list, modifier = Modifier.fillMaxSize()) {
                                if (originalFallback) item {
                                    Text("Original text only. This older audio file has no saved translated text.",
                                        modifier = Modifier.padding(vertical = 8.dp))
                                }
                                itemsIndexed(displayed ?: page.text) { i, text ->
                                    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                                        val highlighted = i == active
                                        val seekable = page.seekStart(i) != null
                                        val style = if (highlighted) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
                                        Surface(
                                            modifier = Modifier.fillMaxWidth()
                                                .then(if (highlighted && glow) Modifier.shadow(8.dp, MaterialTheme.shapes.medium,
                                                    ambientColor = MaterialTheme.colorScheme.primary,
                                                    spotColor = MaterialTheme.colorScheme.primary) else Modifier)
                                                .semantics { selected = highlighted }
                                                .clickable(enabled = seekable, role = Role.Button, onClickLabel = "Go to paragraph ${i + 1}") { seek(i) },
                                            color = style,
                                            shape = MaterialTheme.shapes.medium,
                                        ) { Text(text, Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) }
                                        if (translated && !originalFallback) {
                                            TextButton(onClick = { expanded = if (expanded == i) -1 else i }) {
                                                Text(if (expanded == i) "Hide original" else "Show ${languageName(book.language)}")
                                            }
                                            if (expanded == i) Text(page.text[i], Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                                                style = MaterialTheme.typography.bodyMedium)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        TextButton(enabled = viewed > 0, onClick = { following = false; viewed-- }) { Text("Previous page") }
                        TextButton(onClick = player::togglePlayPause) { Text(if (playerState.isPlaying) "Pause" else "Play") }
                        TextButton(enabled = viewed + 1 < book.pages, onClick = { following = false; viewed++ }) { Text("Next page") }
                    }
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
    active: Int,
    following: Boolean,
    glow: Boolean,
    scroll: androidx.compose.foundation.ScrollState,
    horizontal: androidx.compose.foundation.ScrollState,
    seek: (Int) -> Unit,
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
            return
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(enabled = zoom > 1f, onClick = { zoom = (zoom - .5f).coerceAtLeast(1f) }) { Text("Zoom out") }
            TextButton(enabled = zoom < 2.5f, onClick = { zoom = (zoom + .5f).coerceAtMost(2.5f) }) { Text("Zoom in") }
        }
        if (ready.regions.isEmpty()) Text("No reliable text positions on this page. Use Text for tap-to-listen.",
            Modifier.padding(bottom = 6.dp), style = MaterialTheme.typography.bodySmall)
        val image = remember(ready) { ready.bitmap.asImageBitmap() }
        val highlight = MaterialTheme.colorScheme.primary
        val latestSeek by rememberUpdatedState(seek)
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val width = maxWidth * zoom
            val height = width * (image.height.toFloat() / image.width)
            val density = androidx.compose.ui.platform.LocalDensity.current
            val imageHeightPx = with(density) { height.toPx() }
            val activeRects = ready.regions.getOrNull(active).orEmpty()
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
                    for (rect in activeRects) {
                        Box(Modifier.offset(x = width * rect.left, y = height * rect.top)
                            .width(width * (rect.right - rect.left)).height(height * (rect.bottom - rect.top))
                            .then(if (glow) Modifier.shadow(5.dp, MaterialTheme.shapes.extraSmall,
                                ambientColor = highlight, spotColor = highlight) else Modifier)
                            .background(highlight.copy(alpha = .25f)))
                    }
                }
            }
        }
    }
}
