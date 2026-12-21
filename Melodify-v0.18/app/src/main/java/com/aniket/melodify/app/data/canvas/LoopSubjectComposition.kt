package com.aniket.melodify.app.data.canvas

import kotlin.math.abs

/** Coordinates in the upright source frame; not tied to the device's screen aspect. */
data class LoopRegion(val left: Float = 0f, val top: Float = 0f, val right: Float = 1f, val bottom: Float = 1f) {
    val width get() = right - left
    val height get() = bottom - top
    val center get() = LoopFocus((left + right) / 2, (top + bottom) / 2)
    fun union(other: LoopRegion) = LoopRegion(minOf(left, other.left), minOf(top, other.top),
        maxOf(right, other.right), maxOf(bottom, other.bottom))
    fun valid() = listOf(left, top, right, bottom).all { it.isFinite() && it in 0f..1f } && width > 0f && height > 0f
}

/** Only remove an edge that is consistently dark in visible frames; a fade or
 * a dark scene alone cannot shrink the active picture. */
internal fun stableContentBounds(frames: List<LoopRegion>): LoopRegion {
    if (frames.size < 3) return LoopRegion()
    fun inset(values: List<Float>): Float {
        val ordered = values.sorted()
        val value = ordered[(ordered.size * .10f).toInt()]
        return if (value >= .025f) value else 0f
    }
    return LoopRegion(inset(frames.map { it.left }), inset(frames.map { it.top }),
        1f-inset(frames.map { 1f-it.right }), 1f-inset(frames.map { 1f-it.bottom }))
}

internal data class LoopSubject(val region: LoopRegion, val confidence: Float)

/** Short-lived, anonymous tracks. Prominence and persistence dominate movement.
 * No biometric identity recognition: a cut resets the observations. */
internal class LoopSubjectTracker {
    private data class Track(val region: LoopRegion, val hits: Int, val score: Float)
    private var tracks = emptyList<Track>()
    private var previous: LoopRegion? = null
    var primary: LoopRegion? = null
        private set
    fun update(subjects: List<LoopSubject>, cut: Boolean): LoopRegion? {
        if (cut) { tracks = emptyList(); previous = null; primary = null }
        val old = tracks.toMutableList()
        tracks = subjects.filter { it.region.valid() && it.confidence >= .4f }.map { s ->
            val r = s.region
            val match = old.minByOrNull { abs(it.region.center.x-r.center.x)+abs(it.region.center.y-r.center.y) }
                ?.takeIf { abs(it.region.center.x-r.center.x)+abs(it.region.center.y-r.center.y) < .16f &&
                    r.height / it.region.height in .5f..2f }
            if (match != null) old.remove(match)
            val hits = (match?.hits ?: 0) + 1
            val area = kotlin.math.sqrt(r.width*r.height)
            val score = area * (.75f + .25f*s.confidence) * (1f + .06f*hits.coerceAtMost(8)) *
                (1f-.12f*abs(r.center.x-.5f))
            Track(r,hits,score)
        }.sortedByDescending { it.score }
        val best = tracks.firstOrNull() ?: return previous.also { if (it == null) primary = null; previous = null }
        val locked = primary?.center?.let { p -> tracks.firstOrNull {
            abs(it.region.center.x-p.x)+abs(it.region.center.y-p.y)<.12f && it.score >= best.score*.76f
        } } ?: best
        // Comparable co-leads are protected together, not averaged into an empty midpoint.
        val group = tracks.filter { it.score >= best.score*.78f && it.region.height >= best.region.height*.72f }
        val region = (group + locked).map { it.region }.reduce(LoopRegion::union)
        primary = locked.region
        previous = region
        return region
    }
}
