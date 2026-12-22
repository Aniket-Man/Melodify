package com.aniket.melodify.app.data.canvas

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/** Small RGB thumbnail; no ML, native library or full-resolution frame retained. */
internal data class VisionFrame(val width: Int, val height: Int, val pixels: IntArray) {
    init { require(width >= 8 && height >= 8 && pixels.size == width * height) }
    val luma = FloatArray(pixels.size) { i ->
        val p = pixels[i]
        .299f * (p shr 16 and 255) + .587f * (p shr 8 and 255) + .114f * (p and 255)
    }
}
internal data class VisionBounds(val left: Int, val top: Int, val right: Int, val bottom: Int)
internal data class VisionMotion(val dx: Float, val dy: Float, val residual: Float, val confidence: Float)
internal data class VisionMeasure(
    val signature: FloatArray, val histogram: FloatArray, val focus: LoopFocus,
    val quality: Float, val composition: Float, val crop: Float, val visible: Boolean,
    val motion: VisionMotion,
)

/** Letterbox rows/columns must be uniformly dark, and only edge bands may be removed.
 * This excludes bars from analysis, never invents pixels or crops the source file. */
internal fun contentBounds(f: VisionFrame): VisionBounds {
    // A slightly raised black floor tolerates compression ringing/limited-range blacks.
    // Require almost the complete edge band and persistent content bounds upstream.
    fun darkRow(y: Int): Boolean = (0 until f.width).count { f.luma[y * f.width + it] <= 24f } >= f.width * .96
    fun darkCol(x: Int): Boolean = (0 until f.height).count { f.luma[it * f.width + x] <= 24f } >= f.height * .96
    var t = 0; var b = f.height; var l = 0; var r = f.width
    while (t < f.height / 4 && darkRow(t)) t++
    while (b > f.height * 3 / 4 && darkRow(b - 1)) b--
    while (l < f.width / 4 && darkCol(l)) l++
    while (r > f.width * 3 / 4 && darkCol(r - 1)) r--
    return VisionBounds(l,t,r,b)
}

private fun histogram(f: VisionFrame, b: VisionBounds): FloatArray {
    val out = FloatArray(48)
    var count = 0
    for (y in b.top until b.bottom) for (x in b.left until b.right) {
        val p = f.pixels[y * f.width + x]
        out[(p shr 16 and 255) / 16]++
        out[16 + (p shr 8 and 255) / 16]++
        out[32 + (p and 255) / 16]++
        count++
    }
    return FloatArray(48) { out[it] / (count.coerceAtLeast(1) * 3) }
}

internal fun histogramDistance(a: FloatArray, b: FloatArray): Float =
    if (a.size != b.size || a.isEmpty()) 1f else
        (a.indices.sumOf { abs(a[it] - b[it]).toDouble() } / 2).toFloat().coerceIn(0f, 1f)

/** Normalized global SSIM (luminance, contrast, structure). Small tiles make local
 * mismatches visible instead of hiding them in a whole-frame average. */
internal fun structuralSimilarity(a: FloatArray, b: FloatArray): Float {
    if (a.size != b.size || a.isEmpty()) return 0f
    val ma = a.average(); val mb = b.average()
    var va = 0.0; var vb = 0.0; var cov = 0.0
    for (i in a.indices) {
        val x = a[i] - ma; val y = b[i] - mb
        va += x*x; vb += y*y; cov += x*y
    }
    val n = a.size.toDouble()
    val c1 = 6.5025; val c2 = 58.5225
    return (((2*ma*mb+c1)*(2*cov/n+c2))/((ma*ma+mb*mb+c1)*(va/n+vb/n+c2)))
        .toFloat().coerceIn(0f,1f)
}

/** Classical sparse block matching, a bounded optical-motion estimate. Median
 * displacement discounts coherent camera pan; residual estimates local motion. */
internal fun blockMotion(old: VisionFrame?, current: VisionFrame): VisionMotion {
    if (old == null || old.width != current.width || old.height != current.height)
        return VisionMotion(0f,0f,0f,0f)
    val w = current.width; val h = current.height
    val vectors = mutableListOf<Pair<Int,Int>>()
    for (y in 7 until h-7 step 8) for (x in 7 until w-7 step 8) {
        val index = y*w+x
        val edge = abs(old.luma[index-2]-old.luma[index+2])+abs(old.luma[index-2*w]-old.luma[index+2*w])
        if (edge < 18) continue
        var best = Float.MAX_VALUE; var second = Float.MAX_VALUE; var bx = 0; var by = 0
        for (dy in -3..3) for (dx in -3..3) {
            var sad = 0f
            for (v in -2..2 step 2) for (u in -2..2 step 2)
                sad += abs(old.luma[(y+v)*w+x+u]-current.luma[(y+v+dy)*w+x+u+dx])
            sad += .15f*(abs(dx)+abs(dy))
            if (sad < best) { second = best; best = sad; bx = dx; by = dy }
            else if (sad < second) second = sad
        }
        if (best < 160f && second-best > 3f) vectors += bx to by
    }
    if (vectors.isEmpty()) return VisionMotion(0f,0f,0f,0f)
    val dx = vectors.map { it.first }.sorted()[vectors.size/2].toFloat()
    val dy = vectors.map { it.second }.sorted()[vectors.size/2].toFloat()
    val residual = vectors.map { abs(it.first-dx)+abs(it.second-dy) }.average().toFloat()/6f
    return VisionMotion(dx,dy,residual.coerceIn(0f,1f),(vectors.size/12f).coerceIn(0f,1f))
}

internal fun measureVision(frame: VisionFrame, old: VisionFrame?, previous: LoopFocus): VisionMeasure {
    val w = frame.width; val h = frame.height; val b = contentBounds(frame)
    val motion = blockMotion(old,frame)
    var sum = 0.0; var sq = 0.0; var lap = 0.0; var lapSq = 0.0; var n = 0
    val saliency = FloatArray(w*h)
    var xs = 0f; var ys = 0f; var weight = 0f
    for (y in maxOf(1,b.top) until minOf(h-1,b.bottom)) for (x in maxOf(1,b.left) until minOf(w-1,b.right)) {
        val i = y*w+x; val p = frame.luma[i]
        sum += p; sq += p*p; n++
        val l = 4*p-frame.luma[i-1]-frame.luma[i+1]-frame.luma[i-w]-frame.luma[i+w]
        lap += l; lapSq += l*l
        val edge = abs(frame.luma[i-1]-frame.luma[i+1])+abs(frame.luma[i-w]-frame.luma[i+w])
        val rgb = frame.pixels[i]; val r = rgb shr 16 and 255; val g = rgb shr 8 and 255; val bl = rgb and 255
        val saturation = (maxOf(r,g,bl)-minOf(r,g,bl)).toFloat()
        // Compare after compensating median camera translation, not raw panning.
        val ox = (x-motion.dx.toInt()).coerceIn(0,w-1); val oy = (y-motion.dy.toInt()).coerceIn(0,h-1)
        val change = if (old != null && old.width == w && old.height == h)
            abs(p-old.luma[oy*w+ox]) * .35f else 0f
        val s = (edge*.65f+saturation*.15f+change).coerceAtMost(180f)
        saliency[i] = s; xs += (x+.5f)/w*s; ys += (y+.5f)/h*s; weight += s
    }
    val mean = sum/n.coerceAtLeast(1); val variance = (sq/n.coerceAtLeast(1)-mean*mean).coerceAtLeast(0.0)
    val sharp = (lapSq/n.coerceAtLeast(1) - (lap/n.coerceAtLeast(1))*(lap/n.coerceAtLeast(1))).coerceAtLeast(0.0)
    val visible = mean in 12.0..245.0 && variance > 35.0
    val quality = if (!visible) 0f else (.55*sqrt(variance)/65 + .45*sqrt(sharp)/45).toFloat().coerceIn(0f,1f)
    val centroid = if (weight > 1f) LoopFocus(xs/weight,ys/weight) else previous
    // Evaluate candidate portrait windows instead of always centering the average.
    val half = minOf(.5f, (9f/16f)/(w.toFloat()/h)/2f)
    var focus = centroid; var best = -1f; var retained = 0f
    val columnWeights = FloatArray(w)
    for (y in 0 until h) for (x in 0 until w) columnWeights[x] += saliency[y*w+x]
    for (step in 0..16) {
        val center = half+(1-2*half)*step/16f
        var inside = 0f
        for (x in 0 until w) if (abs((x+.5f)/w-center)<=half) inside += columnWeights[x]
        val fraction = if (weight > 0) inside/weight else .5f
        val score = fraction - .10f*abs(center-previous.x) - .06f*abs(center-centroid.x)
        if (score > best) { best=score; retained=fraction; focus=LoopFocus(center,centroid.y) }
    }
    // Fixed 16x16 representation preserves layout, including deliberate exposure changes.
    val signature = FloatArray(256) { i ->
        val x = b.left+((i%16+.5f)*(b.right-b.left)/16f).toInt().coerceIn(0,b.right-b.left-1)
        val y = b.top+((i/16+.5f)*(b.bottom-b.top)/16f).toInt().coerceIn(0,b.bottom-b.top-1)
        frame.luma[y*w+x]
    }
    return VisionMeasure(signature,histogram(frame,b),focus,quality,
        (.60f*quality+.40f*retained).coerceIn(0f,1f),retained,visible,motion)
}

/** Sample exactly the visible canonical Smart portrait viewport, not the
 * source center. Actual playback still calculates its real device dimensions. */
internal fun portraitSignature(frame: VisionFrame, plan: LoopFramingPlan, time: Long, aspect: Float): FloatArray {
    val width=180f; val height=320f
    val t=calculateLoopTransform(width,height,aspect,LoopVideoSettings(),plan.focusAt(time),plan.content,
        plan.protectedAt(time), primary=plan.primaryAt(time),
        allProtected=plan.protectedWindows, allPrimary=plan.primaryWindows)
        ?: return FloatArray(256)
    return FloatArray(256) { i ->
        val x=(((i%16+.5f)*width/16f-t.translateX)/(t.scaleX*width)*frame.width).toInt().coerceIn(0,frame.width-1)
        val y=(((i/16+.5f)*height/16f-t.translateY)/(t.scaleY*height)*frame.height).toInt().coerceIn(0,frame.height-1)
        frame.luma[y*frame.width+x]
    }
}

/** Rolling foreground change vs local baseline; hard cuts also need appreciable
 * absolute changes so stationary scenes are not mislabeled. */
/** Causal counterpart of the PySceneDetect adaptive content ratio. The look-back
 * excludes the candidate so ordinary dance movement raises the baseline, not cut count.
 * A clear large jump can reset tracking even before a neighborhood is available. */
internal fun loopShotCut(changes: List<Float>, current: Float): Boolean {
    if (!current.isFinite()) return false
    if (current >= .65f) return true
    val history = changes.takeLast(4).filter { it.isFinite() }
    val baseline = if (history.isEmpty()) .12f else history.average().toFloat()
    return current > .30f && current > maxOf(.09f, baseline) * 2.2f
}

internal fun adaptiveCuts(changes: List<Float>): Int = changes.indices.count { i ->
    val neighbors = (maxOf(0,i-2)..minOf(changes.lastIndex,i+2)).filter { it != i }.map { changes[it] }
    val baseline = if (neighbors.isEmpty()) .12f else neighbors.average().toFloat()
    changes[i] > .65f || (changes[i] > .30f && changes[i] > maxOf(.09f,baseline)*2.2f)
}

/** Compare signed temporal derivatives at endpoints, inspired by velocity-aware loop search.
 * This avoids accepting equal poses that are moving in opposite directions. */
internal fun seamVelocity(a: FloatArray, an: FloatArray?, bp: FloatArray?, b: FloatArray,
    startDeltaMs: Long = 100L, endDeltaMs: Long = 100L): Float {
    // Missing evidence cannot contribute a positive velocity score.
    if (!hasSeamMotion(a, an, bp, b, startDeltaMs, endDeltaMs)) return 0f
    val diff = a.indices.sumOf {
        abs((an!![it]-a[it])*100.0/startDeltaMs-(b[it]-bp!![it])*100.0/endDeltaMs)
    }/a.size
    return exp(-diff/32.0).toFloat()
}

internal fun hasSeamMotion(a: FloatArray, an: FloatArray?, bp: FloatArray?, b: FloatArray,
    startDeltaMs: Long, endDeltaMs: Long): Boolean =
    a.isNotEmpty() && an != null && bp != null && a.size == b.size &&
        an.size == a.size && bp.size == b.size && startDeltaMs > 0 && endDeltaMs > 0

/** Candidate endpoints and inward motion probes are independent: even an
 * untrimmed final export requires real neighboring observations. */
internal fun loopBoundaryTimes(durationMs: Long, optimize: Boolean, deep: Boolean): Pair<List<Long>, List<Long>> {
    val offsets = if (!optimize) listOf(0L) else if (deep) (0L..800L step 100L).toList()
        else listOf(0L, 200L, 400L)
    val starts = offsets.filter { it < durationMs }
    return starts to starts.map { durationMs - 1 - it }
}

internal fun inwardLoopNeighbor(timeMs: Long, durationMs: Long, outgoing: Boolean): Long? =
    (if (outgoing) timeMs + 100L else timeMs - 100L).takeIf { it in 0L until durationMs }

/** Timing hint only for the exact analyzed audio window. Never extrapolate an
 * uncertain tempo across a video or change the real music playback position. */
internal data class LoopBeatHint(val startMs: Long, val endMs: Long, val beatMs: Double, val phaseMs: Double) {
    fun nearest(timeMs: Long): Long? {
        if (timeMs !in startMs..endMs || !beatMs.isFinite() || beatMs !in 250.0..1000.0) return null
        val target = (phaseMs + kotlin.math.round((timeMs-phaseMs)/beatMs)*beatMs).toLong()
        return target.takeIf { it in startMs..endMs && abs(it-timeMs)<=200 }
    }
    fun score(timeMs: Long): Float? = nearest(timeMs)?.let {
        (1f-abs(it-timeMs)/200f).coerceIn(0f,1f)
    }
}

/** Only blend small-to-moderate mismatches. Hard cuts and already-matched frames
 * get no overlay. The alpha mask concentrates the brief fade on changing regions. */
internal fun seamBlendPixels(old: IntArray, next: IntArray): IntArray? {
    if (old.isEmpty() || old.size != next.size) return null
    fun distance(a: Int,b: Int): Int =
        (abs((a shr 16 and 255)-(b shr 16 and 255))+abs((a shr 8 and 255)-(b shr 8 and 255))+abs((a and 255)-(b and 255)))/3
    val avg = old.indices.sumOf { distance(old[it],next[it]).toLong() }.toDouble()/old.size
    if (avg < 5.0 || avg > 45.0) return null
    return IntArray(old.size) { i ->
        val a = ((distance(old[i],next[i])-4)*3).coerceIn(0,175)
        (old[i] and 0x00ffffff) or (a shl 24)
    }
}

