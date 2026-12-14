package com.aniket.melodify.app.ui.feed

fun main() {
    val ranked = listOf(7, 2, 5, 7, -1, 9, 3)
    val ids = { x: Int -> if (x < 0) " " else "id$x" }
    check(topPickPosters(ranked, ids) == listOf(7, 2, 5, 9, 3))
    check(topPickPosters(emptyList(), ids).isEmpty())
    check(topPickPosters(listOf(-1), ids).isEmpty())
    check(topPickPosters((50 downTo 1).toList(), ids) == (50 downTo 37).toList())
    check(topPickPosters(listOf(4, 3, 2), ids) != topPickPosters(listOf(3, 4, 2), ids))
    println("5 Top Picks tests passed")
}
