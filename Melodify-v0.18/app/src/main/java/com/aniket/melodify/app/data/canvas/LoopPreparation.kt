package com.aniket.melodify.app.data.canvas

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import com.aniket.melodify.app.playback.MediaType
import com.aniket.melodify.app.playback.PlayableTrack
import com.aniket.melodify.app.playback.isLocalTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The visible recommendation feed can offer already-discovered candidates without
 * issuing new recommendation requests from the playback service. */
internal object LoopRecommendationHints {
    private val mutable = MutableStateFlow<List<PlayableTrack>>(emptyList())
    val tracks = mutable.asStateFlow()

    fun publish(tracks: List<PlayableTrack>) {
        mutable.value = tracks.filter(::canPrepareLoop)
            .distinctBy { it.videoId }.take(12)
    }
}

internal fun canPrepareLoop(track: PlayableTrack): Boolean =
    track.mediaType == MediaType.SONG && !track.isLocalTrack() &&
        !track.videoId.isNullOrBlank() && track.title.isNotBlank() && track.artist.isNotBlank()

/** An actual queue item always wins over a recommendation for the same recording. */
internal fun planLoopPreparation(
    current: PlayableTrack?,
    upcoming: List<PlayableTrack>,
    recommended: List<PlayableTrack>,
    settings: LoopVideoSettings,
): List<PlayableTrack> {
    if (settings.source == LoopVideoSource.SAVED_ONLY) return emptyList()
    val excluded = mutableSetOf<String>()
    current?.videoId?.let(excluded::add)
    fun available(tracks: List<PlayableTrack>) =
        tracks.asSequence().filter(::canPrepareLoop).filter { excluded.add(requireNotNull(it.videoId)) }
    val queued = if (settings.prefetchEnabled) available(upcoming).take(settings.prefetchCount).toList() else emptyList()
    val recommendations = if (settings.prefetchRecommendations) available(recommended).take(3).toList() else emptyList()
    return queued + recommendations
}

internal fun safeToPrepareLoops(context: Context): Boolean {
    val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    if (power?.isPowerSaveMode == true) return false
    if (Build.VERSION.SDK_INT >= 29 && power != null &&
        power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) return false
    val activity = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    val memory = ActivityManager.MemoryInfo()
    activity?.getMemoryInfo(memory)
    if (memory.lowMemory) return false
    return context.cacheDir.usableSpace > 256L * 1024L * 1024L
}

/** Bounded cooldowns suppress repeated recommendations but never mark cancelled work as ready. */
internal class LoopPreparationAttempts(private val clock: () -> Long) {
    private val deadlines = LinkedHashMap<String, Long>(128, .75f, true)
    fun shouldTry(key: String): Boolean = (deadlines[key] ?: 0L) <= clock()
    fun finished(key: String, ready: Boolean) {
        deadlines[key] = clock() + if (ready) 10 * 60_000L else 2 * 60_000L
        if (deadlines.size > 128) deadlines.remove(deadlines.entries.first().key)
    }
}

internal suspend fun prepareLoopCandidates(
    tracks: List<PlayableTrack>,
    attempts: LoopPreparationAttempts,
    attemptKey: (PlayableTrack) -> String,
    allowed: () -> Boolean,
    prepare: suspend (PlayableTrack) -> Boolean,
) {
    for (track in tracks) {
        currentCoroutineContext().ensureActive()
        if (!allowed()) return
        val key = attemptKey(track)
        if (!attempts.shouldTry(key)) continue
        val ready = try {
            prepare(track)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        // Cancelled generations must never suppress the next queue's work.
        currentCoroutineContext().ensureActive()
        attempts.finished(key, ready)
        delay(750)
    }
}
