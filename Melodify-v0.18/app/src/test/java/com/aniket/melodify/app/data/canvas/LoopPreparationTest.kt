package com.aniket.melodify.app.data.canvas

import com.aniket.melodify.app.playback.MediaType
import com.aniket.melodify.app.playback.PlayableTrack
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LoopPreparationTest {
    @Test fun fiftySyntheticTimingAndSceneProfiles() {
        repeat(50) { seed ->
            val duration = listOf(6000L,8000L,10000L,15000L,20000L)[seed%5]
            val interval = 280L+seed*13L
            val windows = List(2) { j ->
                EditWindow(j*30000L,duration,.82f,.9f,List(48) { i ->
                    val wave = ((seed+i*7+j*11)%17)/100f
                    EditSample(i*(duration-1)/47,.75f+wave,.48f+wave,.86f,.83f,
                        j==1 && i==(10+seed%24),.45f+wave,.48f+wave)
                })
            }
            val edits = loopPlans(windows,duration,interval)
            assertThat(edits).isNotEmpty()
            for (plan in edits) {
                assertThat(plan.sumOf { it.length }).isEqualTo(duration)
                assertThat(plan.all { shot -> windows.any { w ->
                    shot.start>=w.start && shot.start+shot.length<=w.start+w.duration
                } }).isTrue()
                assertThat(plan.sortedBy { it.start }.zipWithNext().all { (a,b) ->
                    a.start+a.length+200<=b.start
                }).isTrue()
            }
        }
    }

    @Test fun progressivePlansKeepDurationAndRejectUnsafeShots() {
        fun window(at: Long, duration: Long) = EditWindow(at,duration,.8f,.8f,List(48) {
            EditSample(it*(duration-1)/47,.8f,.5f,.9f,.8f,false,.5f,.5f)
        })
        val windows = listOf(window(0,20000),window(30000,20000))
        val plans = loopPlans(windows,20000L,500L)
        assertThat(plans.map { it.size }).containsExactly(6,5,4,3,2).inOrder()
        for (plan in plans) {
            assertThat(plan.sumOf { it.length }).isEqualTo(20000L)
            assertThat(plan.all { it.length%500L==0L }).isTrue()
            assertThat(plan.sortedBy { it.start }.zipWithNext().all { (a,b) -> a.start+a.length+200<=b.start }).isTrue()
        }
        val tight = listOf(window(0,10000),window(30000,10000))
        assertThat(directLoop(tight,20000L,500L)).hasSize(2)
        assertThat(loopPlans(tight.map { w -> w.copy(samples=w.samples.map { it.copy(clippedFace=true) }) },20000L)).isEmpty()
    }

    @Test fun oneExtendedWindowSupportsFourCutsAndAnAlternate() {
        val window = EditWindow(40000L,30000L,.85f,.85f,List(48) {
            EditSample(it*29999L/47,.8f,.45f,.9f,.85f,false,.5f,.5f)
        })
        val first = directLoop(listOf(window),20000L,500L)
        val retry = directLoop(listOf(window),20000L,500L,first)
        assertThat(retry).isNotEqualTo(first)
        for (edit in listOf(first,retry)) {
            assertThat(edit).hasSize(4)
            assertThat(edit.sumOf { it.length }).isEqualTo(20000L)
            assertThat(edit.all { it.start>=40000L && it.start+it.length<=70000L }).isTrue()
            assertThat(edit.sortedBy { it.start }.zipWithNext().all { (a,b) -> a.start+a.length+200<=b.start }).isTrue()
        }
        val unsafe = window.copy(samples=window.samples.map { it.copy(clippedFace=true) })
        assertThat(directLoop(listOf(unsafe),20000L)).isEmpty()
    }
    @Test fun staleAutomaticClipsCannotShadowNewEdits() {
        val options = LoopFetchOptions()
        val keys = options.verifiedPlaybackKeys("song")
        assertThat(keys).doesNotContain(options.classicalCacheKey("song")+"|official-v8")
        assertThat(keys.none { it.contains("director-v9") }).isTrue()
        assertThat(keys.first()).isEqualTo("user|song")
    }

    @Test fun directorKeepsDurationAndAvoidsOverlappingOrDarkIntervals() {
        fun window(start: Long, light: Float) = EditWindow(start,20000,.85f,.85f,List(48) {
            EditSample(it*19999L/47,.8f,.45f,.9f,.85f,false,.5f,light)
        })
        for (ms in listOf(6000L,8000L,10000L,15000L,20000L)) {
            val edit = directLoop(listOf(window(0,.5f),window(24000,.5f),window(50000,0f)),ms,500)
            assertThat(edit.size).isIn(2..4)
            assertThat(edit.sumOf { it.length }).isEqualTo(ms)
            assertThat(edit.all { it.start < 50000 }).isTrue()
            assertThat(edit.sortedBy { it.start }.zipWithNext().all { (a,b) -> a.start+a.length <= b.start }).isTrue()
        }
        assertThat(directLoop(listOf(window(0,0f)),8000)).isEmpty()
    }
    @Test fun automaticClipsRequireNewProvenanceAndRejectAlternateVersions() {
        val options = LoopFetchOptions()
        val keys = options.verifiedPlaybackKeys("song")
        assertThat(keys.first()).isEqualTo("user|song")
        assertThat(keys.drop(1).all { it.endsWith("|official-v8") }).isTrue()
        assertThat(keys).doesNotContain(options.cacheKey("song"))
        fun accept(title: String, seconds: Long? = 180L) =
            com.aniket.melodify.app.data.video.acceptsLoopVersion(title, seconds, 180000L)
        assertThat(accept("Song (Official Video)")).isTrue()
        for (suffix in listOf("Remix", "fan edit", "lyrical", "sped up", "Visualizer", "Slowed + Reverb")) {
            assertThat(accept("Song $suffix")).isFalse()
        }
        assertThat(accept("Song", null)).isFalse()
        assertThat(accept("Song", 90L)).isFalse()
    }

    @get:Rule val folder = TemporaryFolder()

    private fun song(id: String) = PlayableTrack(id, "Artist", videoId = id)

    @Test fun localLookupPrioritizesExactAndCompatibleOlderClipsWithoutChangingQuality() {
        val key = "id|song"
        val options = LoopFetchOptions(quality = 1080, engine = LoopEngineMode.HYBRID)
        val keys = options.localCacheKeys(key)
        assertThat(keys.take(2)).containsExactly("user|$key", options.cacheKey(key)).inOrder()
        assertThat(keys).contains(options.classicalCacheKey(key) + "|ai-rank-v2|HYBRID")
        assertThat(keys).contains(options.classicalCacheKey(key))
        assertThat(keys.any { it.startsWith("mv-v") && !it.contains("|1080|") }).isFalse()
        assertThat(options.copy(source = LoopVideoSource.SAVED_ONLY).localCacheKeys(key))
            .containsExactly("user|$key", key).inOrder()
    }

    @Test fun publishedFramingReusesCompatibleSidecarButRejectsChangedBytes() {
        val clip = File(folder.root, "loop.mp4").apply { writeBytes(ByteArray(64)) }
        val plan = LoopFramingPlan(3000L, listOf(LoopFocusSample(0L, LoopFocus(.4f, .5f))),
            usable = true, analysisMode = "classic")
        LoopSceneAnalyzer.save(clip, plan)
        val sidecar = File(clip.path + ".frame-v9-classic")
        assertThat(sidecar.renameTo(File(clip.path + ".frame-v7-classic"))).isTrue()
        assertThat(LoopSceneAnalyzer.publishedFraming(clip, "hybrid")?.analysisMode).isEqualTo("classic")
        assertThat(LoopSceneAnalyzer.publishedFraming(clip, "hybrid")?.samples).isEqualTo(plan.samples)
        clip.appendBytes(byteArrayOf(1))
        assertThat(LoopSceneAnalyzer.publishedFraming(clip, "hybrid")).isNull()
    }

    @Test fun actualQueueBeforeRecommendationsExcludesCurrentDuplicatesAndNonSongs() {
        val queue = listOf(song("now"), song("podcast").copy(mediaType = MediaType.PODCAST_EPISODE),
            song("local").copy(playbackUrl = "file:///x.mp3"), song("A"), song("A"), song("B"),
            song("C"), song("D"), song("E"))
        val hints = listOf(song("B"), song("now"), song("F"), song("G"), song("H"), song("I"))
        val planned = planLoopPreparation(song("now"), queue, hints, LoopVideoSettings(prefetchCount = 3))
        assertThat(planned.map { it.videoId }).containsExactly("A", "B", "C", "F", "G", "H").inOrder()
    }

    @Test fun sourceAndPreparationPreferencesAreHonored() {
        val queue = listOf(song("queue"))
        val hints = listOf(song("recommendation"))
        assertThat(planLoopPreparation(null, queue, hints, LoopVideoSettings(source = LoopVideoSource.SAVED_ONLY))).isEmpty()
        assertThat(planLoopPreparation(null, queue, hints, LoopVideoSettings(prefetchEnabled = false)))
            .containsExactly(song("recommendation"))
        assertThat(planLoopPreparation(null, queue, hints, LoopVideoSettings(prefetchRecommendations = false)))
            .containsExactly(song("queue"))
    }

    @Test fun cancelledPreparationDoesNotSuppressFutureWork() = runTest {
        val attempts = LoopPreparationAttempts { 100L }
        val started = CompletableDeferred<Unit>()
        val job = launch {
            prepareLoopCandidates(listOf(song("A")), attempts, { it.title }, { true }) {
                started.complete(Unit)
                awaitCancellation()
            }
        }
        started.await()
        job.cancelAndJoin()
        assertThat(attempts.shouldTry("A")).isTrue()
        var calls = 0
        prepareLoopCandidates(listOf(song("A"), song("A")), attempts, { it.title }, { true }) {
            calls++
            true
        }
        assertThat(calls).isEqualTo(1)
        assertThat(attempts.shouldTry("A")).isFalse()
    }

    @Test fun failedAndCompletedWorkHasBoundedCooldown() {
        var now = 1L
        val attempts = LoopPreparationAttempts { now }
        attempts.finished("failed", false)
        attempts.finished("ready", true)
        now += 2 * 60_000L
        assertThat(attempts.shouldTry("failed")).isTrue()
        assertThat(attempts.shouldTry("ready")).isFalse()
        now += 8 * 60_000L
        assertThat(attempts.shouldTry("ready")).isTrue()
    }

    @Test fun trimProtectsActiveClipAndDeletesOnlyEvictedSidecars() {
        fun clip(name: String, stamp: Long) = File(folder.root, name).apply {
            writeBytes(ByteArray(64)); setLastModified(stamp)
        }
        val pinned = clip("pinned.mp4", 1_000)
        val old = clip("old.mp4", 2_000)
        val fresh = clip("fresh.mp4", 3_000)
        val oldPlan = File(folder.root, "old.mp4.frame-v6-hybrid").apply { writeText("test") }
        val pinnedPlan = File(folder.root, "pinned.mp4.frame-v6-hybrid").apply { writeText("test") }
        val partial = clip("pending.partial.mp4", 4_000)
        trimGeneratedLoopFiles(folder.root, 128, setOf(pinned, fresh))
        assertThat(pinned.exists()).isTrue()
        assertThat(pinnedPlan.exists()).isTrue()
        assertThat(fresh.exists()).isTrue()
        assertThat(partial.exists()).isTrue()
        assertThat(old.exists()).isFalse()
        assertThat(oldPlan.exists()).isFalse()
    }

    @Test fun cacheAccessPreservesContentTimestampAndFramingSidecar() {
        val old = File(folder.root, "old.mp4").apply { writeBytes(ByteArray(64)); setLastModified(1_000) }
        val newer = File(folder.root, "new.mp4").apply { writeBytes(ByteArray(64)); setLastModified(2_000) }
        val plan = File(folder.root, "old.mp4.frame-v7-hybrid").apply { writeText("frame data") }
        val contentTime = old.lastModified()
        touchLoopAccess(old, 3_000)
        assertThat(old.lastModified()).isEqualTo(contentTime)
        trimGeneratedLoopFiles(folder.root, 64, emptySet())
        assertThat(old.exists()).isTrue()
        assertThat(plan.exists()).isTrue()
        assertThat(newer.exists()).isFalse()
        trimGeneratedLoopFiles(folder.root, 0, emptySet())
        assertThat(File(old.path + ".access").exists()).isFalse()
        assertThat(plan.exists()).isFalse()
    }

    @Test fun sharedStorageLimitProtectsPlayingClipAcrossDirectories() {
        val internal = folder.newFolder("internal")
        val removable = folder.newFolder("removable")
        val active = File(internal, "active.mp4").apply { writeBytes(ByteArray(64)); setLastModified(1_000) }
        val oldest = File(removable, "unused.mp4").apply { writeBytes(ByteArray(64)); setLastModified(2_000) }
        val fresh = File(removable, "fresh.mp4").apply { writeBytes(ByteArray(64)); setLastModified(3_000) }
        trimGeneratedLoopFiles(listOf(internal, removable), 128, setOf(active))
        assertThat(active.exists()).isTrue()
        assertThat(oldest.exists()).isFalse()
        assertThat(fresh.exists()).isTrue()
    }
    @Test fun exactEvidenceReuseRespectsModePixelsAndBound() {
        val memo = LoopEvidenceMemo<Int>(2)
        val a = loopFrameEvidenceKey(intArrayOf(1,2),2,1,false)
        val b = loopFrameEvidenceKey(intArrayOf(1,2),2,1,true)
        val c = loopFrameEvidenceKey(intArrayOf(1,3),2,1,false)
        var calls = 0
        assertThat(memo.getOrCompute(a) { ++calls }).isEqualTo(1)
        assertThat(memo.getOrCompute(a) { ++calls }).isEqualTo(1)
        assertThat(memo.getOrCompute(b) { ++calls }).isEqualTo(2)
        assertThat(memo.getOrCompute(c) { ++calls }).isEqualTo(3)
        assertThat(memo.getOrCompute(a) { ++calls }).isEqualTo(4)
    }
    @Test fun previewRangeReuseCopiesExactOverlappingBytesAndEvicts() {
        val cache = LoopPreviewRangeCache(6)
        cache.put(10, byteArrayOf(1,2,3,4))
        val output = ByteArray(5)
        assertThat(cache.copyPrefix(12,output,1)).isEqualTo(2)
        assertThat(output.toList()).containsExactly(0.toByte(),3.toByte(),4.toByte(),0.toByte(),0.toByte()).inOrder()
        assertThat(cache.nextStart(8)).isEqualTo(10L)
        cache.put(20, byteArrayOf(5,6,7,8))
        assertThat(cache.copyPrefix(12,output,0)).isEqualTo(0)
        assertThat(cache.copyPrefix(20,output,0)).isEqualTo(4)
    }
    @Test fun experimentalDecoderNeverChangesDefaultOrSharesDecisionCache() {
        val defaults = LoopVideoSettings()
        val enabled = defaults.copy(experimentalHardwareAnalysis=true)
        assertThat(defaults.experimentalHardwareAnalysis).isFalse()
        assertThat(LoopVideoSettings.decode(enabled.encode())).isEqualTo(enabled)
        assertThat(enabled.fetchOptions.cacheKey("x")).isNotEqualTo(defaults.fetchOptions.cacheKey("x"))
        assertThat(enabled.fetchOptions.analysisKey("x","v")).isNotEqualTo(defaults.fetchOptions.analysisKey("x","v"))
    }
}
