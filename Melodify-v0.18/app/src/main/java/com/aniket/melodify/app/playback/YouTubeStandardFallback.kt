package com.aniket.melodify.app.playback

import kotlinx.coroutines.CancellationException

/** Never resolve a competing provider when the chosen YouTube source succeeded. */
internal suspend fun <T : Any> resolveYouTubeThenFallback(
    youtube: suspend () -> T,
    fallback: suspend () -> T?,
): T = try {
    youtube()
} catch (failure: CancellationException) {
    throw failure
} catch (failure: Exception) {
    val alternative = try {
        fallback()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (secondary: Exception) {
        if (secondary !== failure) failure.addSuppressed(secondary)
        null
    }
    alternative ?: throw failure
}
