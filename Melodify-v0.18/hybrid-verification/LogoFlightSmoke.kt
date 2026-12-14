package com.aniket.melodify.app.ui.common

fun main() {
    val window = LogoBounds(0f, 0f, 1080f, 2400f)
    val tile = LogoBounds(420f, 1050f, 240f, 240f)
    val target = LogoBounds(42f, 110f, 80f, 80f)
    val source = tile.scaled(SPLASH_ART_FRACTION)
    check(window.contains(tile) && window.contains(target))
    check(!window.contains(target.copy(x = -300f)))
    check(!window.contains(target.copy(width = 0f)))
    check(source.centerX == tile.centerX && source.centerY == tile.centerY)
    val start = logoFlightFrame(source, target, 0f, 0f)
    check(start.tileAlpha == 1f && start.glowAlpha == 0f)
    check(kotlin.math.abs(start.mark.centerX - source.centerX) < 0.01f)
    val mid = logoFlightFrame(source, target, 0.5f, 0.5f)
    check(mid.tileAlpha == 0f && mid.glowAlpha > 0.9f)
    check(mid.mark.centerY < (source.centerY + target.centerY) / 2f)
    val end = logoFlightFrame(source, target, 1f, 1f)
    check(end.mark == target && end.tileAlpha == 0f && end.glowAlpha < 0.01f)
    println("9 logo geometry and animation curve checks passed")
}
