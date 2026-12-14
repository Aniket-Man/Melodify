package com.aniket.melodify.app.data.local

internal const val STREAM_CACHE_TTL_MS = 24L * 60 * 60 * 1000

/** A missing or future touch time must not cause accidental deletion. */
internal fun isExpiredCacheTouch(lastTouchedMs: Long, nowMs: Long): Boolean =
    lastTouchedMs > 0L && nowMs >= lastTouchedMs && nowMs - lastTouchedMs >= STREAM_CACHE_TTL_MS
