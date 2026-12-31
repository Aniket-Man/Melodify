package com.aniket.melodify.app.data.canvas

import kotlin.math.abs

internal data class EditShot(val start: Long, val length: Long)
internal data class EditSample(
    val at: Long, val face: Float, val movement: Float, val visibility: Float,
    val quality: Float, val cut: Boolean, val x: Float, val luma: Float,
    val clippedFace: Boolean = false,
)
internal data class EditWindow(val start: Long, val duration: Long, val rank: Float,
    val dance: Float, val samples: List<EditSample>)

/** Select complete intervals, scoring every join including the wrap back to frame zero. */
internal fun directLoop(windows: List<EditWindow>, duration: Long, beat: Long = 0, avoid: List<EditShot> = emptyList(),
    maxShots: Int = 4): List<EditShot> =
    loopPlans(windows,duration,beat,avoid,maxShots).firstOrNull().orEmpty()

internal fun loopPlans(windows: List<EditWindow>, duration: Long, beat: Long = 0,
    avoid: List<EditShot> = emptyList(), maxShots: Int = 6): List<List<EditShot>> {
    if (duration !in 6000L..20000L) return emptyList()
    val usable = windows.filter { w ->
        w.start >= 0 && w.duration > 0 && w.samples.size >= 8 && w.rank.isFinite() &&
            w.samples.zipWithNext().all { (a,b) -> a.at < b.at }
    }
    if (usable.isEmpty()) return emptyList()
    val preferred = when {
        duration >= 18000 && usable.size >= 2 -> 6
        duration >= 15000 && usable.size >= 2 -> 5
        duration >= 15000 -> 4
        duration >= 9500 -> 3
        else -> 2
    }
    return (minOf(preferred,maxShots) downTo 2).mapNotNull { count ->
        planCount(usable,duration,beat,avoid,count).ifEmpty { null }
    }
}

private fun planCount(usable: List<EditWindow>, duration: Long, beat: Long,
    avoid: List<EditShot>, count: Int): List<EditShot> {
    val boundaries = (0..count).map { index ->
        val point = duration * index / count
        if (index == 0 || index == count || beat !in 250L..1000L) point
        else ((point + beat/2)/beat)*beat
    }
    data class Pick(val shot: EditShot, val first: EditSample, val last: EditSample, val score: Float)
    val candidates = boundaries.zipWithNext().mapIndexed { index, (a,b) ->
        val length = b-a
        usable.flatMap { w ->
            val possible = w.samples.map { it.at } + (w.duration-length) +
                w.samples.filter { it.cut }.map { it.at-length }
            possible.distinct().mapNotNull { start ->
                if (start < 0 || start+length > w.duration) return@mapNotNull null
                val frames = w.samples.filter { it.at in start until start+length }
                if (frames.size < 3 || frames.any { it.clippedFace || it.luma < .025f || !it.quality.isFinite() }) return@mapNotNull null
                val internalCuts = frames.drop(1).count { it.cut }
                if (internalCuts > maxOf(1,(length/2400).toInt()) || frames.drop(1).any { it.cut && minOf(it.at-start,start+length-it.at)<450 }) return@mapNotNull null
                val score = frames.map { f ->
                    val dance = f.movement * (.70f+.30f*w.dance)
                    val performance = if (index%2 == 0) .7f*f.face+.3f*dance else .3f*f.face+.7f*dance
                    .26f*w.rank+.29f*f.quality+.18f*f.visibility+.27f*performance
                }.average().toFloat() - internalCuts*.065f +
                    (if (frames.first().cut) .035f else 0f) -
                    .025f*(frames.first().movement+frames.last().movement)
                if (!score.isFinite() || score < .30f) return@mapNotNull null
                Pick(EditShot(w.start+start,length),frames.first(),frames.last(),score)
            }.sortedByDescending { it.score }
        }
    }
    fun join(a: Pick,b: Pick) = abs(a.last.x-b.first.x)*.12f + abs(a.last.luma-b.first.luma)*.13f
    data class Path(val picks: List<Pick>, val score: Float)
    var beam = listOf(Path(emptyList(),0f))
    for (choices in candidates) {
        beam = beam.flatMap { path ->
            choices.mapNotNull { pick ->
                val s = pick.shot
                if (path.picks.any { (old) -> old.start < s.start+s.length+200 && s.start < old.start+old.length+200 })
                    return@mapNotNull null
                val penalty = path.picks.lastOrNull()?.let { previous ->
                    val gap = abs(previous.shot.start-s.start)
                    val similar = abs(previous.first.x-pick.first.x)<.06f &&
                        abs(previous.first.luma-pick.first.luma)<.06f &&
                        abs(previous.first.movement-pick.first.movement)<.1f
                    join(previous,pick) + (if (gap < maxOf(s.length,previous.shot.length)+1500L) .025f else 0f) +
                        (if (similar) .012f else 0f)
                } ?: 0f
                Path(path.picks+pick,path.score+pick.score-penalty)
            }
        }.sortedByDescending { it.score }.take(64)
        if (beam.isEmpty()) return emptyList()
    }
    val best = beam.filter { path ->
        join(path.picks.last(),path.picks.first()) <= .12f &&
            (avoid.isEmpty() || path.picks.any { p -> avoid.none { abs(it.start-p.shot.start) < 600L } })
    }.maxByOrNull { it.score-2*join(it.picks.last(),it.picks.first()) } ?: return emptyList()
    val baseline = usable.first().samples.map { .29f*it.quality+.18f*it.visibility+
        .27f*(it.face+it.movement)*.5f+.26f*usable.first().rank }.average()
    if (best.score/count + .075f < baseline || join(best.picks.last(),best.picks.first()) > .12f) return emptyList()
    return best.picks.map { it.shot }
}
