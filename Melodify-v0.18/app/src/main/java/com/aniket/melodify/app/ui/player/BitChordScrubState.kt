package com.aniket.melodify.app.ui.player

import kotlin.math.roundToInt

internal fun scrubFillFraction(positionMs: Long, durationMs: Long): Float =
    if (durationMs > 0) (positionMs.coerceIn(0, durationMs).toDouble() / durationMs).toFloat() else 0f

internal fun scrubSeekMs(fraction: Float, durationMs: Long): Long {
    if (!fraction.isFinite() || durationMs <= 0) return 0
    return (fraction.coerceIn(0f, 1f).toDouble() * durationMs).toLong().coerceIn(0, durationMs)
}

/** The canvas still tracks each tick; text only changes when its printed seconds do. */
internal data class ScrubClock(val elapsedSeconds: Long, val remainingSeconds: Long?)

internal fun scrubClock(positionMs: Long, durationMs: Long): ScrubClock {
    val position = positionMs.coerceIn(0, durationMs.coerceAtLeast(0))
    return ScrubClock(position / 1000, durationMs.takeIf { it > 0 }?.let { (it - position) / 1000 })
}

/** Keep accessibility announcements steady while retaining precise setProgress actions. */
internal fun scrubAccessibilityFraction(value: Float): Float =
    if (value.isFinite()) (value.coerceIn(0f, 1f) * 100).roundToInt() / 100f else 0f

/** Rearm only after moving clearly before the section, not on a clock wobble at its start. */
internal fun bitChordRewoundBeforeHighlight(positionMs: Long, highlightStartMs: Long): Boolean =
    positionMs >= 0L && highlightStartMs >= 1_500L && positionMs < highlightStartMs - 1_500L
