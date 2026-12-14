package com.aniket.melodify.app.ui.player

fun main() {
    check(scrubFillFraction(-10, 1000) == 0f)
    check(scrubFillFraction(1500, 1000) == 1f)
    check(scrubFillFraction(500, 1000) == 0.5f)
    check(scrubFillFraction(500, 0) == 0f)
    check(scrubSeekMs(.25f, 123_456) == 30_864L)
    check(scrubSeekMs(2f, 2000) == 2000L)
    check(scrubSeekMs(Float.NaN, 2000) == 0L)
    check(scrubClock(10_102, 120_800) == scrubClock(10_122, 120_800))
    check(scrubClock(11_000, 120_800).elapsedSeconds == 11L)
    check(scrubClock(0, 0).remainingSeconds == null)
    check(scrubAccessibilityFraction(.342f) == scrubAccessibilityFraction(.340f))
    println("11 scrubber fraction, clock and accessibility checks passed")
}
