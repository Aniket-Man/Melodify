package com.aniket.melodify.app.data.hybrid

import com.aniket.melodify.app.data.local.*

fun main() {
    var checks = 0
    fun verify(ok: Boolean) { check(ok) { "Check ${checks + 1} failed" }; checks++ }
    val target = TrackMatcher.Target("Heeriye", "Jasleen Royal", 194)
    val correct = RecordingCandidate("Heeriye (Official Audio)", "Jasleen Royal, Arijit Singh", "3:14")
    val remix = correct.copy(title = "Heeriye (Remix)")
    val wrongArtist = correct.copy(artist = "Another Singer")
    val preview = correct.copy(durationText = "0:30")
    verify(RecordingMatcher.bestAlternative(target, listOf(remix, wrongArtist, preview, correct)) == correct)
    verify(RecordingMatcher.bestAlternative(target, listOf(remix)) == null)
    verify(RecordingMatcher.bestAlternative(target, listOf(wrongArtist)) == null)
    verify(RecordingMatcher.bestAlternative(target, listOf(preview)) == null)
    verify(RecordingMatcher.bestAlternative(target, listOf(correct.copy(durationText = null))) == null)
    verify(RecordingMatcher.bestAlternative(target.copy(durationSec = null), listOf(correct)) == null)
    verify(RecordingMatcher.bestAlternative(target.copy(artist = ""), listOf(correct)) == null)
    verify(RecordingMatcher.bestAlternative(target, listOf(correct.copy(isVideo = true))) == null)
    verify(CacheStoragePolicy.streamCacheLimitBytes() == 200_000_000L)
    verify(CacheStoragePolicy.imageCacheBytes(false) == 100_000_000L)
    verify(CacheStoragePolicy.imageCacheBytes(true) == 64L * 1024 * 1024)
    CacheStoragePolicy.setArtworkCacheBytes(90_000_000L)
    verify(CacheStoragePolicy.streamCacheLimitBytes() == 200_000_000L)
    CacheStoragePolicy.setLimitMb(128)
    verify(CacheStoragePolicy.streamCacheLimitBytes() + CacheStoragePolicy.imageCacheBytes(false) == 128_000_000L)
    CacheStoragePolicy.setLimitMb(512)
    verify(CacheStoragePolicy.streamCacheLimitBytes() == 412_000_000L)
    CacheStoragePolicy.setLimitMb(300)
    val now = 170_000_000_000L
    verify(isExpiredCacheTouch(now - STREAM_CACHE_TTL_MS, now))
    verify(!isExpiredCacheTouch(now - STREAM_CACHE_TTL_MS + 1, now))
    verify(!isExpiredCacheTouch(now + 1000L, now))
    verify(!isExpiredCacheTouch(0L, now))
    println("$checks integration smoke checks passed: recording matching, independent cache budgets, age expiry boundaries.")
}
