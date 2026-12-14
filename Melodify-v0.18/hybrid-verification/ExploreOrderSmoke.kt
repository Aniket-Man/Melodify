package com.aniket.melodify.app.ui.moods

fun main() {
    data class Group(val title: String, val items: List<String>)
    fun order(vararg groups: Group) = continuousExploreTiles(groups.toList(), Group::title, Group::items) { it }
    check(order(Group("For you", listOf("Chill", "Hindi")),
        Group("Moods", listOf("Chill", "Commute")),
        Group("Genres", listOf("Bengali", "Hindi"))) == listOf("Chill", "Commute", "Bengali", "Hindi"))
    check(order(Group("Shortcuts", listOf("Hindi")), Group("Moods", listOf("Chill")),
        Group("Genres", listOf("Bengali", "Hindi"))) == listOf("Chill", "Bengali", "Hindi"))
    check(order(Group("Moods", emptyList())).isEmpty())
    check(order(Group("Genres", (1..70).map(Int::toString))).size == 70)
    println("4 Explore order checks passed")
}
