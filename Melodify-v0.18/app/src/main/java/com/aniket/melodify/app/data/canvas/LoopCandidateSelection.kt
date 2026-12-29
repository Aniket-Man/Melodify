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
    durationMs: Long, mode: LoopSearchMode, music: List<LoopMusicHint> = emptyList(),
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
    // Keep metadata evidence alongside measured repetition, rather than allowing
    // fixed guesses to exhaust the bounded search before the chorus is considered.
    if (relevance < .8f) music.sortedByDescending { it.confidence }.firstOrNull()?.let {
        add(it.timeMs + introOffsetMs, it.confidence)
    }
    add(first, relevance)
    music.sortedByDescending { it.confidence }.take(2).forEach { add(it.timeMs + introOffsetMs, it.confidence) }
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
    music.sortedByDescending { it.confidence }.forEach { add(it.timeMs + introOffsetMs, it.confidence) }
    listOf(.60, .20, .80, .40).forEach { add((totalMs * it).toLong(), .35f) }
    (0..10).forEach { add(totalMs * it / 10, .25f) }
    return result
}

/** Actual model observations, not predicted/held boxes. Missing people are neutral
 * for scenic clips; intermittent, poorly framed performers receive less evidence. */
internal class LoopAiEvidence(private val sourceAspect: Float, private val usePose: Boolean) {
    private var frames = 0
    private var leads = 0
    private var faces = 0
    private var poses = 0
    private var confidence = 0f
    private var fit = 0f
    private var prominence = 0f
    private var transitions = 0
    private var switches = 0
    private var previousId: Int? = null

    fun observe(lead: LoopSubject?, id: Int?, cut: Boolean, content: LoopRegion) {
        frames++
        if (cut) previousId = null
        if (lead == null || !lead.region.valid() || !lead.confidence.isFinite()) return
        leads++
        if (id != null && previousId != null) {
            transitions++
            if (id != previousId) switches++
        }
        previousId = id
        val face = lead.face?.takeIf { it.valid() }
        if (face != null) faces++
        if (lead.pose?.valid() == true) poses++
        confidence += lead.confidence.coerceIn(0f, 1f)
        prominence += (lead.region.height / .55f).coerceIn(0f, 1f)
        val target = face ?: lead.pose?.takeIf { it.valid() } ?: lead.region
        val aspect = sourceAspect.coerceAtLeast(.01f)
        val cropW = minOf(content.width, content.height * (9f/16f) / aspect).coerceAtLeast(.001f)
        val cropH = minOf(content.height, content.width * aspect / (9f/16f)).coerceAtLeast(.001f)
        fit += minOf(1f, cropW / target.width, cropH / target.height)
    }

    /** null is real, successful inference with no performer evidence; it is not
     * a failed model, and a scenic video should not be treated as a bad shot. */
    fun score(): Float? {
        if (frames == 0 || leads == 0) return null
        val coverage = leads.toFloat()/frames
        val stability = 1f - switches.toFloat()/transitions.coerceAtLeast(1)
        val poseBonus = if (usePose) .06f * poses/leads else 0f
        return (.32f*coverage + .17f*faces/frames + .16f*confidence/leads +
            .17f*fit/leads + .10f*prominence/leads + .08f*stability + poseBonus)
            .coerceIn(0f,1f)
    }
}

/** Scores use observable frame features, not artist identity or a subjective AI aesthetic prediction. */
internal data class LoopVisualMetrics(
    val composition: Float, val visualQuality: Float, val motion: Float,
    val crop: Float, val seam: Float, val visibleRatio: Float, val cutRatio: Float,
    val aiEvidence: Float? = null,
) {
    fun rank(relevance: Float): Float = (
        seam * .20f + composition * .20f + visualQuality * .05f +
            motion * .05f + relevance * .25f + crop * .10f + .15f *
            (aiEvidence?.takeIf { it.isFinite() }?.coerceIn(0f,1f) ?: .5f) -
            cutRatio * .18f - (1f - visibleRatio) * .35f
        ).coerceIn(0f, 1f)
}
internal data class LoopBoundaryFrame(val timeMs: Long, val signature: FloatArray,
    val neighbor: FloatArray? = null, val histogram: FloatArray? = null,
    val portrait: FloatArray? = null, val portraitNeighbor: FloatArray? = null,
    val neighborDeltaMs: Long = 100L)
internal data class LoopBoundary(val offsetMs: Long, val durationMs: Long, val similarity: Float,
    val motionMeasured: Boolean = false)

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
        val velocity = seamVelocity(a.signature,a.neighbor,b.neighbor,b.signature,a.neighborDeltaMs,b.neighborDeltaMs)
        val source = .30f*basic+.35f*structure+.15f*color+.20f*velocity
        val ap=a.portrait; val bp=b.portrait
        if (ap==null || bp==null) return source
        val rendered=.65f*loopFrameSimilarity(ap,bp)+.35f*seamVelocity(ap,a.portraitNeighbor,b.portraitNeighbor,bp,a.neighborDeltaMs,b.neighborDeltaMs)
        return .45f*source+.55f*rendered
    }
    fun measured(a: LoopBoundaryFrame, b: LoopBoundaryFrame): Boolean {
        val ap = a.portrait ?: return false
        val bp = b.portrait ?: return false
        return hasSeamMotion(a.signature,a.neighbor,b.neighbor,b.signature,a.neighborDeltaMs,b.neighborDeltaMs) &&
            hasSeamMotion(ap,a.portraitNeighbor,b.portraitNeighbor,bp,a.neighborDeltaMs,b.neighborDeltaMs)
    }
    val baseline = similarity(first,last)
    if (!optimize) return nominal.copy(similarity = baseline, motionMeasured = measured(first,last))
    var best = nominal.copy(similarity = baseline, motionMeasured = measured(first,last))
    var bestValue = baseline
    for (a in starts) for (b in ends) {
        val length = (b.timeMs + 1 - a.timeMs).coerceAtMost(durationMs)
        val trim = durationMs - length
        if (a.timeMs < 0 || length < 3_000 || trim !in 0L..800L) continue
        val similarity = similarity(a, b)
        val value = similarity - trim.toFloat() / 800f * .08f
        if (value > bestValue + .035f) {
            bestValue = value
            best = LoopBoundary(a.timeMs, length, similarity, measured(a,b))
        }
    }
    return best
}

internal data class LoopCandidateDecision(val startMs: Long, val durationMs: Long, val score: Float, val aiRanked: Boolean = false)

/** Never prefer a partially analyzed shortlist just because its first candidate got AI time. */
internal fun selectRankedLoop(coarse: LoopCandidateDecision?, deep: List<LoopCandidateDecision>,
    inspected: Int, expected: Int, ai: Boolean): LoopCandidateDecision? =
    if (ai && inspected != expected) coarse else deep.maxByOrNull { it.score } ?: coarse

/** Symmetric bounded contrast; landscapes compete on the same terms as performers.
 * A small margin is neutral rather than a confident artistic prediction. */
internal fun loopSemanticContrast(positive: List<Float>, negative: List<Float>): Float {
    if (positive.isEmpty() || negative.isEmpty() || (positive+negative).any { !it.isFinite() }) return 0f
    val margin=positive.max()-negative.max()
    val deadzone=.025f
    if (kotlin.math.abs(margin)<=deadzone) return 0f
    return (kotlin.math.sign(margin)*(kotlin.math.abs(margin)-deadzone)/.18f)
        .coerceIn(-1f,1f)
}

/** Do not reward the one candidate that happened to finish before a timeout.
 * Keep music, composition and loops dominant; semantic confidence can break near ties. */
internal fun applyLoopSemanticScores(base: List<LoopCandidateDecision>, semantic: Map<Long,Float>): List<LoopCandidateDecision> {
    if (base.size<2 || base.any { semantic[it.startMs]?.isFinite()!=true }) return base
    return base.map { it.copy(score=(it.score + .04f*semantic.getValue(it.startMs).coerceIn(-1f,1f)).coerceIn(0f,1f)) }
}

/** With each candidate bounded to +/- .04, wider score gaps cannot change
 * the chosen winner or its runner-up; avoid pointless neural work. */
internal fun needsLoopSemanticComparison(base: List<LoopCandidateDecision>): Boolean {
    if(base.size<2) return false
    val ranked=base.sortedByDescending { it.score }
    return ranked.zipWithNext().take(2).any { (a,b) -> a.score-b.score <= .080001f }
}

internal fun directLoopCandidates(heat: Heatmap?, lyrics: List<BestPartLyric>, totalMs: Long,
    introMs: Long, options: LoopFetchOptions, music: List<LoopMusicHint>): List<LoopCandidateDecision> =
    chooseLoopAnchors(heat, lyrics, totalMs, introMs, options.durationMs, options.searchMode, music)
        .take(2).map { LoopCandidateDecision(it.startMs, options.durationMs, 0f) }
