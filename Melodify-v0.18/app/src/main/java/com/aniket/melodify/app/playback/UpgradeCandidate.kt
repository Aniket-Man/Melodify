package com.aniket.melodify.app.playback

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

internal const val UPGRADE_DURATION_TOLERANCE_SEC = 35
internal const val UPGRADE_DURATION_ATTEMPTS = 3

/** Both durations known and more than [toleranceSec] apart means a different edit. */
internal fun durationCompatible(
    expectedSec: Int?,
    candidateSec: Int?,
    toleranceSec: Int = UPGRADE_DURATION_TOLERANCE_SEC,
): Boolean {
    if (expectedSec == null || candidateSec == null || expectedSec <= 0 || candidateSec <= 0) return true
    return kotlin.math.abs(expectedSec - candidateSec) <= toleranceSec
}

/**
 * Asks [resolve] for the next stream, skipping URLs already rejected for
 * duration or quality. Stops when a suitable match is found, the resolver is exhausted, or
 * [maxAttempts] is reached. A blank or repeated URL ends the walk.
 */
internal suspend fun <T> selectDurationCompatibleUpgrade(
    expectedSec: Int?,
    maxAttempts: Int = UPGRADE_DURATION_ATTEMPTS,
    toleranceSec: Int = UPGRADE_DURATION_TOLERANCE_SEC,
    urlOf: (T) -> String,
    durationSecOf: (T) -> Int?,
    onRejected: (T) -> Unit = {},
    accepts: (T) -> Boolean = { true },
    resolve: suspend (excludedUrls: Set<String>) -> T?,
): T? {
    val excluded = LinkedHashSet<String>()
    repeat(maxAttempts) {
        val candidate = resolve(excluded) ?: return null
        val compatible = durationCompatible(expectedSec, durationSecOf(candidate), toleranceSec)
        if (compatible && accepts(candidate)) return candidate
        if (!compatible) onRejected(candidate)
        val url = urlOf(candidate)
        if (url.isBlank() || !excluded.add(url)) return null
    }
    return null
}

/** Resolve independent providers together without preferring a lossy result just because it arrived first. */
internal suspend fun <T : Any> selectParallelQualityCandidate(
    preferred: suspend () -> T?,
    alternative: suspend () -> T?,
    preferredIsFinal: (T) -> Boolean,
    alternativeIsBetter: (preferred: T, alternative: T) -> Boolean,
): T? = coroutineScope {
    suspend fun resolve(block: suspend () -> T?): T? = try {
        block()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        null
    }
    val primary = async { resolve(preferred) }
    val fallback = async { resolve(alternative) }
    try {
        val best = primary.await()
        if (best != null && preferredIsFinal(best)) return@coroutineScope best
        val other = fallback.await() ?: return@coroutineScope best
        if (best == null || alternativeIsBetter(best, other)) other else best
    } finally {
        fallback.cancel()
    }
}
