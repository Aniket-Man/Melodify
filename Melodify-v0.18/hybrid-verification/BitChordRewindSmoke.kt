package com.aniket.melodify.app.ui.player

fun main() {
    check(bitChordRewoundBeforeHighlight(105_000, 135_000))
    check(!bitChordRewoundBeforeHighlight(134_600, 135_000))
    check(!bitChordRewoundBeforeHighlight(135_600, 135_000))
    check(!bitChordRewoundBeforeHighlight(190_000, 135_000))
    check(!bitChordRewoundBeforeHighlight(-1, 135_000))
    check(bitChordRewoundBeforeHighlight(0, 135_000))
    println("6 Best Part rewind and boundary checks passed")
}
