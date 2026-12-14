package com.aniket.melodify.app.ui.playlist

import android.content.Intent
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Shadow
import androidx.compose.foundation.layout.widthIn
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import com.aniket.melodify.app.ui.theme.LocalIsDarkTheme
import com.aniket.melodify.app.data.local.db.LibraryListeningTotals
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Link
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalToggleButton
import androidx.compose.material3.FilledTonalToggleButtonDefaults
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.aniket.melodify.app.R
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aniket.melodify.app.data.generate.GeneratedTrack
import com.aniket.melodify.app.data.playlist.SavedPlaylist
import com.aniket.melodify.app.data.playlist.LIKED_SONGS_MODE
import com.aniket.melodify.app.data.playlist.LOCAL_SONGS_MODE
import com.aniket.melodify.app.data.playlist.PlaylistImportManager
import com.aniket.melodify.app.data.playlist.isYouTubeOnly
import com.aniket.melodify.app.playback.toPlayableTrack
import com.aniket.melodify.app.ui.common.ArtworkImage
import com.aniket.melodify.app.ui.common.ExpressiveHeader
import com.aniket.melodify.app.ui.common.GroupPosition
import com.aniket.melodify.app.ui.common.PlaylistCover
import com.aniket.melodify.app.ui.common.TopCurvedSectionClipShape
import com.aniket.melodify.app.ui.common.TrackContextMenuSheet
import com.aniket.melodify.app.ui.common.TrackMenuCapabilities
import com.aniket.melodify.app.ui.common.TrackMenuTarget
import com.aniket.melodify.app.ui.common.adaptiveContentWidth
import com.aniket.melodify.app.ui.shell.FloatingNavDefaults
import com.aniket.melodify.app.ui.theme.ExpressivePillShape
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Faithful port of playlist.js's saved-playlists screen (§4): card list
 * backed by Room via PlaylistViewModel, expand/collapse with lazy track
 * rendering, the "just generated" regenerate bar, export bottom sheet
 * (CSV/M3U), Generate Similar, and delete — plus the shared track context
 * menu (§1.7) with Copy + Delete Scrobble enabled (this screen's full
 * capability set, matching the original's playlist.js menu exactly).
 */

private enum class PlaylistFilter(@androidx.annotation.StringRes val labelRes: Int) {
    ALL(R.string.pl_filter_all),
    LIKED(R.string.wave_widget_playlist_liked),
    GENERATED(R.string.pl_filter_generated),
    YTMUSIC(R.string.pl_filter_ytmusic),
    SPOTIFY(R.string.pl_filter_spotify),
    IMPORTED(R.string.pl_filter_imported),
    PINNED(R.string.pl_filter_pinned),
}

private val GENERATED_MODES = setOf(
    "discover", "generate", "recommendations", "mix", "top", "recent",
    "similar-tracks", "similar-artists", "tag", "never-heard", "library", "radio"
)

private fun heroPillShape(
    index: Int,
    count: Int,
    hasItemsBelow: Boolean,
): RoundedCornerShape {
    val outer = 24.dp
    val inner = 6.dp
    if (count == 1) {
        return RoundedCornerShape(
            topStart = outer,
            topEnd = outer,
            bottomStart = if (hasItemsBelow) inner else outer,
            bottomEnd = if (hasItemsBelow) inner else outer,
        )
    }
    return RoundedCornerShape(
        topStart = if (index == 0) outer else inner,
        topEnd = if (index == count - 1) outer else inner,
        bottomStart = if (index == 0 && !hasItemsBelow) outer else inner,
        bottomEnd = if (index == count - 1 && !hasItemsBelow) outer else inner,
    )
}

private fun connectedShape(index: Int, count: Int): RoundedCornerShape {
    val outer = 24.dp
    val inner = 6.dp
    return RoundedCornerShape(
        topStart = if (index == 0) outer else inner,
        bottomStart = if (index == 0) outer else inner,
        topEnd = if (index == count - 1) outer else inner,
        bottomEnd = if (index == count - 1) outer else inner,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistScreen(
    onOpenPlaylist: (Long) -> Unit = {},
    onOpenFeedPlaylist: (String) -> Unit = {},
    onOpenGenerator: () -> Unit = {},
    viewModel: PlaylistViewModel = hiltViewModel(),
) {
    val textContext = LocalContext.current

    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val listening by viewModel.localListeningTotals.collectAsStateWithLifecycle()
    val libraryBackground = if (LocalIsDarkTheme.current) Color.Black else MaterialTheme.colorScheme.background
    val context = LocalContext.current
    val musicPlayer = com.aniket.melodify.app.ui.player.LocalMusicPlayer.current
    val playbackState by musicPlayer.listPlaybackState.collectAsStateWithLifecycle()
    val addToPlaylist = com.aniket.melodify.app.ui.player.LocalAddToPlaylist.current
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    var searchQuery by remember { mutableStateOf("") }
    var selectedFilter by rememberSaveable { mutableStateOf(PlaylistFilter.ALL) }
    var showLibraryTools by rememberSaveable { mutableStateOf(false) }
    val libraryListState = rememberLazyListState()
    val libraryScope = rememberCoroutineScope()
    var coverEditorPlaylistId by remember { mutableStateOf<Long?>(null) }
    var coverPickerPlaylistId by remember { mutableStateOf<Long?>(null) }
    val coverPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val playlistId = coverPickerPlaylistId
        if (uri != null && playlistId != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            viewModel.setCustomCover(playlistId, uri.toString())
        }
        coverPickerPlaylistId = null
    }

    val playlistCsvPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importPlaylistCsv(context.contentResolver, uri)
    }

    // Re-reads from Room whenever this tab regains visibility — this is how
    // a playlist just saved by Generate shows up here without polling.
    LifecycleResumeEffect(Unit) {
        viewModel.load()
        onPauseOrDispose { }
    }

    var menuTarget by remember { mutableStateOf<Pair<Long, GeneratedTrack>?>(null) }
    var selectedPlaylists by remember { mutableStateOf(setOf<Long>()) }
    var showMultipleDeleteConfirm by remember { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxSize().background(libraryBackground)) {
        Column(
            Modifier
                .fillMaxSize()
                .adaptiveContentWidth(maxWidth = 860.dp)
                .align(Alignment.TopCenter),
        ) {
            var sortMenuExpanded by remember { mutableStateOf(false) }
            val showToolRows = showLibraryTools || searchQuery.isNotEmpty() || selectedFilter != PlaylistFilter.ALL
            val showPageTitle = selectedPlaylists.isEmpty() && !showToolRows
            ExpressiveHeader(
                title = if (selectedPlaylists.isNotEmpty()) stringResource(R.string.pl_selected_count, selectedPlaylists.size) else "Library",
                titleContent = {
                    Text(
                        when {
                            showPageTitle -> ""
                            selectedPlaylists.isEmpty() -> "Library"
                            else -> stringResource(R.string.pl_selected_count, selectedPlaylists.size)
                        },
                        style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                },
                containerColor = Color.Transparent,
                subtitle = if (selectedPlaylists.isNotEmpty()) {
                    stringResource(R.string.pl_select_more_hint)
                } else if (showToolRows) {
                    val totalPlaylistsCount = state.playlists.size + (if (state.isSpotifySyncEnabled) state.spotifyPlaylists.size else 0)
                    // A playlist whose remote count is still unknown adds 0 rather than hiding the whole total.
                    val totalTracks = state.playlists.sumOf { it.remoteTrackCount ?: it.tracks.size } +
                        (if (state.isSpotifySyncEnabled) state.spotifyPlaylists.sumOf { it.trackCount ?: 0 } else 0)
                    stringResource(R.string.pl_count_tracks, totalPlaylistsCount, totalTracks)
                } else null,
                actions = {
                    if (selectedPlaylists.isEmpty()) {
                        IconButton(onClick = viewModel::openListeningStats) {
                            Icon(Icons.Rounded.History, contentDescription = "Listening history")
                        }
                        IconButton(onClick = {
                            showLibraryTools = !showToolRows
                            if (showToolRows) {
                                searchQuery = ""
                                selectedFilter = PlaylistFilter.ALL
                            }
                        }) {
                            Icon(if (showToolRows) Icons.Rounded.Close else Icons.Rounded.Search,
                                contentDescription = if (showToolRows) "Close Library tools" else "Search and filter Library")
                        }
                    }
                    if (selectedPlaylists.isNotEmpty()) {
                        IconButton(
                            onClick = { showMultipleDeleteConfirm = true },
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(Icons.Rounded.Delete, contentDescription = stringResource(R.string.pl_delete_selected_cd), tint = MaterialTheme.colorScheme.error)
                        }
                        IconButton(
                            onClick = { selectedPlaylists = setOf() },
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.pl_clear_selection_cd))
                        }
                    } else if (showToolRows) {
                        IconButton(
                            onClick = viewModel::openCreateDialog,
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.pl_create_cd))
                        }
                        Box {
                            Surface(
                                onClick = { sortMenuExpanded = true },
                                shape = RoundedCornerShape(50),
                                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                tonalElevation = 1.dp,
                                modifier = Modifier.heightIn(min = 34.dp),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Rounded.Sort,
                                        contentDescription = stringResource(R.string.pl_sort_cd),
                                        modifier = Modifier.size(15.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        stringResource(R.string.pl_sort_label),
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                            DropdownMenu(
                                expanded = sortMenuExpanded,
                                onDismissRequest = { sortMenuExpanded = false },
                                shape = RoundedCornerShape(22.dp),
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                tonalElevation = 4.dp,
                                shadowElevation = 10.dp,
                                modifier = Modifier.padding(vertical = 4.dp),
                            ) {
                                val sortOptions = listOf(
                                    PlaylistSortMode.DATE_DESC to R.string.pl_sort_newest,
                                    PlaylistSortMode.DATE_ASC to R.string.pl_sort_oldest,
                                    PlaylistSortMode.NAME to R.string.pl_sort_name,
                                    PlaylistSortMode.TRACK_COUNT to R.string.pl_sort_track_count,
                                )
                                sortOptions.forEach { (mode, labelRes) ->
                                    val selected = state.sortMode == mode
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = stringResource(labelRes),
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                            )
                                        },
                                        trailingIcon = if (selected) {
                                            {
                                                Icon(
                                                    imageVector = Icons.Rounded.Check,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                        } else null,
                                        onClick = {
                                            viewModel.setSortMode(mode)
                                            sortMenuExpanded = false
                                        },
                                    )
                                }
                            }
                        }
                    }
                },
            )

            if (showToolRows) {
            // Retain Melodify's existing search, filter, sorting and generator tools.
            val filterEntries = PlaylistFilter.entries
            val filterColors = FilledTonalToggleButtonDefaults.filledTonalToggleButtonColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 0.dp),
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                filterEntries.forEachIndexed { index, filter ->
                    val isSelected = selectedFilter == filter
                    val shapes = when (index) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        filterEntries.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    }
                    FilledTonalToggleButton(
                        checked = isSelected,
                        onCheckedChange = {
                            haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                            selectedFilter = filter
                        },
                        shapes = shapes,
                        colors = filterColors,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier.height(38.dp),
                    ) {
                        Text(
                            text = stringResource(filter.labelRes),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }
            }

            // Search Bar + Generator button matching Downloads tab design
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = {
                        Text(
                            textContext.getString(R.string.pl_search_playlists),
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                        )
                    },
                    leadingIcon = {
                        Icon(Icons.Rounded.Search, contentDescription = textContext.getString(R.string.wave_widget_search), modifier = Modifier.size(20.dp))
                    },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Rounded.Clear, contentDescription = textContext.getString(R.string.search_clear_cd), modifier = Modifier.size(18.dp))
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = androidx.compose.ui.graphics.Color.Transparent,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 52.dp),
                )

                FilledTonalButton(
                    onClick = onOpenGenerator,
                    shapes = ButtonDefaults.shapes(shape = RoundedCornerShape(16.dp)),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    modifier = Modifier.heightIn(min = 52.dp),
                ) {
                    Icon(
                        Icons.Rounded.AutoAwesome,
                        contentDescription = textContext.getString(R.string.nav_generator),
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        textContext.getString(R.string.nav_generator),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            }
            val localSongsPlaylist = remember(state.playlists, searchQuery, selectedFilter) {
                if (selectedFilter == PlaylistFilter.ALL || selectedFilter == PlaylistFilter.IMPORTED) {
                    state.playlists.firstOrNull {
                        it.mode == LOCAL_SONGS_MODE && it.matchesPlaylistSearch(searchQuery)
                    }
                } else null
            }

            val filteredPlaylists = remember(state.playlists, searchQuery, selectedFilter) {
                state.playlists
                    .filter { it.mode != LOCAL_SONGS_MODE }
                    .filter { pl ->
                        when (selectedFilter) {
                            PlaylistFilter.ALL -> true
                            PlaylistFilter.LIKED -> pl.mode == LIKED_SONGS_MODE || pl.title.equals(textContext.getString(R.string.spotify_liked_songs_title), ignoreCase = true) || pl.remotePlaylistId?.let(PlaylistImportManager::isYtLikedId) == true || pl.remotePlaylistId == "LM"
                            PlaylistFilter.GENERATED -> pl.mode in GENERATED_MODES || pl.discoverSignature != null
                            PlaylistFilter.YTMUSIC -> pl.isYouTubeOnly || pl.remotePlaylistId != null
                            PlaylistFilter.SPOTIFY -> false
                            PlaylistFilter.IMPORTED -> pl.mode == "imported" || pl.mode == "custom"
                            PlaylistFilter.PINNED -> pl.isPinned
                        }
                    }
                    .filter { it.matchesPlaylistSearch(searchQuery) }
            }

            val filteredSpotifyPlaylists = remember(state.spotifyPlaylists, searchQuery, selectedFilter) {
                if (selectedFilter != PlaylistFilter.ALL && selectedFilter != PlaylistFilter.SPOTIFY && selectedFilter != PlaylistFilter.LIKED) {
                    emptyList()
                } else if (selectedFilter == PlaylistFilter.LIKED) {
                    state.spotifyPlaylists.filter { it.id == "liked" && (searchQuery.isBlank() || it.name.contains(searchQuery, ignoreCase = true)) }
                } else if (searchQuery.isBlank()) {
                    state.spotifyPlaylists
                } else {
                    state.spotifyPlaylists.filter {
                        it.name.contains(searchQuery, ignoreCase = true)
                    }
                }
            }

            val effectiveSpotify = if (state.isSpotifySyncEnabled) filteredSpotifyPlaylists else emptyList()
            val downloadedCount by viewModel.downloadedCount.collectAsStateWithLifecycle()
            // Downloads lives here now (it left the Home/Stats headers): always
            // shown, except while a search for something else is typed.
            val showDownloadsCard = (searchQuery.isBlank() ||
                "downloads".contains(searchQuery.trim(), ignoreCase = true)) &&
                (selectedFilter == PlaylistFilter.ALL || selectedFilter == PlaylistFilter.IMPORTED)

            val showHub = searchQuery.isBlank() && selectedFilter == PlaylistFilter.ALL &&
                selectedPlaylists.isEmpty()
            val featured = remember(showHub, filteredPlaylists) {
                if (showHub) filteredPlaylists.asSequence()
                    .filter { it.mode != LIKED_SONGS_MODE }
                    .sortedWith(compareByDescending<SavedPlaylist> { it.isPinned }.thenByDescending { it.createdAtMillis })
                    .take(8).toList()
                else emptyList()
            }
            val hasHeroRow = !showHub && (localSongsPlaylist != null || showDownloadsCard)
            val heroCardCount = (if (localSongsPlaylist != null) 1 else 0) + (if (showDownloadsCard) 1 else 0)
            val totalPlaylistCount = effectiveSpotify.size + filteredPlaylists.size
            val hasItemsBelow = totalPlaylistCount > 0

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
            ) {
                when {
                    state.isLoading && state.playlists.isEmpty() && !state.isGenerating -> LoadingState()
                    !showHub && !hasHeroRow && filteredPlaylists.isEmpty() && !state.isGenerating &&
                        effectiveSpotify.isEmpty() -> EmptyState()
                    else -> LazyColumn(
                        state = libraryListState,
                        // Keep the header gap fixed instead of scrolling extra top padding away.
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = FloatingNavDefaults.contentBottomPadding()),
                        verticalArrangement = Arrangement.spacedBy(com.aniket.melodify.app.ui.common.GroupGap),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(TopCurvedSectionClipShape(horizontalInset = 16.dp, cornerRadius = 28.dp)),
                    ) {
                        if (showHub) {
                            // BitChord LibraryScreen: large scrolling title → Replay → links → playlists.
                            if (showPageTitle) item("library_title") {
                                Text("Library", style = MaterialTheme.typography.displayLarge,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.padding(vertical = 8.dp))
                            }
                            item("melodify_listening_card") {
                                LibraryListeningCard(listening, viewModel::openListeningStats)
                            }
                            item("hybrid_library_links") {
                                val links = buildList {
                                    add(LibraryDesignLink("Downloads", Icons.Rounded.Download, viewModel::openDownloads))
                                    localSongsPlaylist?.let { local ->
                                        add(LibraryDesignLink("Local Music", Icons.Rounded.Folder) { onOpenPlaylist(local.id) })
                                    }
                                    add(LibraryDesignLink(stringResource(R.string.wave_widget_playlist_liked), Icons.Rounded.Favorite) {
                                        showLibraryTools = true
                                        selectedFilter = PlaylistFilter.LIKED
                                    })
                                }
                                LibraryLinkList(links)
                            }
                            item("hybrid_library_featured") {
                                PlaylistShelf(
                                    saved = featured,
                                    moreCount = filteredPlaylists.count { it.mode != LIKED_SONGS_MODE },
                                    onPlaylist = { onOpenPlaylist(it.id) },
                                    onNewPlaylist = viewModel::openCreateDialog,
                                    onImportSpotifyPlaylist = viewModel::openSpotifyImport,
                                    onShowAll = {
                                        libraryScope.launch {
                                            libraryListState.animateScrollToItem(if (showPageTitle) 4 else 3)
                                        }
                                    },
                                    onImportCsv = { playlistCsvPicker.launch(arrayOf("text/*", "application/csv", "application/vnd.ms-excel")) },
                                )
                            }
                            if (!hasItemsBelow) item("optional_library_connection") {
                                Column(Modifier.fillMaxWidth().padding(vertical = 20.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("Connect YouTube Music to see your synced library. Local playlists work without signing in.",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
                                    FilledTonalButton(onClick = viewModel::openLibraryLogin) { Text("Connect YouTube Music") }
                                }
                            }
                            if (hasItemsBelow) item("hybrid_saved_heading") {
                                Text(stringResource(R.string.hybrid_library_saved),
                                    style = MaterialTheme.typography.titleLarge)
                            }
                        }

                        if (hasHeroRow) {
                            item(key = "heroes_side_by_side", contentType = "heroes_side_by_side") {
                                Box(modifier = Modifier.animateItem()) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (localSongsPlaylist != null) {
                                            Box(Modifier.weight(1f)) {
                                                LocalSongsHeroCard(
                                                    playlist = localSongsPlaylist,
                                                    isPlaying = playbackState.isPlaying,
                                                    playbackSource = playbackState.sourceLabel,
                                                    shape = heroPillShape(
                                                        index = 0,
                                                        count = heroCardCount,
                                                        hasItemsBelow = hasItemsBelow,
                                                    ),
                                                    onClick = { onOpenPlaylist(localSongsPlaylist.id) },
                                                    onPlay = {
                                                        musicPlayer.playQueue(
                                                            localSongsPlaylist.tracks.map(GeneratedTrack::toPlayableTrack),
                                                            startIndex = 0,
                                                            sourceLabel = localSongsPlaylist.title,
                                                            enableRadioContinuation = false,
                                                        )
                                                    },
                                                )
                                            }
                                        }
                                        if (showDownloadsCard) {
                                            Box(Modifier.weight(1f)) {
                                                DownloadsHeroCard(
                                                    downloadedCount = downloadedCount,
                                                    shape = heroPillShape(
                                                        index = if (localSongsPlaylist != null) 1 else 0,
                                                        count = heroCardCount,
                                                        hasItemsBelow = hasItemsBelow,
                                                    ),
                                                    onClick = viewModel::openDownloads,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (state.isGenerating) {
                            item(key = "generationProgress", contentType = "generationProgress") {
                                com.aniket.melodify.app.ui.common.GenerationProgressCard(message = state.generatingMessage)
                            }
                        }

                        if (state.justSavedBannerVisible) {
                            item(key = "banner") {
                                LaunchedEffect(state.justSavedBannerVisible) {
                                    kotlinx.coroutines.delay(3000)
                                    viewModel.dismissJustSavedBanner()
                                }
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        textContext.getString(R.string.pl_playlist_saved),
                                        modifier = Modifier.padding(14.dp),
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                            }
                        }

                        fun playlistGroupPosition(index: Int): GroupPosition = when {
                            hasHeroRow -> if (index == totalPlaylistCount - 1) GroupPosition.BOTTOM else GroupPosition.MIDDLE
                            else -> com.aniket.melodify.app.ui.common.groupPositionFor(index, totalPlaylistCount)
                        }

                        if (effectiveSpotify.isNotEmpty()) {
                            itemsIndexed(
                                items = effectiveSpotify,
                                key = { _, pl -> "sp_${pl.id}" },
                            ) { index, pl ->
                                Box(Modifier.animateItem()) {
                                    SpotifyPlaylistCard(
                                        playlist = pl,
                                        position = playlistGroupPosition(index),
                                        onClick = {
                                            val routeId = if (pl.id == "liked") "sp_liked" else "sp_${pl.id}"
                                            onOpenFeedPlaylist(routeId)
                                        },
                                    )
                                }
                            }
                        }

                        itemsIndexed(
                            items = filteredPlaylists,
                            key = { _, playlist -> "pl_${playlist.id}_${playlist.remotePlaylistId ?: "local"}" },
                        ) { index, playlist ->
                            val isNewest = playlist.id == state.newestId
                            val globalIndex = effectiveSpotify.size + index
                            Box(Modifier.animateItem()) {
                                PlaylistCard(
                                    playlist = playlist,
                                    isNewest = isNewest,
                                    position = playlistGroupPosition(globalIndex),
                                    isRegenerating = state.regeneratingId == playlist.id,
                                    currentTrack = playbackState.current,
                                    isPlaying = playbackState.isPlaying,
                                    playbackSource = playbackState.sourceLabel,
                                    onClick = {
                                        if (selectedPlaylists.isNotEmpty()) {
                                            selectedPlaylists = if (selectedPlaylists.contains(playlist.id)) selectedPlaylists - playlist.id else selectedPlaylists + playlist.id
                                        } else {
                                            onOpenPlaylist(playlist.id)
                                        }
                                    },
                                    onExport = { viewModel.openExportSheet(playlist.id) },
                                    onRename = { viewModel.requestRename(playlist.id) },
                                    onEditCover = { coverEditorPlaylistId = playlist.id },
                                    onTogglePin = { viewModel.togglePinned(playlist.id) },
                                    onDownload = { viewModel.downloadPlaylist(playlist.id) },
                                    onRegenerate = {
                                        viewModel.regenerate(playlist.id) { newId ->
                                            onOpenPlaylist(newId)
                                        }
                                    },
                                    onDelete = { viewModel.requestDelete(playlist.id) },
                                    onMakeLocal = { viewModel.makeLocal(playlist.id) },
                                    onPlay = {
                                        musicPlayer.playQueue(
                                            playlist.tracks.map(GeneratedTrack::toPlayableTrack),
                                            startIndex = 0,
                                            sourceLabel = playlist.title,
                                        )
                                    },
                                    isSelected = selectedPlaylists.contains(playlist.id),
                                    onLongClick = {
                                        selectedPlaylists = if (selectedPlaylists.contains(playlist.id)) selectedPlaylists - playlist.id else selectedPlaylists + playlist.id
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        if (showMultipleDeleteConfirm) {
            AlertDialog(
                onDismissRequest = { showMultipleDeleteConfirm = false },
                title = { Text(stringResource(R.string.pl_delete_multi_title)) },
                text = { Text(stringResource(R.string.pl_delete_multi_text, selectedPlaylists.size)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            viewModel.deleteMultiple(selectedPlaylists)
                            selectedPlaylists = setOf()
                            showMultipleDeleteConfirm = false
                        }
                    ) {
                        Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showMultipleDeleteConfirm = false }) { Text(stringResource(R.string.common_cancel)) }
                },
            )
        }

        state.toastMessage?.let { msg ->
            LaunchedEffect(msg) {
                kotlinx.coroutines.delay(3000)
                viewModel.dismissToast()
            }
            Surface(
                shape = ExpressivePillShape,
                color = MaterialTheme.colorScheme.inverseSurface,
                modifier = Modifier.align(Alignment.BottomCenter)
                    .padding(bottom = FloatingNavDefaults.contentBottomPadding() + 12.dp),
            ) {
                Text(msg, color = MaterialTheme.colorScheme.inverseOnSurface, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
            }
        }
    }

    // ── Export bottom sheet (§4.6) ──
    state.exportSheetForPlaylistId?.let { id ->
        ExportBottomSheet(
            onDismiss = viewModel::dismissExportSheet,
            onSaveCsv = { viewModel.exportSave(id, ExportFormat.CSV) },
            onSaveM3u = { viewModel.exportSave(id, ExportFormat.M3U) },
            onShareCsv = { viewModel.exportShare(id, ExportFormat.CSV) },
            onShareM3u = { viewModel.exportShare(id, ExportFormat.M3U) },
        )
    }

    // ── Delete confirm dialog ──
    if (state.deleteConfirmForPlaylistId != null) {
        AlertDialog(
            onDismissRequest = viewModel::dismissDeleteConfirm,
            title = { Text(stringResource(R.string.pl_delete_single_title)) },
            text = { Text(stringResource(R.string.pl_delete_undone)) },
            confirmButton = { TextButton(onClick = viewModel::confirmDelete) { Text(stringResource(R.string.common_delete)) } },
            dismissButton = { TextButton(onClick = viewModel::dismissDeleteConfirm) { Text(stringResource(R.string.common_cancel)) } },
        )
    }

    // ── Delete-scrobble authorization-required dialog ──
    if (state.createDialogVisible) {
        var title by remember(state.createDialogVisible) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = viewModel::dismissCreateDialog,
            title = { Text(stringResource(R.string.pl_create_title)) },
            text = {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.pl_name_label)) },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(onClick = { viewModel.createCustomPlaylist(title) }, enabled = title.isNotBlank()) { Text(stringResource(R.string.common_create)) }
            },
            dismissButton = { TextButton(onClick = viewModel::dismissCreateDialog) { Text(stringResource(R.string.common_cancel)) } },
        )
    }

    state.renamePlaylistId?.let { playlistId ->
        val playlist = state.playlists.firstOrNull { it.id == playlistId }
        var title by remember(playlistId) { mutableStateOf(playlist?.title.orEmpty()) }
        AlertDialog(
            onDismissRequest = viewModel::dismissRename,
            title = { Text(stringResource(R.string.pl_rename_title)) },
            text = {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.pl_name_label)) },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(onClick = { viewModel.renamePlaylist(title) }, enabled = title.isNotBlank()) { Text(stringResource(R.string.common_rename)) }
            },
            dismissButton = { TextButton(onClick = viewModel::dismissRename) { Text(stringResource(R.string.common_cancel)) } },
        )
    }

    coverEditorPlaylistId?.let { playlistId ->
        state.playlists.firstOrNull { it.id == playlistId }?.let { playlist ->
            AlertDialog(
                onDismissRequest = { coverEditorPlaylistId = null },
                title = { Text(stringResource(R.string.pl_cover_title)) },
                text = {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        PlaylistCover(playlist = playlist, modifier = Modifier.size(132.dp), cornerRadius = 26.dp)
                        Spacer(Modifier.height(16.dp))
                        Text(
                            if (playlist.customCoverUri.isNullOrBlank()) {
                                stringResource(R.string.pl_cover_auto_desc)
                            } else {
                                stringResource(R.string.pl_cover_custom_desc)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            coverPickerPlaylistId = playlist.id
                            coverEditorPlaylistId = null
                            com.aniket.melodify.app.ui.common.launchSafely(coverPicker, arrayOf("image/*"), context)
                        },
                    ) {
                        Text(if (playlist.customCoverUri.isNullOrBlank()) stringResource(R.string.pl_choose_image) else stringResource(R.string.pl_change_image))
                    }
                },
                dismissButton = {
                    Row {
                        if (!playlist.customCoverUri.isNullOrBlank()) {
                            TextButton(
                                onClick = {
                                    viewModel.setCustomCover(playlist.id, null)
                                    coverEditorPlaylistId = null
                                },
                            ) { Text(stringResource(R.string.pl_use_automatic)) }
                        }
                        TextButton(onClick = { coverEditorPlaylistId = null }) { Text(stringResource(R.string.common_done)) }
                    }
                },
            )
        }
    }

    if (state.deleteScrobbleAuthRequired) {
        AlertDialog(
            onDismissRequest = viewModel::dismissDeleteScrobbleAuthRequired,
            title = { Text(stringResource(R.string.pl_scrobble_auth_title)) },
            text = { Text(stringResource(R.string.pl_scrobble_auth_text)) },
            confirmButton = { TextButton(onClick = viewModel::dismissDeleteScrobbleAuthRequired) { Text(stringResource(R.string.pl_scrobble_auth_ok)) } },
        )
    }

    // ── Shared track context menu (§1.7) ──
    menuTarget?.let { (playlistId, track) ->
        TrackContextMenuSheet(
            target = TrackMenuTarget.Track(track.name, track.artist, track.url),
            capabilities = TrackMenuCapabilities(showDeleteScrobble = true),
            playbackSourceLabel = state.playlists.firstOrNull { it.id == playlistId }?.title ?: "Playlists",
            onDismiss = { menuTarget = null },
            onDeleteScrobble = { name, artist -> viewModel.deleteScrobble(name, artist) },
            onRefreshArtwork = { viewModel.refreshArtwork(track.name, track.artist) },
        )
    }
}

private fun SavedPlaylist.matchesPlaylistSearch(query: String): Boolean =
    query.isBlank() ||
        title.contains(query, ignoreCase = true) ||
        tracks.any { t ->
            t.name.contains(query, ignoreCase = true) ||
                t.artist.contains(query, ignoreCase = true)
        }

// Direct Android ports from the user-supplied BitChord-main.zip; see
// sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/screens/{LibraryScreen,HomeScreen}.kt
// and ui/replay/ReplayCard.kt. SavedPlaylist callbacks, device stats, and Android
// resources remain Melodify's; upstream account and platform hosts are not copied.
private data class LibraryDesignLink(val title: String, val icon: ImageVector, val onClick: () -> Unit)

@Composable
private fun LibraryLinkList(links: List<LibraryDesignLink>) {
    Column(Modifier.padding(top = 4.dp, bottom = 22.dp)) {
        links.forEachIndexed { index, link ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 54.dp)
                    .clickable { link.onClick() }
                    .padding(horizontal = 4.dp),
            ) {
                Icon(
                    imageVector = link.icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.size(LINK_ICON_SIZE),
                )
                Spacer(Modifier.width(LINK_ICON_GAP))
                Text(
                    text = link.title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .6f),
                    modifier = Modifier.size(20.dp),
                )
            }
            if (index < links.lastIndex) {
                HorizontalDivider(
                    modifier = Modifier.padding(start = 4.dp + LINK_ICON_SIZE + LINK_ICON_GAP),
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outline,
                )
            }
        }
    }
}

private val LINK_ICON_SIZE = 24.dp
private val LINK_ICON_GAP = 16.dp


private val SHELF_CARD_WIDTH = 150.dp
private val LIBRARY_GRID_SPACING = 12.dp
private const val LIBRARY_ROW_MAX_ITEMS = 5

/** BitChord PlaylistShelf + LibraryGridShelf: creation actions lead an empty shelf
 *  and trail saved/pinned cards when there are playlists. */
@Composable
private fun PlaylistShelf(
    saved: List<SavedPlaylist>,
    moreCount: Int,
    onPlaylist: (SavedPlaylist) -> Unit,
    onNewPlaylist: () -> Unit,
    onImportSpotifyPlaylist: () -> Unit,
    onShowAll: () -> Unit,
    onImportCsv: () -> Unit,
) {
    val creationCards: @Composable () -> Unit = {
        Row(horizontalArrangement = Arrangement.spacedBy(LIBRARY_GRID_SPACING)) {
            NewShelfCard(
                icon = Icons.Rounded.Add,
                label = "New playlist",
                subtitle = "Saved on this device",
                onClick = onNewPlaylist,
            )
            NewShelfCard(
                icon = Icons.Rounded.Download,
                label = "Import Spotify",
                subtitle = "From a playlist link",
                onClick = onImportSpotifyPlaylist,
                logo = R.drawable.bit_chord_spotify_import,
            )
        }
    }
    val hasPlaylists = saved.isNotEmpty()
    val visibleItems = saved.take((LIBRARY_ROW_MAX_ITEMS - 1).coerceAtLeast(0))
    Column(Modifier.padding(bottom = 26.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Playlists", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            TextButton(onClick = onImportCsv) { Text("Import CSV") }
            if (moreCount + 1 > LIBRARY_ROW_MAX_ITEMS) TextButton(onClick = onShowAll) { Text("Show all") }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(LIBRARY_GRID_SPACING)) {
            if (!hasPlaylists) item(key = "leading") { creationCards() }
            items(visibleItems, key = { "playlist:${it.id}" }) { playlist ->
                Column(Modifier.width(SHELF_CARD_WIDTH).clickable { onPlaylist(playlist) }) {
                    PlaylistCover(playlist, Modifier.fillMaxWidth().aspectRatio(1f))
                    Spacer(Modifier.height(10.dp))
                    Text(playlist.title, style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (hasPlaylists) item(key = "trailing") { creationCards() }
        }
    }
}

@Composable
private fun NewShelfCard(
    icon: ImageVector,
    label: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier.width(SHELF_CARD_WIDTH),
    /** A full-colour mark drawn in place of [icon], for a card that stands for a brand. */
    logo: Int? = null,
) {
    Column(
        modifier = modifier.clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            if (logo != null) {
                // The mark is a disc with the bars cut out, so tinting it
                // leaves the bars clear: white on dark, black on light.
                Icon(
                    painter = painterResource(logo),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.size(44.dp),
                )
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(34.dp),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}


@Composable
private fun LibraryListeningCard(totals: LibraryListeningTotals?, onClick: () -> Unit) {
    val firstDate = remember(totals?.firstListenMs) {
        totals?.firstListenMs?.let { SimpleDateFormat("MM/yy", Locale.getDefault()).format(Date(it)) }
    }
    ReplayCreditCard(
        label = "Minutes listened",
        value = totals?.let { java.text.NumberFormat.getIntegerInstance().format(it.timeMs / 60_000L) } ?: "—",
        detail = totals?.let { "${java.text.NumberFormat.getIntegerInstance().format(it.plays)} plays · All time" },
        holder = "Melodify listener",
        memberSince = firstDate,
        modifier = Modifier.widthIn(max = 372.dp).fillMaxWidth(),
        onClick = onClick,
    )
}

@Composable
private fun ReplayCreditCard(
    label: String,
    value: String,
    detail: String?,

    /** Whose card it is. Empty falls back to the localized listener label. */
    holder: String,
    /** `MM/YY`, or null when there is nothing to date it from. */
    memberSince: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .aspectRatio(CARD_RATIO)
            .shadow(16.dp, CardShape, clip = false)
            .clip(CardShape)
            .clickable(onClick = onClick),
    ) {
        // Android adapter for the upstream mesh: static radial spots avoid
        // a continuous render loop in the Library and do not alter playback.
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            drawRect(Color(0xFF424819))
            drawRect(Brush.radialGradient(listOf(Color(0xFF805106), Color.Transparent),
                center = Offset(size.width * 0.67f, size.height * 0.45f), radius = size.width))
            drawRect(Brush.radialGradient(listOf(Color(0xFF9B771E), Color.Transparent),
                center = Offset(size.width * 0.9f, 0f), radius = size.width * 0.70f))
        }
        // Deepened towards the foot, where the embossed lines are: the mesh is
        // built to be bright and those lines are pale, and without this the
        // cardholder name lands on whichever blob happened to drift under it.
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.0f to Color.Black.copy(alpha = 0.18f),
                        0.55f to Color.Black.copy(alpha = 0.30f),
                        1.0f to Color.Black.copy(alpha = 0.55f),
                    ),
                ),
        )

        Column(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 16.dp)) {
            // The two things a card says about itself, at the two corners a card
            // says them from: what it is on the left, whose it is on the right.
            // The wordmark that used to sit here is gone — the logo says it, and
            // saying it twice on an object this small is the difference between
            // a card and an advert.
            Row(verticalAlignment = Alignment.Top) {
                Text(
                    text = "YOUR LISTENING EXPERIENCE",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.W700,
                    letterSpacing = 1.4.sp,
                    lineHeight = 13.sp,
                    color = Color.White.copy(alpha = 0.72f),
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(10.dp))
                Icon(
                    imageVector = Icons.Rounded.MusicNote,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(width = 34.dp, height = 22.dp),
                )
            }

            Spacer(Modifier.weight(1f))

            Text(
                text = value,
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontSize = 27.sp,
                    lineHeight = 30.sp,
                    fontWeight = FontWeight.W800,
                    brush = PolishedInk,
                    shadow = EmbossShadow,
                ),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = label.uppercase(Locale.ROOT),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.W700,
                letterSpacing = 1.8.sp,
                color = Color.White.copy(alpha = 0.65f),
            )

            // Weighted either side rather than pinned to the foot, so the figure
            // sits where a card's number sits — across the middle — instead of
            // leaving the whole upper half of a full-width card empty.
            Spacer(Modifier.weight(0.85f))
            Row(verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f)) {
                    Embossed(
                        text = holder.ifBlank { "MELODIFY LISTENER" }
                            .uppercase(Locale.getDefault()),
                        size = 13.sp,
                    )
                    if (detail != null) {
                        Text(
                            text = detail,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.6f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (memberSince != null) {
                    Spacer(Modifier.width(10.dp))
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = "FIRST LISTEN",
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 7.sp,
                            lineHeight = 8.sp,
                            letterSpacing = 0.8.sp,
                            color = Color.White.copy(alpha = 0.55f),
                            // Both lines to the right edge, not just the block.
                            // Column alignment places the text *box*; inside it
                            // the two lines still set from the left, which left
                            // "MEMBER / SINCE" hanging a few pixels off the date
                            // under it — the one misalignment on the card that
                            // catches the eye every time.
                            textAlign = TextAlign.End,
                        )
                        Embossed(text = memberSince, size = 12.sp)
                    }
                }
            }
        }
    }
}

/**
 * A line pressed into the card rather than printed on it.
 *
 * Monospaced and widely tracked because that is what a card embosser produces —
 * fixed-pitch dies on a fixed-pitch wheel — and it is more of the recognition
 * than the shadow is. The shadow supplies the rest: dark, offset down, under a
 * fill that is brightest at the top edge, which is a raised surface lit from
 * above.
 */
@Composable
private fun Embossed(text: String, size: TextUnit) {
    Text(
        text = text,
        style = TextStyle(
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.W600,
            fontSize = size,
            letterSpacing = 1.6.sp,
            brush = PolishedInk,
            shadow = EmbossShadow,
        ),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

private val PolishedInk = Brush.verticalGradient(
    listOf(Color(0xFFFFFFFF), Color(0xFFF3F4F8), Color(0xFFC9CCD6)),
)

/** What makes the fill above read as raised rather than merely pale. */
private val EmbossShadow = Shadow(
    color = Color(0x99000000),
    offset = Offset(0f, 2.5f),
    blurRadius = 4f,
)

private val CardShape = RoundedCornerShape(20.dp)

/** 85.6mm × 54mm, which is what makes the shape read as a card. */
private const val CARD_RATIO = 1.586f
