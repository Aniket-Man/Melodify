package com.aniket.melodify.app.data.canvas


data class LoopFocus(val x: Float = .5f, val y: Float = .5f)
data class LoopFocusSample(val timeMs: Long, val focus: LoopFocus)

data class LoopFramingPlan(
    val durationMs: Long,
    val samples: List<LoopFocusSample>,
    val usable: Boolean = true,
    val score: Float = 0f,
) {
    fun focusAt(positionMs: Long): LoopFocus {
        if (samples.isEmpty()) return LoopFocus()
        val time = positionMs.coerceIn(0L, durationMs.coerceAtLeast(0L))
        val right = samples.indexOfFirst { it.timeMs > time }
        if (right == 0) return samples.first().focus
        if (right < 0) return samples.last().focus
        val a = samples[right - 1]
        val b = samples[right]
        val t = ((time - a.timeMs).toFloat() / (b.timeMs - a.timeMs).coerceAtLeast(1L)).coerceIn(0f, 1f)
        return LoopFocus(a.focus.x + (b.focus.x - a.focus.x) * t, a.focus.y + (b.focus.y - a.focus.y) * t)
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
): LoopTextureTransform? {
    if (!width.isFinite() || !height.isFinite() || !videoAspect.isFinite() ||
        width <= 0f || height <= 0f || videoAspect <= 0f) return null
    val s = settings.normalized()
    val ratio = videoAspect / (width / height)
    val fit = s.framing == LoopFramingMode.ORIGINAL
    val sx = (if (fit) minOf(1f, ratio) else maxOf(1f, ratio)) * if (fit) 1f else s.zoom
    val sy = (if (fit) minOf(1f, 1f / ratio) else maxOf(1f, 1f / ratio)) * if (fit) 1f else s.zoom
    val overflowX = width * (sx - 1f)
    val overflowY = height * (sy - 1f)
    val manual = s.framing == LoopFramingMode.MANUAL
    val smart = s.framing == LoopFramingMode.SMART && s.trackSubject
    val tx = when {
        fit -> -overflowX / 2f
        manual -> -overflowX * (s.horizontal + 1f) / 2f
        smart -> (width * (.5f - focus.x.coerceIn(0f, 1f) * sx)).coerceIn(-overflowX, 0f)
        else -> -overflowX / 2f
    }
    val ty = when {
        fit -> -overflowY / 2f
        manual -> -overflowY * (s.vertical + 1f) / 2f
        smart -> (height * (.5f - focus.y.coerceIn(0f, 1f) * sy)).coerceIn(-overflowY, 0f)
        else -> -overflowY / 2f
    }
    return LoopTextureTransform(sx, sy, tx, ty)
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
        val ex = sample.focus.x-prediction.x
        val ey = sample.focus.y-prediction.y
        vx = (vx+.12f*ex/dt).coerceIn(-.12f,.12f)
        vy = (vy+.12f*ey/dt).coerceIn(-.12f,.12f)
        val next = LoopFocus(
            (prediction.x+.48f*ex).coerceIn(maxOf(0f,previous.x-.12f*dt),minOf(1f,previous.x+.12f*dt)),
            (prediction.y+.48f*ey).coerceIn(maxOf(0f,previous.y-.12f*dt),minOf(1f,previous.y+.12f*dt)))
        // Ease toward the first crop over the final quarter, rather than jump at wrap.
        val blend = ((sample.timeMs-durationMs*.75f)/(durationMs*.25f).coerceAtLeast(1f)).coerceIn(0f,1f)
        previous = LoopFocus(next.x+(start.x-next.x)*blend, next.y+(start.y-next.y)*blend)
        lastTime = sample.timeMs
        sample.copy(focus = previous)
    }.toMutableList()
    if (result.first().timeMs > 0) result.add(0, LoopFocusSample(0, start))
    // Keep the loop boundary stable; otherwise the wrap visibly pans.
    if (result.last().timeMs < durationMs) result.add(LoopFocusSample(durationMs, start))
    return result
}
