package com.aniket.melodify.app.data.canvas

import com.aniket.melodify.app.data.hybrid.bestpart.BestPart
import com.aniket.melodify.app.data.hybrid.bestpart.BestPartLyric
import com.aniket.melodify.app.data.hybrid.bestpart.BestPartStart
import com.aniket.melodify.app.data.hybrid.bestpart.Heatmap
import kotlin.math.abs
import kotlin.math.sqrt

internal data class LoopAnchor(val startMs: Long, val relevance: Float)

/** Diverse candidates in video time; a heat peak and repeated chorus near each other
 * represent the same candidate, not extra downloads. Fixed points are estimates. */
internal fun chooseLoopAnchors(
    heat: Heatmap?, lyrics: List<BestPartLyric>, totalMs: Long, introOffsetMs: Long,
    durationMs: Long, mode: LoopSearchMode,
): List<LoopAnchor> {
    val first = chooseLoopAnchor(heat, lyrics, totalMs, introOffsetMs, durationMs) ?: return emptyList()
    val maxStart = totalMs - durationMs
    val minGap = minOf(durationMs, (maxStart / mode.candidateLimit).coerceAtLeast(1_000L))
    val result = mutableListOf<LoopAnchor>()
    fun add(time: Long, relevance: Float) {
        val t = time.coerceIn(0L, maxStart)
        if (result.size < mode.candidateLimit && result.none { abs(it.startMs - t) < minGap })
            result += LoopAnchor(t, relevance.coerceIn(0f, 1f))
    }
    val timed = lyrics.filter { !it.isGap && it.timeMs >= 0L && it.timeMs + introOffsetMs in 0L..totalMs }
        .sortedBy { it.timeMs }
    val videoLyrics = timed.map { BestPartLyric(it.timeMs + introOffsetMs, it.text, it.isGap) }
    val relevance = when (BestPart.pick(heat, videoLyrics, totalMs).source) {
        BestPartStart.Source.HEATMAP -> 1f
        BestPartStart.Source.LYRICS -> .85f
        BestPartStart.Source.FALLBACK -> .35f
    }
    add(first, relevance)
    val keys = timed.map { it.text.lowercase().filter(Char::isLetterOrDigit) }
    val counts = keys.filter { it.length >= 4 }.groupingBy { it }.eachCount()
    val highest = counts.values.maxOrNull() ?: 0
    val choruses = if (highest >= 2) keys.indices.filter { counts[keys[it]] == highest }
        .map { timed[it].timeMs + introOffsetMs - 250L } else emptyList()
    choruses.firstOrNull { time -> result.none { abs(it.startMs - time.coerceIn(0L, maxStart)) < minGap } }
        ?.let { add(it, .85f) }
    if (heat != null && heat.segmentMs > 0) {
        val n = heat.intensity.size
        val peaks = (1 until (n - 1)).filter { i ->
            heat.intensity[i] >= heat.intensity[i - 1] && heat.intensity[i] >= heat.intensity[i + 1] &&
                i * heat.segmentMs in 5_000L..maxStart
        }.sortedByDescending { i ->
            val local = (maxOf(0, i - 6)..minOf(n - 1, i + 6)).map { heat.intensity[it] }.average()
            heat.intensity[i] - local
        }
        val heatStarts = peaks.map { it * heat.segmentMs - durationMs / 4 }
        heatStarts.firstOrNull { time -> result.none { abs(it.startMs - time.coerceIn(0L, maxStart)) < minGap } }
            ?.let { add(it, .75f) }
        choruses.forEach { add(it, .85f) }
        heatStarts.forEach { add(it, .75f) }
    } else choruses.forEach { add(it, .85f) }
    listOf(.60, .20, .80, .40).forEach { add((totalMs * it).toLong(), .35f) }
    (0..10).forEach { add(totalMs * it / 10, .25f) }
    return result
}

/** Scores use observable frame features, not artist identity or a subjective AI aesthetic prediction. */
internal data class LoopVisualMetrics(
    val composition: Float, val visualQuality: Float, val motion: Float,
    val crop: Float, val seam: Float, val visibleRatio: Float, val cutRatio: Float,
) {
    fun rank(relevance: Float): Float = (
        seam * .30f + composition * .20f + visualQuality * .15f +
            motion * .15f + relevance * .05f + crop * .15f -
            cutRatio * .18f - (1f - visibleRatio) * .35f
        ).coerceIn(0f, 1f)
}
internal data class LoopBoundaryFrame(val timeMs: Long, val signature: FloatArray,
    val neighbor: FloatArray? = null, val histogram: FloatArray? = null)
internal data class LoopBoundary(val offsetMs: Long, val durationMs: Long, val similarity: Float)

/** Compare normalized structure AND absolute brightness, so a dark frame isn't a
 * false match for a bright version of the same shape. */
internal fun loopFrameSimilarity(a: FloatArray, b: FloatArray): Float {
    if (a.isEmpty() || a.size != b.size) return 0f
    val am = a.average()
    val bm = b.average()
    var dot = 0.0
    var av = 0.0
    var bv = 0.0
    var difference = 0.0
    for (i in a.indices) {
        val x = a[i] - am
        val y = b[i] - bm
        dot += x * y
        av += x * x
        bv += y * y
        difference += abs(a[i] - b[i])
    }
    val absolute = (1.0 - difference / a.size / 255.0).coerceIn(0.0, 1.0)
    val correlation = if (av > 1.0 && bv > 1.0) (dot / sqrt(av * bv)).coerceIn(0.0, 1.0) else absolute
    return (.6 * correlation + .4 * absolute).toFloat().coerceIn(0f, 1f)
}

/** Search only INWARD, never outside the bytes already downloaded. Preserve the
 * chosen duration to within 800 ms, and prefer the untrimmed clip on a tie. */
internal fun chooseLoopBoundary(
    starts: List<LoopBoundaryFrame>, ends: List<LoopBoundaryFrame>, durationMs: Long,
    optimize: Boolean,
): LoopBoundary {
    val nominal = LoopBoundary(0L, durationMs, 0f)
    if (starts.isEmpty() || ends.isEmpty()) return nominal
    val first = starts.minBy { it.timeMs }
    val last = ends.maxBy { it.timeMs }
    fun similarity(a: LoopBoundaryFrame, b: LoopBoundaryFrame): Float {
        val basic = loopFrameSimilarity(a.signature,b.signature)
        val structure = structuralSimilarity(a.signature,b.signature)
        // Keep the old pure similarity contract for simple callers/tests.
        if (a.histogram == null || b.histogram == null) return .65f*basic+.35f*structure
        val color = 1f-histogramDistance(a.histogram,b.histogram)
        val velocity = seamVelocity(a.signature,a.neighbor,b.neighbor,b.signature)
        return .30f*basic+.35f*structure+.15f*color+.20f*velocity
    }
    val baseline = similarity(first,last)
    if (!optimize) return nominal.copy(similarity = baseline)
    var best = nominal.copy(similarity = baseline)
    var bestValue = baseline
    for (a in starts) for (b in ends) {
        val length = (b.timeMs + 1 - a.timeMs).coerceAtMost(durationMs)
        val trim = durationMs - length
        if (a.timeMs < 0 || length < 3_000 || trim !in 0L..800L) continue
        val similarity = similarity(a, b)
        val value = similarity - trim.toFloat() / 800f * .08f
        if (value > bestValue + .035f) {
            bestValue = value
            best = LoopBoundary(a.timeMs, length, similarity)
        }
    }
    return best
}

internal data class LoopCandidateDecision(val startMs: Long, val durationMs: Long, val score: Float)
