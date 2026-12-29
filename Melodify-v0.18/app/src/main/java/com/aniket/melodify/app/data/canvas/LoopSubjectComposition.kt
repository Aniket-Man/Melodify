package com.aniket.melodify.app.data.canvas

import kotlin.math.abs
import kotlin.math.sqrt

/** Coordinates in the upright source frame; not tied to the device's screen aspect. */
data class LoopRegion(val left: Float = 0f, val top: Float = 0f, val right: Float = 1f, val bottom: Float = 1f) {
    val width get() = right - left
    val height get() = bottom - top
    val center get() = LoopFocus((left + right) / 2, (top + bottom) / 2)
    fun union(other: LoopRegion) = LoopRegion(minOf(left, other.left), minOf(top, other.top),
        maxOf(right, other.right), maxOf(bottom, other.bottom))
    fun valid() = listOf(left, top, right, bottom).all { it.isFinite() && it in 0f..1f } && width > 0f && height > 0f
    internal fun overlap(other: LoopRegion): Float {
        val area = (minOf(right, other.right) - maxOf(left, other.left)).coerceAtLeast(0f) *
            (minOf(bottom, other.bottom) - maxOf(top, other.top)).coerceAtLeast(0f)
        return area / (width * height + other.width * other.height - area).coerceAtLeast(.000001f)
    }
    internal fun shift(x: Float, y: Float): LoopRegion {
        val dx = x.coerceIn(-left, 1f-right)
        val dy = y.coerceIn(-top, 1f-bottom)
        return LoopRegion(left+dx, top+dy, right+dx, bottom+dy)
    }
    internal fun blend(other: LoopRegion, t: Float) = LoopRegion(
        left+(other.left-left)*t, top+(other.top-top)*t,
        right+(other.right-right)*t, bottom+(other.bottom-bottom)*t)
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
        .takeIf { it.valid() } ?: LoopRegion()
}

/** Body/legacy region, optional explicit face and pose extent. The face is a hard
 * framing preference, while body size, persistence and confidence rank subjects. */
internal data class LoopSubject(val region: LoopRegion, val confidence: Float,
    val face: LoopRegion? = null, val pose: LoopRegion? = null, val recurrent: Boolean = false)

/**
 * Anonymous per-shot tracks: two-pass confidence association (ByteTrack-inspired),
 * predicted centers and overlap, track-level evidence and switch hysteresis.
 * A weak detection can maintain a confirmed track but cannot create one.
 * There is no facial identity inference and all tracks reset at a scene cut.
 */
internal class LoopSubjectTracker {
    private data class Track(
        val id: Int, val body: LoopRegion, val face: LoopRegion?, val pose: LoopRegion?,
        val missed: Int, val evidence: Float, val vx: Float, val vy: Float,
        val firstObservedMs: Long, val lastObservedMs: Long, val predictedMs: Long,
        val observedBody: LoopRegion,
    ) {
        fun strength() = evidence * (1f + .055f*((lastObservedMs-firstObservedMs)/250f+1f).coerceIn(1f,10f)) *
            (1f-.24f*((predictedMs-lastObservedMs)/1600f).coerceIn(0f,1f))
        fun protected() = face ?: body
        fun point(): LoopFocus {
            val anchor = face?.center ?: body.center
            val composition = pose?.center ?: body.center
            return LoopFocus(anchor.x*.9f + composition.x*.1f, anchor.y*.75f + composition.y*.25f)
        }
    }
    private data class Pairing(val old: Track, val detection: Int, val cost: Float)
    private var tracks = emptyList<Track>()
    private var leadId: Int? = null
    private var pendingId: Int? = null
    private var pendingFrames = 0
    private var pendingSinceMs = 0L
    private fun clearChallenge() { pendingId = null; pendingFrames = 0; pendingSinceMs = 0L }
    private var nextId = 1
    private var clockMs = 0L
    internal val selectedTrackId: Int? get() = leadId
    internal var observedLead: LoopSubject? = null
        private set
    var faces: LoopRegion? = null
        private set
    var primary: LoopRegion? = null
        private set
    var focus: LoopFocus? = null
        private set

    fun update(subjects: List<LoopSubject>, cut: Boolean, timeMs: Long? = null): LoopRegion? {
        faces = null
        val nextTime = timeMs ?: clockMs + 250L
        if (cut || nextTime < clockMs) { tracks = emptyList(); leadId = null; clearChallenge() }
        clockMs = nextTime
        val detected = subjects.filter { it.region.valid() && it.confidence.isFinite() && it.confidence >= .2f }
            .sortedByDescending { it.confidence }.take(24)
        val remaining = tracks.filter { it.missed == 0 || clockMs-it.lastObservedMs <= 1600L }.toMutableList()
        val available = detected.indices.toMutableSet()
        val updated = mutableListOf<Track>()
        val observations = mutableMapOf<Int, LoopSubject>()
        fun dt(t: Track) = ((clockMs-t.predictedMs)/1000f).coerceIn(0f, 2f)
        fun observation(s: LoopSubject): Float {
            val r = s.region
            val size = sqrt(r.width*r.height)
            // In ensembles, favor the original framing and visible facial detail over
            // a single oversized foreground body crossing the shot.
            val crowd = detected.size >= 3
            val proximity = 1f-(if (crowd) .48f else .10f)*abs(r.center.x-.5f)
            val composition = if (crowd && s.face?.valid() == true && s.pose?.valid() == true) 1.15f else 1f
            val face = if (s.face?.valid() == true) 1.18f else 1f
            return size * (.65f + .35f*s.confidence.coerceIn(0f,1f)) * proximity * face * composition * (if (s.recurrent) 1.65f else 1f)
        }
        fun associate(high: Boolean) {
            val pairings = remaining.flatMap { t ->
                val predicted = t.body.shift(t.vx*dt(t), t.vy*dt(t))
                available.filter { (detected[it].confidence >= .55f) == high }.mapNotNull { i ->
                    val r = detected[i].region
                    val distance = abs(r.center.x-predicted.center.x)+abs(r.center.y-predicted.center.y)
                    val overlap = predicted.overlap(r)
                    if (r.height/t.body.height !in .45f..2.2f ||
                        (overlap < .06f && distance > .12f+.055f*dt(t))) null
                    else Pairing(t, i, .60f*(1f-overlap)+1.6f*distance)
                }
            }.sortedBy { it.cost }
            for (p in pairings) {
                if (p.old !in remaining || p.detection !in available) continue
                remaining.remove(p.old); available.remove(p.detection)
                val s = detected[p.detection]
                val t = p.old
                observations[t.id] = s
                val dx = s.region.center.x-t.body.center.x
                val dy = s.region.center.y-t.body.center.y
                val observedDt = ((clockMs-t.lastObservedMs)/1000f).coerceAtLeast(.05f)
                val observedDx = s.region.center.x-t.observedBody.center.x
                val observedDy = s.region.center.y-t.observedBody.center.y
                updated += t.copy(body=s.region,
                    face=s.face?.takeIf { it.valid() } ?: t.face?.shift(dx,dy),
                    pose=s.pose?.takeIf { it.valid() }, missed=0,
                    evidence=.72f*t.evidence+.28f*observation(s),
                    vx=(.55f*t.vx+.45f*observedDx/observedDt).coerceIn(-.65f,.65f),
                    vy=(.55f*t.vy+.45f*observedDy/observedDt).coerceIn(-.65f,.65f),
                    lastObservedMs=clockMs, predictedMs=clockMs, observedBody=s.region)
            }
        }
        associate(true); associate(false)
        for (i in available) {
            val s = detected[i]
            // Keep the legacy/classical detector threshold; lower-confidence boxes can renew tracks.
            if (s.confidence >= .4f) {
                val id = nextId++
                observations[id] = s
                updated += Track(id,s.region,s.face?.takeIf { it.valid() },s.pose?.takeIf { it.valid() },
                    0,observation(s),0f,0f,clockMs,clockMs,clockMs,s.region)
            }
        }
        // Retain brief occlusions without allowing a stale background dancer to take over.
        for (t in remaining) if (clockMs-t.lastObservedMs <= 1600L) {
            val dx = t.vx*dt(t); val dy = t.vy*dt(t)
            updated += t.copy(body=t.body.shift(dx,dy),face=t.face?.shift(dx,dy),
                pose=t.pose?.shift(dx,dy),missed=t.missed+1,predictedMs=clockMs)
        }
        tracks = updated.sortedByDescending { it.strength() }.take(24)
        val best = tracks.firstOrNull { it.missed == 0 }
        val lead = tracks.firstOrNull { it.id == leadId }
        val chosen = when {
            lead == null -> { clearChallenge(); best }
            best == null || lead.id == best.id || best.strength() < lead.strength()*1.35f -> {
                clearChallenge(); lead
            }
            else -> {
                if (pendingId == best.id) pendingFrames++ else {
                    pendingId=best.id
                    pendingFrames=1
                    pendingSinceMs=clockMs
                }
                if (pendingFrames >= 2 && clockMs-pendingSinceMs >= 500L) best else lead
            }
        }
        observedLead = chosen?.let { observations[it.id] }
        if (chosen == null) {
            leadId=null; primary=null; focus=null; return null
        }
        if (leadId != chosen.id) clearChallenge()
        leadId = chosen.id
        primary = chosen.protected()
        focus = chosen.point()
        val coLeads = tracks.filter { it.missed == 0 && it.strength() >= chosen.strength()*.78f &&
            it.body.height >= chosen.body.height*.72f && it.strength() >= (best?.strength() ?: chosen.strength())*.76f }
        val leads = (coLeads + chosen).distinctBy { it.id }
        faces = chosen.face?.let { lead ->
            leads.filter { it.id != chosen.id }.maxByOrNull { it.strength() }?.face?.let(lead::union) ?: lead
        }
        return leads.map { it.protected() }.reduce(LoopRegion::union)
    }
}
