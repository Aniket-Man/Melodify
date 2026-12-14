package com.aniket.melodify.app.data.local

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class CacheStoragePolicyTest {
    @After
    fun restoreDefaultLimit() {
        CacheStoragePolicy.setLimitMb(CacheStoragePolicy.DEFAULT_LIMIT_MB)
        CacheStoragePolicy.setArtworkCacheBytes(0L)
    }

    @Test
    fun defaultBudgetsAreIndependent() {
        val expectedBytes = CacheStoragePolicy.DEFAULT_LIMIT_MB * CacheStoragePolicy.MEGABYTE_BYTES

        assertEquals(100L * CacheStoragePolicy.MEGABYTE_BYTES, CacheStoragePolicy.imageCacheBytes(lowRamDevice = false))
        assertEquals(expectedBytes - 100L * CacheStoragePolicy.MEGABYTE_BYTES, CacheStoragePolicy.streamCacheLimitBytes())
    }

    @Test
    fun artworkUsageDoesNotReduceAudioAllocation() {
        CacheStoragePolicy.setLimitMb(512)
        CacheStoragePolicy.setArtworkCacheBytes(180L * CacheStoragePolicy.MEGABYTE_BYTES)

        assertEquals(
            412L * CacheStoragePolicy.MEGABYTE_BYTES,
            CacheStoragePolicy.streamCacheLimitBytes(),
        )
    }

    @Test
    fun lowRamImageBudgetIsCapped() {
        CacheStoragePolicy.setLimitMb(CacheStoragePolicy.MAX_LIMIT_MB)

        assertEquals(64L * MEBIBYTE, CacheStoragePolicy.imageCacheBytes(lowRamDevice = true))
    }

    private companion object {
        const val MEBIBYTE = 1024L * 1024L
    }
}
