package com.aniket.melodify.app.data.hybrid

fun main() {
    fun parse(s: String) = PlaylistCsv.read(s.reader())
    check(parse("Track,Artist\nOne,Two") == listOf(ImportedSong("One", "Two")))
    check(parse("\uFEFFTrack,Artist\r\n\"Live, 2024\",\"A \"\"B\"\"\"\r\n") ==
        listOf(ImportedSong("Live, 2024", "A \"B\"")))
    check(parse("Artist Name(s),Album Name,Track Name\nAr,Al,Hi") == listOf(ImportedSong("Hi", "Ar")))
    check(parse("Track,Artist\n\"Two\nLines\",Us")[0].title == "Two\nLines")
    check(parse("Track,Artist\n ,Nobody\n").isEmpty())
    check(runCatching { parse("title,year\nT,2024") }.isFailure)
    check(runCatching { parse("Track,Artist\n\"unclosed") }.isFailure)
    check(runCatching { parse("Track,Artist\n" + "a,b\n".repeat(501)) }.isFailure)
    check(runCatching { parse("Track,Artist\n" + "a".repeat(8193) + ",b\n") }.isFailure)
    println("9 playlist CSV checks passed")
}
