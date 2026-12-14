package com.aniket.melodify.app.ui.feed

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.aniket.melodify.app.R
import com.aniket.melodify.app.data.music.YouTubeMusicTrack
import com.aniket.melodify.app.ui.common.ArtworkImage
import com.aniket.melodify.app.ui.common.ExpressiveGroupTrackRow
import com.aniket.melodify.app.ui.common.groupPositionFor
import com.aniket.melodify.app.util.ArtistHelper

private const val HOME_PREVIEW_SIZE = 4

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeRecommendationShelf(
    title: String,
    subtitle: String?,
    tracks: List<YouTubeMusicTrack>,
    playingVideoId: String?,
    onPlay: (YouTubeMusicTrack) -> Unit,
    onMenu: (YouTubeMusicTrack) -> Unit,
    onTrackLongClick: (YouTubeMusicTrack) -> Unit,
    onAddToQueue: () -> Unit,
    onSectionLongClick: () -> Unit,
    onTrackVisible: ((YouTubeMusicTrack) -> Unit)? = null,
) {
    var showAll by rememberSaveable { mutableStateOf(false) }
    val preview = tracks.take(HOME_PREVIEW_SIZE)
    FeedSectionHeader(
        title = title,
        subtitle = subtitle,
        onActionClick = if (tracks.size > preview.size) ({ showAll = true }) else null,
        onAddToQueueClick = onAddToQueue,
        onLongClick = onSectionLongClick,
    )
    Column(
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        preview.forEachIndexed { index, track ->
            RecommendationTrackRow(track, index, preview.size, playingVideoId, onPlay, onMenu, onTrackLongClick,
                onTrackVisible = onTrackVisible)
        }
    }

    if (showAll) {
        ModalBottomSheet(
            onDismissRequest = { showAll = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            FeedSectionHeader(title = title, onAddToQueueClick = onAddToQueue)
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                itemsIndexed(tracks) { index, track ->
                    RecommendationTrackRow(
                        track = track,
                        index = index,
                        count = tracks.size,
                        playingVideoId = playingVideoId,
                        onPlay = {
                            showAll = false
                            onPlay(it)
                        },
                        onMenu = {
                            showAll = false
                            onMenu(it)
                        },
                        onLongClick = {
                            showAll = false
                            onTrackLongClick(it)
                        },
                        onTrackVisible = onTrackVisible,
                    )
                }
            }
        }
    }
}

@Composable
internal fun RecommendationTrackRow(
    track: YouTubeMusicTrack,
    index: Int,
    count: Int,
    playingVideoId: String?,
    onPlay: (YouTubeMusicTrack) -> Unit,
    onMenu: (YouTubeMusicTrack) -> Unit,
    onLongClick: (YouTubeMusicTrack) -> Unit,
    modifier: Modifier = Modifier,
    onTrackVisible: ((YouTubeMusicTrack) -> Unit)? = null,
) {
    val artist = ArtistHelper.primaryArtist(track.artist)
    val artworkSize = 48.dp
    val artworkSizePx = with(LocalDensity.current) { artworkSize.roundToPx() }
    ExpressiveGroupTrackRow(
        title = track.title,
        subtitle = artist,
        position = groupPositionFor(index, count),
        modifier = modifier.trackHomeRecommendation(track, onTrackVisible),
        isPlaying = track.videoId == playingVideoId,
        onClick = { onPlay(track) },
        onLongClick = { onLongClick(track) },
        contentPadding = PaddingValues(start = 8.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        leading = {
            ArtworkImage(
                name = track.title,
                artist = artist,
                embeddedUrl = track.artworkUrl,
                fallbackIcon = Icons.Rounded.MusicNote,
                modifier = Modifier.size(artworkSize).clip(RoundedCornerShape(8.dp)),
                decodeSizePx = artworkSizePx,
            )
        },
        trailing = {
            IconButton(onClick = { onMenu(track) }, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.feed_more_cd, track.title))
            }
        },
    )
}

internal fun Modifier.trackHomeRecommendation(
    track: YouTubeMusicTrack,
    onVisible: ((YouTubeMusicTrack) -> Unit)?,
): Modifier {
    if (onVisible == null) return this
    return onVisibilityChanged(minDurationMs = 400, minFractionVisible = 0.6f) { visible ->
        if (visible) onVisible(track)
    }
}
