package com.aniket.melodify.app.ui.common

import kotlin.math.abs
import kotlin.math.sin

internal const val LOGO_FLIGHT_MS = 500
private const val LOGO_TILE_FADE_START = 0.12f
internal const val LOGO_TILE_FADE_END = 0.34f
// XML adds a 14% inset on each side. The bitmap has a 267px tile on a 432px transparent canvas.
internal const val SPLASH_IMAGE_FRACTION = 0.72f
internal const val SPLASH_ART_FRACTION = SPLASH_IMAGE_FRACTION * 267f / 432f

internal fun logoTileAlpha(progress: Float): Float =
    1f - ((progress - LOGO_TILE_FADE_START) / (LOGO_TILE_FADE_END - LOGO_TILE_FADE_START)).coerceIn(0f, 1f)

internal data class LogoBounds(val x: Float, val y: Float, val width: Float, val height: Float) {
    val centerX: Float get() = x + width / 2f
    val centerY: Float get() = y + height / 2f

    fun contains(other: LogoBounds): Boolean = width > 0 && height > 0 &&
        other.width > 0 && other.height > 0 &&
        other.x >= x - 1 && other.y >= y - 1 &&
        other.x + other.width <= x + width + 1 && other.y + other.height <= y + height + 1

    fun scaled(fraction: Float): LogoBounds = LogoBounds(
        centerX - width * fraction / 2f, centerY - height * fraction / 2f,
        width * fraction, height * fraction,
    )
}

internal data class LogoFlightFrame(val mark: LogoBounds, val tileAlpha: Float, val glowAlpha: Float)

internal fun logoFlightFrame(
    source: LogoBounds, target: LogoBounds, progress: Float, easedTravel: Float,
): LogoFlightFrame {
    val w = source.width + (target.width - source.width) * easedTravel
    val h = source.height + (target.height - source.height) * easedTravel
    val x = source.centerX + (target.centerX - source.centerX) * easedTravel
    val y = source.centerY + (target.centerY - source.centerY) * easedTravel
    // A small arc, ending at the actual measured header mark.
    val rise = (abs(source.centerY - target.centerY) * 0.085f).coerceAtMost(source.height * 0.40f)
    val arc = 4f * easedTravel * (1f - easedTravel) * rise
    val tileAlpha = logoTileAlpha(progress)
    val glow = sin((progress.coerceIn(0f, 1f) * Math.PI)).toFloat().coerceAtLeast(0f)
    return LogoFlightFrame(LogoBounds(x - w / 2f, y - h / 2f - arc, w, h), tileAlpha, glow)
}
