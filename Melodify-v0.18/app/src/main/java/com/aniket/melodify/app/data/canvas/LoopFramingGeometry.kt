package com.aniket.melodify.app.data.canvas

import kotlin.math.abs
import kotlin.math.exp

data class LoopFocus(val x: Float = .5f, val y: Float = .5f)
data class LoopFocusSample(val timeMs: Long, val focus: LoopFocus, val subject: LoopRegion? = null,
    val primary: LoopRegion? = null, val shotCut: Boolean = false, val faces: LoopRegion? = null)

data class LoopFramingPlan(
    val durationMs: Long,
    val samples: List<LoopFocusSample>,
    val usable: Boolean = true,
    val score: Float = 0f,
    val content: LoopRegion = LoopRegion(),
    val analysisMode: String = "classic",
) {
    // Hold one scale per shot. Protect the union of adjacent observations between samples.
    private val guards = arrayOfNulls<LoopRegion>(samples.size)
    private val extents = arrayOfNulls<LoopRegion>(samples.size)
    init {
        var first = 0
        while (first < samples.size) {
            var end = first+1
            while (end < samples.size && !samples[end].shotCut) end++
            var w = 0f
            var h = 0f
            for (i in first until end) {
                val a = samples[i].faces
                val b = if (i+1<end) samples[i+1].faces else null
                val box = (if (a!=null && b!=null) a.union(b) else a ?: b) ?: continue
                if (!box.valid()) continue
                val pad = LoopRegion(maxOf(0f,box.left-box.width*.07f),maxOf(0f,box.top-box.height*.16f),
                    minOf(1f,box.right+box.width*.07f),minOf(1f,box.bottom+box.height*.10f))
                guards[i] = pad
                w = maxOf(w,pad.width)
                h = maxOf(h,pad.height)
            }
            if (w>0 && h>0) for (i in first until end) extents[i] = LoopRegion(0f,0f,w,h)
            first = end
        }
    }
    internal fun transformAt(time: Long, width: Float, height: Float, aspect: Float, settings: LoopVideoSettings,
        sourceWidth: Float = 0f, sourceHeight: Float = 0f): LoopTextureTransform? {
        val index = samples.indexOfLast { it.timeMs <= time }.coerceAtLeast(0)
        return calculateLoopTransform(width,height,aspect,settings,focusAt(time),content,protectedAt(time),
            sourceWidth,sourceHeight,protectedWindows,primaryAt(time),primaryWindows,
            guards.getOrNull(index),extents.getOrNull(index))
    }

    fun focusAt(positionMs: Long): LoopFocus {
        if (samples.isEmpty()) return LoopFocus()
        val time = positionMs.coerceIn(0L, durationMs.coerceAtLeast(0L))
        val right = samples.indexOfFirst { it.timeMs > time }
        if (right == 0) return samples.first().focus
        if (right < 0) return samples.last().focus
        val a = samples[right - 1]; val b = samples[right]
        if (b.shotCut) return a.focus
        val length = (b.timeMs-a.timeMs).coerceAtLeast(1L).toFloat()
        val t = ((time-a.timeMs)/length).coerceIn(0f,1f)
        // Monotone cubic Hermite avoids stop/start at every keyframe. A zero
        // endpoint tangent prevents overshoot near a hold or the loop seam.
        fun axis(component: (LoopFocus)->Float): Float {
            fun slope(i: Int): Float {
                if (i <= 0 || i >= samples.lastIndex || samples[i].shotCut || samples[i+1].shotCut) return 0f
                val x = samples[i-1]; val y = samples[i]; val z = samples[i+1]
                val left = (component(y.focus)-component(x.focus))/(y.timeMs-x.timeMs).coerceAtLeast(1L)
                val next = (component(z.focus)-component(y.focus))/(z.timeMs-y.timeMs).coerceAtLeast(1L)
                return if (left*next <= 0f) 0f else 2f*left*next/(left+next)
            }
            val start=component(a.focus); val end=component(b.focus)
            val t2=t*t; val t3=t2*t
            return ((2*t3-3*t2+1)*start+(t3-2*t2+t)*slope(right-1)*length+
                (-2*t3+3*t2)*end+(t3-t2)*slope(right)*length).coerceIn(minOf(start,end),maxOf(start,end))
        }
        return LoopFocus(axis { it.x },axis { it.y })
    }
    private fun windows(region: (LoopFocusSample) -> LoopRegion?): List<LoopRegion> =
        samples.zipWithNext().flatMap { (a,b) ->
            val ra=region(a); val rb=region(b)
            if (b.shotCut) listOfNotNull(ra,rb) else listOfNotNull(ra?.let { r -> rb?.let(r::union) ?: r } ?: rb)
        } + listOfNotNull(samples.lastOrNull()?.let(region))
    val protectedWindows = windows { it.subject }
    val primaryWindows = windows { it.primary }
    private fun regionAt(positionMs: Long, region: (LoopFocusSample) -> LoopRegion?): LoopRegion? {
        val right = samples.indexOfFirst { it.timeMs > positionMs }
        if (right < 0) return samples.lastOrNull()?.let(region)
        val a=samples.getOrNull(right-1) ?: return region(samples[right])
        val b=samples[right]
        val ra=region(a)
        if (b.shotCut) return ra
        val rb=region(b)
        if (ra==null || rb==null) return ra ?: rb
        val t=((positionMs-a.timeMs).toFloat()/(b.timeMs-a.timeMs).coerceAtLeast(1L)).coerceIn(0f,1f)
        // Interpolate protected bounds too: snapping to consecutive unions can jerk
        // the view even when the mathematical focus itself is smooth.
        return ra.blend(rb,t)
    }
    fun protectedAt(positionMs: Long) = regionAt(positionMs) { it.subject }
    fun primaryAt(positionMs: Long) = regionAt(positionMs) { it.primary }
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
    primary: LoopRegion? = null,
    allPrimary: List<LoopRegion> = emptyList(),
    faceGuard: LoopRegion? = null,
    shotExtent: LoopRegion? = null,
): LoopTextureTransform? {
    if (!width.isFinite() || !height.isFinite() || !videoAspect.isFinite() ||
        width <= 0f || height <= 0f || videoAspect <= 0f) return null
    val s = settings.normalized()
    val smart = s.framing == LoopFramingMode.SMART && s.trackSubject
    val guard = faceGuard?.takeIf { smart && it.valid() }
    val active = content.takeIf { it.valid() } ?: LoopRegion()
    val region = guard?.let(active::union) ?: active
    val contentAspect = videoAspect * region.width / region.height
    val ratio = contentAspect / (width / height)
    if (!ratio.isFinite() || ratio <= 0f) return null
    val coverX = maxOf(1f, ratio)
    val coverY = maxOf(1f, 1f / ratio)
    val naturalW = region.width / coverX
    val naturalH = region.height / coverY
    fun fits(r: LoopRegion) = r.valid() && r.width <= naturalW + .0001f && r.height <= naturalH + .0001f
    val groups = allProtected.ifEmpty { listOfNotNull(subject) }
    val primaries = allPrimary.ifEmpty { listOfNotNull(primary) }
    // Never let one widely separated group in a different shot forbid two
    // nearby co-leads. Keep safe zoom global to avoid scale pumping at cuts.
    val safety = if (smart) (groups + primaries).filter { it.valid() } else emptyList()
    val usableSubject = subject?.takeIf(::fits)
    val targetRegion = if (smart) guard ?: usableSubject ?: primary?.takeIf { it.valid() } ?: subject?.takeIf { it.valid() } else null
    val fit = s.framing == LoopFramingMode.ORIGINAL
    val pixels = if (sourceWidth.isFinite() && sourceHeight.isFinite() && sourceWidth > 0f && sourceHeight > 0f)
        minOf(naturalW*sourceWidth/width, naturalH*sourceHeight/height) else s.zoom
    val groupCap = (safety + listOfNotNull(targetRegion)).minOfOrNull { minOf(naturalW/it.width, naturalH/it.height) } ?: s.zoom
    val limit = (shotExtent ?: guard)?.takeIf { smart && it.valid() }
    val safeScale = limit?.let { minOf(naturalW/it.width,naturalH/it.height,1f) } ?: 1f
    val zoom = if (safeScale < 1f) safeScale else if (fit) 1f else if (smart) minOf(s.zoom, pixels.coerceAtLeast(1f), groupCap.coerceAtLeast(1f)) else s.zoom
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
            smart -> size*(.5f-(if(f.isFinite()) f.coerceIn(0f,1f) else .5f)*scale)
            else -> (lower+upper)/2f
        }
        val a = if (smart && pLo != null) maxOf(lower, -size*pLo*scale) else lower
        val b = if (smart && pHi != null) minOf(upper, size*(1f-pHi*scale)) else upper
        // If a face is wider than the portrait viewport, at least center it.
        if (a <= b) {
            // Give the performer modest breathing room if the native crop allows it;
            // do not zoom or expose edges to achieve decorative padding.
            val margin = if (pLo != null && pHi != null) size*scale*(pHi-pLo)*.10f else 0f
            val paddedA = maxOf(lower, a+margin)
            val paddedB = minOf(upper, b-margin)
            return if (paddedA <= paddedB) target.coerceIn(paddedA,paddedB) else target.coerceIn(a,b)
        }
        return if (pLo != null && pHi != null) (size*(.5f-(pLo+pHi)*.5f*scale)).coerceIn(lower,upper)
        else target.coerceIn(lower,upper)
    }
    return LoopTextureTransform(sx,sy,
        offset(width,sx,region.left,region.right,focus.x,s.horizontal,targetRegion?.left,targetRegion?.right),
        offset(height,sy,region.top,region.bottom,focus.y,s.vertical,targetRegion?.top,targetRegion?.bottom))
}

/**
 * Per-shot motion decisions inspired by AutoFlip and Smart Video Reframing:
 * hold a nearly static scene, smooth a moving one with bounded acceleration,
 * never interpolate across a hard cut. This is a lightweight approximation,
 * not the original affine L1 linear program.
 */
internal fun smoothLoopFocus(samples: List<LoopFocusSample>, durationMs: Long): List<LoopFocusSample> {
    if (samples.isEmpty()) return emptyList()
    val sorted = samples.filter { it.timeMs in 0L..durationMs }.sortedBy { it.timeMs }.distinctBy { it.timeMs }
    if (sorted.isEmpty()) return emptyList()
    val scenes = mutableListOf<MutableList<LoopFocusSample>>()
    for (sample in sorted) {
        if (scenes.isEmpty() || sample.shotCut) scenes.add(mutableListOf())
        scenes.last().add(sample)
    }
    val result=mutableListOf<LoopFocusSample>()
    for (scene in scenes) {
        val stationary=scene.size>=3 && scene.maxOf { it.focus.x }-scene.minOf { it.focus.x }<.035f &&
            scene.maxOf { it.focus.y }-scene.minOf { it.focus.y }<.035f
        if(stationary) {
            val x=scene.map { it.focus.x }.sorted()[scene.size/2]
            val y=scene.map { it.focus.y }.sorted()[scene.size/2]
            result.addAll(scene.map { it.copy(focus=LoopFocus(x,y)) })
            continue
        }
        var previous=scene.first().focus
        var vx=0f; var vy=0f; var lastTime=scene.first().timeMs
        scene.forEachIndexed { i,sample ->
            val dt=((sample.timeMs-lastTime)/1000f).coerceIn(.05f,3f)
            // Bidirectional per-shot averaging prevents a one-frame false detection
            // from driving the camera. No adjacent scene is allowed into the kernel.
            var weight=0f; var x=0f; var y=0f
            for (neighbor in scene) {
                val delta=abs(neighbor.timeMs-sample.timeMs)
                if(delta>800L) continue
                val w=exp(-.5*(delta/280.0)*(delta/280.0)).toFloat()
                weight+=w; x+=neighbor.focus.x*w; y+=neighbor.focus.y*w
            }
            val desired=if(i==0 || weight<=0f) sample.focus else LoopFocus(x/weight,y/weight)
            fun velocity(old: Float, error: Float): Float {
                val target=if(abs(error)<.012f) 0f else (.8f*error/dt).coerceIn(-.16f,.16f)
                return target.coerceIn(old-.42f*dt,old+.42f*dt)
            }
            if(i>0) {
                vx=velocity(vx,desired.x-previous.x); vy=velocity(vy,desired.y-previous.y)
                previous=LoopFocus((previous.x+vx*dt).coerceIn(0f,1f),(previous.y+vy*dt).coerceIn(0f,1f))
            }
            result+=sample.copy(focus=previous)
            lastTime=sample.timeMs
        }
    }
    val first=result.first()
    // Closing a loop with distinct shots is a cut, never a pan through two faces.
    // Within one shot, ease to the start while letting face constraints win.
    val last=sorted.last()
    val firstPrimary=first.primary
    val lastPrimary=last.primary
    val endNear=abs(first.focus.x-last.focus.x)<.14f && abs(first.focus.y-last.focus.y)<.14f
    val primaryNear=if(firstPrimary!=null && lastPrimary!=null)
        firstPrimary.overlap(lastPrimary)>.25f else firstPrimary==null && lastPrimary==null
    val closeNaturally=scenes.size==1 && endNear && primaryNear
    // A distant end subject must not be pulled off-screen just to close the path.
    // The seam optimizer can reject this cut or choose a different boundary.
    if(closeNaturally) {
        for(i in result.indices) {
            val s=result[i]
            val u=((s.timeMs-durationMs*.75f)/(durationMs*.25f).coerceAtLeast(1f)).coerceIn(0f,1f)
            val b=u*u*(3f-2f*u)
            result[i]=s.copy(focus=LoopFocus(s.focus.x+(first.focus.x-s.focus.x)*b,s.focus.y+(first.focus.y-s.focus.y)*b))
        }
    }
    if(result.first().timeMs>0L) result.add(0,first.copy(timeMs=0L,shotCut=false))
    val endpoint=first.copy(timeMs=durationMs,shotCut=!closeNaturally)
    if(result.last().timeMs==durationMs) result[result.lastIndex]=endpoint
    else if(result.last().timeMs<durationMs) result.add(endpoint)
    return result
}
