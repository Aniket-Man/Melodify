package com.aniket.melodify.app.ui.support

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

// Compatibility wrappers for the artwork and player sizing; no support or donation prompts.
internal data class SupportPromptUiState(val artworkVisible: Boolean)
internal val LocalSupportPrompt = staticCompositionLocalOf<SupportPromptUiState?> { null }

@Composable
@Suppress("UNUSED_PARAMETER")
internal fun SupportPromptHost(
    artworkVisible: Boolean,
    content: @Composable () -> Unit,
) = content()

@Composable
@Suppress("UNUSED_PARAMETER")
internal fun SupportPromptArtwork(
    modifier: Modifier = Modifier,
    accent: Color = MaterialTheme.colorScheme.primary,
    content: @Composable () -> Unit,
) {
    Box(modifier) { content() }
}
