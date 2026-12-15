package com.aniket.melodify.app.ui.feed.cards

import android.provider.Settings
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.aniket.melodify.app.data.audiobook.Audiobook
import com.aniket.melodify.app.ui.audiobook.AudiobookBrowseCover
import com.aniket.melodify.app.ui.common.LocalAmbientAnimationsActive
import kotlinx.coroutines.delay
import kotlin.random.Random

private val featuredClassics = listOf(
    "200" to "Alice’s Adventures in Wonderland",
    "254" to "Pride and Prejudice",
    "4135" to "The Adventures of Sherlock Holmes",
    "332" to "The Wonderful Wizard of Oz",
    "5618" to "The Time Machine",
    "449" to "Treasure Island",
    "56" to "The Secret Garden",
    "140" to "A Christmas Carol",
).map { (id, title) -> Audiobook(id = "lv-$id", title = title, author = "", language = "en") }

@Composable
internal fun AudiobookHeroBackground(
    active: Boolean,
    softened: Boolean,
    scrollOffsetY: () -> Float,
) {
    val context = LocalContext.current
    val reduceMotion = remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
    val ambientActive = LocalAmbientAnimationsActive.current
    var start by remember { mutableIntStateOf(if (reduceMotion) 0 else Random.nextInt(featuredClassics.size)) }
    LaunchedEffect(active, ambientActive, reduceMotion) {
        if (active && ambientActive && !reduceMotion) {
            while (true) {
                delay(16_000)
                start = (start + 3) % featuredClassics.size
            }
        }
    }

    val background = MaterialTheme.colorScheme.background
    val tint = MaterialTheme.colorScheme.primaryContainer
    val heroHeight = 320.dp
    Box(
        Modifier
            .fillMaxWidth()
            .height(heroHeight)
            .clipToBounds()
            .clearAndSetSemantics {}
            .graphicsLayer {
                val distance = (scrollOffsetY().coerceAtLeast(0f) * .7f).coerceAtMost(size.height)
                translationY = -distance
                alpha = (1f - distance / size.height.coerceAtLeast(1f)).coerceIn(0f, 1f)
            }
            .background(Brush.verticalGradient(listOf(tint, background))),
    ) {
        Crossfade(
            targetState = start,
            animationSpec = tween(if (reduceMotion) 0 else 480),
            label = "featured-audiobook-covers",
            modifier = Modifier.fillMaxSize().then(if (softened) Modifier.blur(5.dp) else Modifier),
        ) { first ->
            BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                val coverWidth = (maxWidth / 4.25f).coerceIn(54.dp, 142.dp)
                Row(
                    modifier = Modifier.fillMaxWidth().graphicsLayer { translationY = 6.dp.toPx() },
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    repeat(4) { index ->
                        val book = featuredClassics[(first + index) % featuredClassics.size]
                        AudiobookBrowseCover(
                            book,
                            Modifier.width(coverWidth).aspectRatio(2f / 3f).graphicsLayer {
                                rotationZ = if (index % 2 == 0) -9f else 8f
                                translationY = (if (index % 2 == 0) 40.dp else 61.dp).toPx()
                            },
                        )
                    }
                }
            }
        }
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0f to background.copy(alpha = .53f),
                    .30f to background.copy(alpha = .36f),
                    .61f to background.copy(alpha = .55f),
                    1f to background,
                ),
            ),
        )
    }
}
