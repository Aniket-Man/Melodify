package com.aniket.melodify.app.data.local

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Coordinates the separate reserved on-disk budgets under a total user-selected cap. */
object CacheStoragePolicy {
    const val MEGABYTE_BYTES = 1_000_000L
    const val DEFAULT_LIMIT_MB = 300
    const val MIN_LIMIT_MB = 128
    const val MAX_LIMIT_MB = 4000
    private val configuredLimitMb = AtomicInteger(DEFAULT_LIMIT_MB)
    private val streamLimitListener = AtomicReference<((Long) -> Unit)?>(null)

    fun setLimitMb(limitMb: Int) {
        val safeLimit = limitMb.coerceIn(MIN_LIMIT_MB, MAX_LIMIT_MB)
        if (configuredLimitMb.getAndSet(safeLimit) != safeLimit) notifyStreamLimitChanged()
    }

    fun totalLimitBytes(): Long = configuredLimitMb.get().toLong() * MEGABYTE_BYTES

    private fun artworkBudgetBytes(): Long = minOf(100L * MEGABYTE_BYTES, totalLimitBytes() / 3)

    /** Keep the artwork allocation independent of current audio usage. */
    fun imageCacheBytes(lowRamDevice: Boolean): Long {
        val reserved = artworkBudgetBytes()
        return if (lowRamDevice) minOf(reserved, LOW_RAM_IMAGE_CACHE_BYTES) else reserved
    }

    fun streamCacheLimitBytes(): Long = totalLimitBytes() - artworkBudgetBytes()

    /** Existing usage callers remain source-compatible; artwork usage no longer trims audio. */
    @Suppress("UNUSED_PARAMETER")
    fun setArtworkCacheBytes(bytes: Long) = Unit

    /** Registers the single playback cache and immediately gives it its current share. */
    fun setStreamLimitListener(listener: ((Long) -> Unit)?) {
        streamLimitListener.set(listener)
        listener?.invoke(streamCacheLimitBytes())
    }

    private fun notifyStreamLimitChanged() {
        streamLimitListener.get()?.invoke(streamCacheLimitBytes())
    }

    private const val LOW_RAM_IMAGE_CACHE_BYTES = 64L * 1024 * 1024
}
