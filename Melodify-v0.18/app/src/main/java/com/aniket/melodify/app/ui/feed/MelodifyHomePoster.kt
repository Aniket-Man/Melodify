package com.aniket.melodify.app.ui.feed

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aniket.melodify.app.data.music.YouTubeMusicTrack
import com.aniket.melodify.app.ui.common.ArtworkImage
import com.aniket.melodify.app.ui.player.BlurTransformation

// Body of the photo-release branch of BitChord TopPicksShelf.kt (TopPickCard,
// ReleaseArt, and CardCaption), adapted to Melodify's track and image loader.
// The original project license and attribution are in third_party/HYBRID-SOURCES.md.
private const val PosterRatio = 0.75f
private const val PosterFractionOfContent = 0.66f
private val PosterShape = RoundedCornerShape(12.dp)
private val PosterEyebrow = Color.White.copy(alpha = 0.62f)

@Composable
internal fun MelodifyHomePosters(tracks: List<YouTubeMusicTrack>, onPlay: (YouTubeMusicTrack) -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Top Picks for You", modifier = Modifier.padding(horizontal = 18.dp), style = MaterialTheme.typography.titleLarge)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val posterWidth = ((maxWidth - 36.dp) * PosterFractionOfContent).coerceIn(1.dp, 310.dp)
            LazyRow(
                contentPadding = PaddingValues(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(tracks, key = { it.videoId }, contentType = { "top_pick_poster" }) { track ->
                    Box(
                        modifier = Modifier.width(posterWidth)
                            .aspectRatio(PosterRatio)
                            .clip(PosterShape)
                            .border(1.dp, Color.White.copy(alpha = 0.17f), PosterShape)
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable(onClickLabel = "Play ${track.title}", onClick = { onPlay(track) }),
                    ) {
                        PosterReleaseArt(track, Modifier.fillMaxSize())
                        PosterCaption(
                            eyebrow = track.artist,
                            title = track.title,
                            subtitle = "Quick Picks",
                            modifier = Modifier.align(Alignment.BottomStart),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PosterReleaseArt(track: YouTubeMusicTrack, modifier: Modifier) {
    val blur = remember { listOf(BlurTransformation(radius = 18, maxDimension = 112)) }
    Box(modifier.background(Color.Black)) {
        ArtworkImage(
            name = track.title,
            artist = track.artist,
            embeddedUrl = track.artworkUrl,
            fallbackIcon = Icons.Rounded.MusicNote,
            transformations = blur,
            decodeSizePx = 150,
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.42f),
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0.6f to Color.Black.copy(alpha = 0.08f),
                    1f to Color.Black.copy(alpha = 0.38f),
                ),
            ),
        )
        ArtworkImage(
            name = track.title,
            artist = track.artist,
            embeddedUrl = track.artworkUrl,
            fallbackIcon = Icons.Rounded.MusicNote,
            modifier = Modifier.fillMaxWidth().aspectRatio(1f)
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithCache {
                    val fade = Brush.verticalGradient(0.78f to Color.Black, 1f to Color.Transparent)
                    onDrawWithContent {
                        drawContent()
                        drawRect(fade, blendMode = BlendMode.DstIn)
                    }
                },
        )
    }
}

@Composable
private fun PosterCaption(eyebrow: String, title: String, subtitle: String, modifier: Modifier) {
    Column(modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
        if (eyebrow.isNotBlank()) {
            Text(
                text = eyebrow,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 16.sp),
                color = PosterEyebrow,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium.copy(
                fontSize = 17.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold,
            ),
            color = Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (subtitle.isNotBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 16.sp),
                color = Color.White.copy(alpha = 0.86f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
