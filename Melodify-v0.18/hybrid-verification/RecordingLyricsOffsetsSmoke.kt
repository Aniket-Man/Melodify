package com.aniket.melodify.app.data.hybrid

fun main() {
    val offsets = RecordingLyricsOffsets
    val songA = offsets.key("studio|Artist|Song")
    val songB = offsets.key("live|Artist|Song")
    check(songA != songB && songA.length == 64)
    check(songA == offsets.key("studio|Artist|Song"))
    val first = offsets.save("", songA, -200)
    val both = offsets.save(first, songB, 400)
    check(offsets.effective(songA, offsets.decode(both), 80) == -200L)
    check(offsets.effective(songB, offsets.decode(both), 80) == 400L)
    check(offsets.effective(null, offsets.decode(both), 75) == 75L)
    check(offsets.effective(offsets.key("new"), offsets.decode(both), 75) == 75L)
    check(offsets.effective(songA, offsets.decode(offsets.save(both, songA, 0)), 75) == 0L)
    check(offsets.effective(songA, offsets.decode(offsets.save(both, songA, 15_000)), 75) == 10000L)
    check(offsets.decode("path/to/file:12\n$songB:400\n$songA:corrupt") == mapOf(songB to 400L))
    var capped = first
    repeat(201) { capped = offsets.save(capped, offsets.key("unique$it"), it.toLong()) }
    check(offsets.decode(capped).size == 200 && songA !in offsets.decode(capped))
    println("10 recording lyric offset checks passed")
}
