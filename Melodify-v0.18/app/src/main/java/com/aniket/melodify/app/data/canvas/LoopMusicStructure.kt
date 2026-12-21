package com.aniket.melodify.app.data.canvas

import kotlin.math.abs
import kotlin.math.sqrt

/** A half-second chroma/energy observation, with silence excluded from repetition. */
internal data class LoopMusicFrame(val timeMs: Long, val chroma: FloatArray, val energy: Float)
internal data class LoopMusicHint(val timeMs: Long, val confidence: Float)

/** PyChorus-inspired time-lag search; rolling diagonal sums avoid a quadratic
 * matrix allocation and reject trivially repeating silent/constant frames. */
internal fun repeatedMusicHints(frames: List<LoopMusicFrame>, durationMs: Long,
    checkCancelled: () -> Unit = {}): List<LoopMusicHint> {
    if (frames.size < 24 || frames.size > 720 || durationMs <= 0) return emptyList()
    val step = frames.zipWithNext().map { (a,b) -> b.timeMs-a.timeMs }.sorted().let { it[it.size/2] }
    if (step !in 400L..600L || frames.zipWithNext().any { (a,b) -> abs(b.timeMs-a.timeMs-step)>100 }) return emptyList()
    val window = (durationMs / step).toInt().coerceIn(12,32)
    if (frames.size < window*2) return emptyList()
    val peak = frames.maxOf { it.energy }.coerceAtLeast(.00001f)
    val floor = maxOf(.0001f, peak*.035f)
    val best = FloatArray(frames.size-window+1)
    fun similarity(a: LoopMusicFrame,b: LoopMusicFrame): Float {
        if (a.energy < floor || b.energy < floor || a.chroma.size!=12 || b.chroma.size!=12) return 0f
        var dot=0f; var aa=0f; var bb=0f
        for (k in 0 until 12) {
            dot+=a.chroma[k]*b.chroma[k]; aa+=a.chroma[k]*a.chroma[k]; bb+=b.chroma[k]*b.chroma[k]
        }
        if (aa<.00001f || bb<.00001f) return 0f
        return (dot/sqrt(aa*bb)).coerceIn(0f,1f) * (.8f+.2f*minOf(a.energy,b.energy)/maxOf(a.energy,b.energy))
    }
    // Compare parallel non-overlapping sections, not adjacent frames of one chord.
    for (lag in window..frames.size-window) {
        checkCancelled()
        var rolling=0f
        val scores=FloatArray(frames.size-lag) { i -> similarity(frames[i],frames[i+lag]) }
        for (i in scores.indices) {
            rolling+=scores[i]
            if(i>=window) rolling-=scores[i-window]
            if(i+1<window) continue
            val a=i+1-window; val b=a+lag
            val score=rolling/window
            best[a]=maxOf(best[a],score); best[b]=maxOf(best[b],score)
        }
    }
    val hints=mutableListOf<LoopMusicHint>()
    val variations=FloatArray(best.size) { i ->
        val section=frames.subList(i,i+window)
        val changes=section.zipWithNext().map { (a,b) -> 1f-similarity(a,b) }
        changes.average().toFloat()
    }
    for (i in best.indices.sortedByDescending { best[it] * (.70f+.30f*variations[it].coerceIn(0f,1f)) }) {
        if (best[i]<.78f || variations[i]<.035f) continue
        val time=frames[i].timeMs
        if (hints.any { abs(it.timeMs-time)<durationMs }) continue
        // Repetition is evidence of a hook, not proof that this is a chorus.
        hints+=LoopMusicHint(time,(.60f+.36f*best[i]).coerceIn(0f, .96f))
        if(hints.size>=12) break
    }
    return hints
}
