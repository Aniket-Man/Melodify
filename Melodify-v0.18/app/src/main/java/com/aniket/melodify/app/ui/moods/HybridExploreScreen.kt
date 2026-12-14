package com.aniket.melodify.app.ui.moods

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import com.aniket.melodify.app.data.music.MoodTile
import com.aniket.melodify.app.data.music.MoodGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import coil.request.ImageRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aniket.melodify.app.R
import com.aniket.melodify.app.ui.common.ExpressiveHeader
import com.aniket.melodify.app.ui.common.adaptiveContentWidth
import com.aniket.melodify.app.ui.shell.FloatingNavDefaults
import com.aniket.melodify.app.ui.theme.LocalIsDarkTheme

/**
 * Direct Android port of BitChord ExploreScreen.kt (provided BitChord-main.zip,
 * sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/screens/ExploreScreen.kt).
 * Local adapters: MoodsViewModel, Android strings and Coil 2; category browsing and refresh
 * use Melodify's existing repository, not BitChord network or auth state.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HybridExploreScreen(
    onSearch: () -> Unit,
    onNewReleases: () -> Unit,
    onDiscovery: () -> Unit,
    viewModel: MoodsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val background = if (LocalIsDarkTheme.current) Color.Black else MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxSize().background(background), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.adaptiveContentWidth(maxWidth = 1000.dp).fillMaxSize()) {
            ExpressiveHeader(title = "", containerColor = Color.Transparent, actions = {
                IconButton(onClick = onSearch) {
                    Icon(Icons.Rounded.Search, stringResource(R.string.hybrid_explore_search))
                }
            })
            PullToRefreshBox(
                isRefreshing = state.refreshing,
                onRefresh = viewModel::refresh,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val columns = moodColumns(maxWidth)
                    val rows = remember(state.groups, columns) {
                        continuousExploreTiles(state.groups, MoodGroup::title, MoodGroup::tiles, MoodTile::key)
                            .chunked(columns)
                    }
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(bottom = FloatingNavDefaults.contentBottomPadding()),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        item("title") {
                            Text(
                                text = stringResource(R.string.hybrid_explore),
                                style = MaterialTheme.typography.displayLarge,
                                color = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier.padding(start = PAGE_GUTTER, end = PAGE_GUTTER, top = 8.dp, bottom = 14.dp),
                            )
                        }
                        when {
                            state.isLoading -> item { ExploreSkeletonRows(columns) }
                            rows.isEmpty() -> item {
                                Column(Modifier.padding(PAGE_GUTTER)) {
                                    Text(stringResource(if (state.failed) R.string.hybrid_explore_failed else R.string.hybrid_explore_empty))
                                    TextButton(onClick = viewModel::refresh) { Text(stringResource(R.string.hybrid_refresh)) }
                                }
                            }
                            else -> {
                                // As in BitChord, groups decide order, not separate headings.
                                items(rows, key = { "mood:${it.first().key}" }, contentType = { "mood-row" }) { row ->
                                    MoodGenreRow(row, viewModel, columns)
                                }
                            }
                        }
                        item("shortcuts") {
                            Row(Modifier.padding(horizontal = PAGE_GUTTER), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = onNewReleases) { Text(stringResource(R.string.hybrid_explore_new)) }
                                TextButton(onClick = onDiscovery) { Text(stringResource(R.string.hybrid_explore_discover)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

private val PAGE_GUTTER = 16.dp

@Composable
private fun MoodGenreRow(
    row: List<MoodTile>,
    viewModel: MoodsViewModel,
    columns: Int,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(MOOD_SPACING),
        modifier = Modifier
            .padding(horizontal = PAGE_GUTTER)
            .padding(bottom = MOOD_SPACING),
    ) {
        row.forEach { item ->
            key(item.key) {
                val coverFlow = remember(viewModel, item.key) {
                    viewModel.artwork.map { it[item.key] }.distinctUntilChanged()
                }
                val cover by coverFlow.collectAsStateWithLifecycle(initialValue = viewModel.artwork.value[item.key])
                LaunchedEffect(viewModel, item.key, cover == null) {
                    if (cover == null) {
                        // Don't start network work for rows that flash past during a fling.
                        delay(130)
                        viewModel.requestArtwork(item)
                    }
                }
                MoodGenreCard(
                    item = item,
                    artwork = cover,
                    onClick = { viewModel.openTile(item) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        // Short rows keep their cards the size of a full row's.
        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
    }
}

@Composable
private fun MoodGenreCard(
    item: MoodTile,
    artwork: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    MoodGenreSleeve(
        item = item,
        artwork = artwork,
        modifier = modifier
            .aspectRatio(MOOD_CARD_ASPECT)
            .clip(MOOD_CARD_SHAPE)
            .clickable(onClick = onClick),
    )
}

/**
 * A solid stripe down the left and the category's cover filling the rest,
 * redrawn as a duotone of the stripe's colour so every card reads as one
 * tinted sleeve rather than a photo pasted onto a swatch.
 *
 * Only the artwork: the caller sizes, clips and makes it clickable, which is
 * how the TV app wraps the same sleeve in its own focus treatment.
 */
@Composable
private fun MoodGenreSleeve(
    item: MoodTile,
    artwork: String?,
    modifier: Modifier = Modifier,
    titleStyle: TextStyle = MaterialTheme.typography.titleMedium,
) {
    val tone = remember(item.colorArgb, item.label) { moodTone(item) }
    val titleShade = remember {
        Brush.verticalGradient(0f to Color.Black.copy(alpha = .24f), .62f to Color.Transparent)
    }
    Box(modifier = modifier.background(tone.stripe)) {
        Box(
            Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .fillMaxWidth(1f - MOOD_STRIPE_FRACTION)
                .background(tone.placeholder),
        ) {
            artwork?.let { url ->
                val context = LocalContext.current
                // Coil measures the cover box and decodes to this size, not full resolution.
                val request = remember(context, url) {
                    ImageRequest.Builder(context).data(url).crossfade(false).build()
                }
                AsyncImage(
                    model = request,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    colorFilter = tone.duotone,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        // Pale stripes (Energize's cream, Feel good's mint) would swallow
        // white type; a soft shade under the title keeps it legible.
        Box(
            Modifier
                .matchParentSize()
                .background(titleShade),
        )
        Text(
            text = item.label,
            style = titleStyle.copy(
                shadow = Shadow(Color.Black.copy(alpha = .35f), offset = Offset(0f, 1f), blurRadius = 6f),
            ),
            fontWeight = FontWeight.Bold,
            color = Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(horizontal = 14.dp, vertical = 12.dp),
        )
    }
}

private class MoodTone(val stripe: Color, val placeholder: Color, val duotone: ColorFilter)

private fun moodTone(item: MoodTile): MoodTone {
    val base = if (item.colorArgb == 0L) fallbackMoodColor(item.label) else Color(item.colorArgb.toInt())
    // YouTube's palette is already pastel; a touch of black keeps it from
    // glowing against the black page.
    val stripe = lerp(base, Color.Black, .08f)
    val shadow = lerp(base, Color.Black, .68f)
    val highlight = lerp(base, Color.White, .32f)
    return MoodTone(
        stripe = stripe,
        placeholder = lerp(shadow, highlight, .45f),
        duotone = duotone(shadow, highlight),
    )
}

/**
 * Maps each pixel's luminance onto the ramp [shadow] to [highlight]. Offsets
 * are in 0..255, which Compose honours on Skia too (it rescales them).
 */
private fun duotone(shadow: Color, highlight: Color): ColorFilter {
    fun channel(from: Float, to: Float): FloatArray {
        val span = to - from
        return floatArrayOf(span * .299f, span * .587f, span * .114f, 0f, from * 255f)
    }
    return ColorFilter.colorMatrix(
        ColorMatrix(
            channel(shadow.red, highlight.red) +
                channel(shadow.green, highlight.green) +
                channel(shadow.blue, highlight.blue) +
                floatArrayOf(0f, 0f, 0f, 1f, 0f),
        ),
    )
}

/** For a button that came without YouTube's colour: muted, never neon. */
private fun fallbackMoodColor(title: String): Color = when ((title.hashCode() and Int.MAX_VALUE) % 8) {
    0 -> Color(0xFFCC6A55)
    1 -> Color(0xFFC07A92)
    2 -> Color(0xFF9C8AC0)
    3 -> Color(0xFF8090C8)
    4 -> Color(0xFFD0A060)
    5 -> Color(0xFF6A88B0)
    6 -> Color(0xFF7AAED0)
    else -> Color(0xFF86B890)
}

/** Gap between mood cards, in both directions. */
private val MOOD_SPACING = 12.dp

private val MOOD_CARD_SHAPE = RoundedCornerShape(18.dp)

/** Width over height; a two-column phone row lands at about 100dp tall. */
private const val MOOD_CARD_ASPECT = 1.72f

/** How much of the card the solid stripe covers before the artwork starts. */
private const val MOOD_STRIPE_FRACTION = .28f

/**
 * The narrowest a mood card is let get before the row drops a column.
 *
 * Pitched so every phone still gets its two (the widest, 448dp, has room for
 * 1.8 of these), while a tablet or a window lays out as many as fit rather
 * than two cards each half a screen wide.
 */
private val MOOD_MIN_CARD_WIDTH = 220.dp

private const val MOOD_MAX_COLUMNS = 6

private fun moodColumns(available: Dp): Int {
    val row = available - PAGE_GUTTER * 2
    return ((row + MOOD_SPACING) / (MOOD_MIN_CARD_WIDTH + MOOD_SPACING)).toInt().coerceIn(2, MOOD_MAX_COLUMNS)
}

@Composable
private fun ExploreSkeletonRows(columns: Int) {
    Column(Modifier.padding(horizontal = PAGE_GUTTER)) {
        repeat(6) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(MOOD_SPACING),
                modifier = Modifier.padding(bottom = MOOD_SPACING),
            ) {
                repeat(columns) {
                    Box(Modifier.weight(1f).aspectRatio(MOOD_CARD_ASPECT).clip(MOOD_CARD_SHAPE)
                        .background(MaterialTheme.colorScheme.surfaceVariant))
                }
            }
        }
    }
}

