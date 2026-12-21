package com.aniket.melodify.app.data.canvas


data class LoopFocus(val x: Float = .5f, val y: Float = .5f)
data class LoopFocusSample(val timeMs: Long, val focus: LoopFocus, val subject: LoopRegion? = null)

data class LoopFramingPlan(
    val durationMs: Long,
    val samples: List<LoopFocusSample>,
    val usable: Boolean = true,
    val score: Float = 0f,
    val content: LoopRegion = LoopRegion(),
) {
    fun focusAt(positionMs: Long): LoopFocus {
        if (samples.isEmpty()) return LoopFocus()
        val time = positionMs.coerceIn(0L, durationMs.coerceAtLeast(0L))
        val right = samples.indexOfFirst { it.timeMs > time }
        if (right == 0) return samples.first().focus
        if (right < 0) return samples.last().focus
        val a = samples[right - 1]
        val b = samples[right]
        val linear = ((time - a.timeMs).toFloat() / (b.timeMs - a.timeMs).coerceAtLeast(1L)).coerceIn(0f, 1f)
        val t = linear * linear * (3f - 2f * linear)
        return LoopFocus(a.focus.x + (b.focus.x - a.focus.x) * t, a.focus.y + (b.focus.y - a.focus.y) * t)
    }
    val protectedWindows: List<LoopRegion> = samples.zipWithNext().mapNotNull { (a,b) ->
        a.subject?.let { r -> b.subject?.let(r::union) ?: r } ?: b.subject
    } + listOfNotNull(samples.lastOrNull()?.subject)
    fun protectedAt(positionMs: Long): LoopRegion? {
        val right = samples.indexOfFirst { it.timeMs > positionMs }
        val a = if (right < 0) samples.lastOrNull() else samples.getOrNull((right-1).coerceAtLeast(0))
        val b = samples.getOrNull(right)
        // Protect both observations between sample times, including crossing subjects.
        return a?.subject?.let { r -> b?.subject?.let(r::union) ?: r } ?: b?.subject
    }
}

data class LoopTextureTransform(val scaleX: Float, val scaleY: Float, val translateX: Float, val translateY: Float)

/** TextureView initially stretches the source to its bounds. Undo that stretch, then
 * translate within the available overflow; no black gaps or aspect distortion in fill modes. */
fun calculateLoopTransform(
    width: Float,
    height: Float,
    videoAspect: Float,
    settings: LoopVideoSettings,
    focus: LoopFocus = LoopFocus(),
    content: LoopRegion = LoopRegion(),
    subject: LoopRegion? = null,
    sourceWidth: Float = 0f,
    sourceHeight: Float = 0f,
    allProtected: List<LoopRegion> = emptyList(),
): LoopTextureTransform? {
    if (!width.isFinite() || !height.isFinite() || !videoAspect.isFinite() ||
        width <= 0f || height <= 0f || videoAspect <= 0f) return null
    val s = settings.normalized()
    val region = content.takeIf { it.valid() } ?: LoopRegion()
    val smart = s.framing == LoopFramingMode.SMART && s.trackSubject
    val contentAspect = videoAspect * region.width / region.height
    val ratio = contentAspect / (width / height)
    val coverX = maxOf(1f, ratio)
    val coverY = maxOf(1f, 1f / ratio)
    val naturalW = region.width / coverX
    val naturalH = region.height / coverY
    // Keep scale constant for the entire clip. A duo that cannot fit a portrait
    // crop must use fitted content, rather than oscillate between zoom levels.
    val safety = if (smart) allProtected.ifEmpty { listOfNotNull(subject) } else emptyList()
    val fit = s.framing == LoopFramingMode.ORIGINAL ||
        safety.any { it.width > naturalW || it.height > naturalH }
    val pixels = if (sourceWidth > 0f && sourceHeight > 0f)
        minOf(naturalW*sourceWidth/width, naturalH*sourceHeight/height) else s.zoom
    val groupCap = safety.minOfOrNull { minOf(naturalW/it.width, naturalH/it.height) } ?: s.zoom
    val zoom = if (fit) 1f else if (smart) minOf(s.zoom, pixels.coerceAtLeast(1f), groupCap.coerceAtLeast(1f)) else s.zoom
    val sx = (if (fit) minOf(1f, ratio) else coverX) * zoom / region.width
    val sy = (if (fit) minOf(1f, 1f/ratio) else coverY) * zoom / region.height
    fun offset(size: Float, scale: Float, lo: Float, hi: Float, f: Float,
        manual: Float, pLo: Float?, pHi: Float?): Float {
        val lower = size*(1f-hi*scale)
        val upper = -size*lo*scale
        if (fit) return (lower+upper)/2f
        if (lower > upper) return (lower+upper)/2f
        val target = when {
            s.framing == LoopFramingMode.MANUAL -> upper+(lower-upper)*(manual+1f)/2f
            smart -> size*(.5f-f*scale)
            else -> (lower+upper)/2f
        }
        // pLo must be right of x=0 and pHi left of x=width.
        val a = if (smart && pLo != null) maxOf(lower, -size*pLo*scale) else lower
        val b = if (smart && pHi != null) minOf(upper, size*(1f-pHi*scale)) else upper
        return if (a <= b) target.coerceIn(a,b) else target.coerceIn(lower,upper)
    }
    return LoopTextureTransform(sx,sy,
        offset(width,sx,region.left,region.right,focus.x,s.horizontal,subject?.left,subject?.right),
        offset(height,sy,region.top,region.bottom,focus.y,s.vertical,subject?.top,subject?.bottom))
}

/** Avoid large reframing jumps and ensure the last sampled position rejoins the first. */
internal fun smoothLoopFocus(samples: List<LoopFocusSample>, durationMs: Long): List<LoopFocusSample> {
    if (samples.isEmpty()) return emptyList()
    val sorted = samples.sortedBy { it.timeMs }
    val start = sorted.first().focus
    var previous = start
    var vx = 0f
    var vy = 0f
    var lastTime = sorted.first().timeMs
    val result = sorted.map { sample ->
        val dt = ((sample.timeMs-lastTime)/1000f).coerceIn(.05f,3f)
        val prediction = LoopFocus((previous.x+vx*dt).coerceIn(0f,1f), (previous.y+vy*dt).coerceIn(0f,1f))
        val ex = (sample.focus.x-prediction.x).let { if (kotlin.math.abs(it)<.012f) 0f else it }
        val ey = (sample.focus.y-prediction.y).let { if (kotlin.math.abs(it)<.012f) 0f else it }
        vx = (vx+.12f*ex/dt).coerceIn(-.12f,.12f)
        vy = (vy+.12f*ey/dt).coerceIn(-.12f,.12f)
        val next = LoopFocus(
            (prediction.x+.48f*ex).coerceIn(maxOf(0f,previous.x-.12f*dt),minOf(1f,previous.x+.12f*dt)),
            (prediction.y+.48f*ey).coerceIn(maxOf(0f,previous.y-.12f*dt),minOf(1f,previous.y+.12f*dt)))
        // Ease toward the first crop over the final quarter, rather than jump at wrap.
        val u = ((sample.timeMs-durationMs*.75f)/(durationMs*.25f).coerceAtLeast(1f)).coerceIn(0f,1f)
        val blend = u*u*(3f-2f*u)
        previous = LoopFocus(next.x+(start.x-next.x)*blend, next.y+(start.y-next.y)*blend)
        lastTime = sample.timeMs
        sample.copy(focus = previous)
    }.toMutableList()
    if (result.first().timeMs > 0) result.add(0, LoopFocusSample(0, start, sorted.first().subject))
    // Keep the loop boundary stable; otherwise the wrap visibly pans.
    if (result.last().timeMs < durationMs) result.add(LoopFocusSample(durationMs, start, sorted.first().subject))
    else if (result.last().timeMs == durationMs) result[result.lastIndex] = result.last().copy(focus=start)
    return result
}
