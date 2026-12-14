package com.aniket.melodify.app.data.hybrid.bestpart

/** Shape consumed by the ported BitChord scorer; no dependency on another lyrics provider. */
internal data class BestPartLyric(val timeMs: Long, val text: String, val isGap: Boolean = text.isBlank())

/** Use the curve's own length until the playback stream reports its duration. */
internal fun playerBestPart(heat: Heatmap?, lines: List<BestPartLyric>, durationMs: Long): BestPartStart? {
    val effectiveDuration = durationMs.takeIf { it > 0L } ?: heat?.durationMs ?: 0L
    if (effectiveDuration < BestPart.MIN_SONG_MS) return null
    val usableHeat = heat?.takeIf {
        it.segmentMs in 1..60_000L && it.intensity.size in 10..512 &&
            it.intensity.all { marker -> marker.isFinite() && marker in 0f..1f }
    }
    return BestPart.pick(usableHeat, lines, effectiveDuration)
        .takeIf { it.source != BestPartStart.Source.FALLBACK && it.startMs in 1L until effectiveDuration }
}
