package com.aniket.melodify.app.data.video

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

/** Spacing of envelope samples; also the resolution of a measured offset. */
internal const val ALIGNMENT_HOP_MS = 50

private const val MIN_OVERLAP_MS = 20_000
private const val MIN_CORRELATION = 0.45f

/** Music repeats, so the best match must clearly beat the best match elsewhere. */
private const val MIN_PEAK_MARGIN = 1.15f
private const val PEAK_EXCLUSION_MS = 1_000
private const val MAX_HALF_DISAGREEMENT_MS = 150L

/**
 * Turns per-hop loudness into onsets: how sharply the sound got louder. Onsets
 * survive different masters and bitrates better than raw loudness does.
 */
internal fun onsetEnvelope(rms: FloatArray): FloatArray {
    val logEnergy = FloatArray(rms.size) { ln(1f + rms[it] * 1_000f) }
    return FloatArray(rms.size) { i ->
        if (i == 0) 0f else (logEnergy[i] - logEnergy[i - 1]).coerceAtLeast(0f)
    }
}

/**
 * Finds where [song] lines up inside [video]. The result is what to add to a song
 * position to get the matching video position, positive when the video has an
 * intro. Returns null unless one match clearly stands out, because no correction
 * is better than a wrong one.
 */
internal fun estimateVideoOffsetMs(song: FloatArray, video: FloatArray): Long? {
    val minOverlap = MIN_OVERLAP_MS / ALIGNMENT_HOP_MS
    if (song.size < minOverlap || video.size < minOverlap) return null

    val minLag = -(song.size - minOverlap)
    val maxLag = video.size - minOverlap
    return bestLag(minLag, maxLag) { lag ->
        val start = maxOf(0, -lag)
        val end = minOf(song.size, video.size - lag)
        correlation(song, start, video, start + lag, end - start)
    }?.times(ALIGNMENT_HOP_MS.toLong())
}

private inline fun bestLag(minLag: Int, maxLag: Int, score: (Int) -> Float): Int? {
    if (maxLag < minLag) return null
    val correlations = FloatArray(maxLag - minLag + 1) { index -> score(minLag + index) }
    val bestIndex = correlations.indices.maxByOrNull { correlations[it] } ?: return null
    val best = correlations[bestIndex]
    if (best < MIN_CORRELATION) return null

    val exclusion = PEAK_EXCLUSION_MS / ALIGNMENT_HOP_MS
    var runnerUp = 0f
    correlations.forEachIndexed { index, correlation ->
        if (abs(index - bestIndex) > exclusion) runnerUp = maxOf(runnerUp, correlation)
    }
    if (runnerUp > 0f && best / runnerUp < MIN_PEAK_MARGIN) return null
    return minLag + bestIndex
}

/**
 * Accepts the whole-song offset only if one half of the song independently lands
 * on it and neither half points elsewhere. A chance match on repeating music rarely
 * confirms itself this way, and a video re-edited partway through gets contradicted.
 * A half may find nothing at all, since official videos often replace part of the
 * song's opening with dialogue or footage sound.
 */
internal fun estimateConsistentVideoOffsetMs(song: FloatArray, video: FloatArray): Long? {
    val whole = estimateVideoOffsetMs(song, video) ?: return null
    val middle = song.size / 2
    val first = estimateVideoOffsetMs(song.copyOfRange(0, middle), video)
    // The second half starts later in the song, so its raw result includes that start time.
    val second = estimateVideoOffsetMs(song.copyOfRange(middle, song.size), video)
        ?.minus(middle.toLong() * ALIGNMENT_HOP_MS)
    val halves = listOfNotNull(first, second)
    val confirmed = halves.isNotEmpty() && halves.all { abs(it - whole) <= MAX_HALF_DISAGREEMENT_MS }
    return whole.takeIf { confirmed }
}

/** A later section may start at a different offset if the video has a cut or a scene. */
data class VideoSyncPoint(val songPositionMs: Long, val offsetMs: Long)

internal data class VideoSyncPosition(val positionMs: Long, val offsetMs: Long, val canAdvance: Boolean)

internal fun videoSyncPosition(
    songPositionMs: Long,
    initialOffsetMs: Long,
    points: List<VideoSyncPoint>,
): VideoSyncPosition {
    val offset = points.lastOrNull { it.songPositionMs <= songPositionMs }?.offsetMs ?: initialOffsetMs
    val target = songPositionMs + offset
    val next = points.firstOrNull { it.songPositionMs > songPositionMs }
    if (next != null && next.offsetMs < offset) {
        val resumePosition = next.songPositionMs + next.offsetMs
        if (target >= resumePosition) {
            // Those samples are missing from the video. Hold its last frame until the song catches up.
            return VideoSyncPosition((resumePosition - ALIGNMENT_HOP_MS).coerceAtLeast(0), offset, false)
        }
    }
    return VideoSyncPosition(target.coerceAtLeast(0), offset, target >= 0)
}

private const val WINDOW_HOPS = 8_000 / ALIGNMENT_HOP_MS
private const val STRIDE_HOPS = 4_000 / ALIGNMENT_HOP_MS
private const val MAX_EDIT_HOPS = 60_000 / ALIGNMENT_HOP_MS
private const val CUT_PROBE_HOPS = 2_000 / ALIGNMENT_HOP_MS
private const val OFFSET_AGREEMENT_HOPS = 150 / ALIGNMENT_HOP_MS

private data class AlignmentWindow(val start: Int, val lag: Int)

/**
 * Confirms offset changes in two successive windows before treating them as
 * edits. After a change, searches both sides for the cut within the sampled interval.
 */
internal fun estimateVideoSyncPoints(
    song: FloatArray,
    video: FloatArray,
    checkCancelled: () -> Unit = {},
): List<VideoSyncPoint> {
    val points = mutableListOf<VideoSyncPoint>()
    var current: AlignmentWindow? = null
    var candidate: AlignmentWindow? = null
    for (start in 0..song.size - WINDOW_HOPS step STRIDE_HOPS) {
        checkCancelled()
        val center = current?.lag ?: 0
        val lag = bestLag(
            maxOf(-start, center - MAX_EDIT_HOPS),
            minOf(video.size - start - WINDOW_HOPS, center + MAX_EDIT_HOPS),
        ) { correlation(song, start, video, start + it, WINDOW_HOPS) }
        if (lag == null) {
            candidate = null
            continue
        }
        val previous = current
        if (previous != null && abs(previous.lag - lag) <= OFFSET_AGREEMENT_HOPS) {
            current = AlignmentWindow(start, previous.lag)
            candidate = null
            continue
        }
        val confirmation = candidate
        if (confirmation == null || abs(confirmation.lag - lag) > OFFSET_AGREEMENT_HOPS) {
            candidate = AlignmentWindow(start, lag)
            continue
        }

        val boundary = if (previous == null) {
            0
        } else {
            val lastAccepted = (points.last().songPositionMs / ALIGNMENT_HOP_MS).toInt()
            locateEdit(song, video, previous, confirmation, lastAccepted + 1)
        }
        if (boundary != null) {
            points += VideoSyncPoint(boundary * ALIGNMENT_HOP_MS.toLong(), confirmation.lag * ALIGNMENT_HOP_MS.toLong())
            current = AlignmentWindow(start, confirmation.lag)
        }
        candidate = null
    }
    return points
}

private fun locateEdit(
    song: FloatArray,
    video: FloatArray,
    previous: AlignmentWindow,
    next: AlignmentWindow,
    minimumBoundary: Int,
): Int? {
    val cutLength = (previous.lag - next.lag).coerceAtLeast(0)
    val start = maxOf(minimumBoundary, previous.start, CUT_PROBE_HOPS + cutLength)
    val end = minOf(next.start + STRIDE_HOPS, song.size - CUT_PROBE_HOPS)
    var best: Int? = null
    var bestScore = Float.NEGATIVE_INFINITY
    for (boundary in start..end) {
        val left = boundary - cutLength - CUT_PROBE_HOPS
        val leftScore = correlation(song, left, video, left + previous.lag, CUT_PROBE_HOPS)
        val rightScore = correlation(song, boundary, video, boundary + next.lag, CUT_PROBE_HOPS)
        if (leftScore >= MIN_CORRELATION && rightScore >= MIN_CORRELATION && leftScore + rightScore > bestScore) {
            best = boundary
            bestScore = leftScore + rightScore
        }
    }
    return best
}

/** Pearson correlation of two equal-length windows. */
private fun correlation(song: FloatArray, start: Int, video: FloatArray, videoStart: Int, count: Int): Float {
    if (count <= 0 || videoStart < 0 || videoStart + count > video.size) return 0f
    var sumSong = 0f
    var sumVideo = 0f
    var sumProducts = 0f
    var sumSongSquares = 0f
    var sumVideoSquares = 0f
    for (i in 0 until count) {
        val a = song[start + i]
        val b = video[videoStart + i]
        sumSong += a
        sumVideo += b
        sumProducts += a * b
        sumSongSquares += a * a
        sumVideoSquares += b * b
    }
    val covariance = sumProducts - sumSong * sumVideo / count
    val varianceSong = (sumSongSquares - sumSong * sumSong / count).coerceAtLeast(0f)
    val varianceVideo = (sumVideoSquares - sumVideo * sumVideo / count).coerceAtLeast(0f)
    val denominator = sqrt(varianceSong * varianceVideo)
    return if (denominator > 0f) (covariance / denominator).coerceIn(-1f, 1f) else 0f
}
