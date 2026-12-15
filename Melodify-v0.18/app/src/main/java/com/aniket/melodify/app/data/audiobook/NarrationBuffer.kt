package com.aniket.melodify.app.data.audiobook

internal fun narrationLookAhead(current: Int, pageCount: Int, window: Int = 24): IntRange {
    if (current !in 0 until pageCount || window <= 0) return IntRange.EMPTY
    val end = (current.toLong() + window).coerceAtMost(pageCount.toLong() - 1).toInt()
    return (current + 1)..end
}

internal fun hasBookPreloadBuffer(position: Long, buffered: Long, duration: Long, speed: Float): Boolean {
    val ahead = buffered - position
    return ahead >= 15_000 * speed.coerceAtLeast(1f) ||
        (ahead >= 3_000 && duration > 0 && buffered >= duration)
}

internal fun narrationBufferTarget(speed: Float): Long = (180_000 * speed.coerceAtLeast(1f)).toLong()


internal data class PassageAddress(val paragraph: Int, val piece: Int = 0)

/** Use sentence boundaries for a long PDF paragraph while retaining its source paragraph ID. */
internal fun narrationPieces(text: String, language: String, targetChars: Int = 400): List<String> {
    if (text.length <= targetChars) return listOf(text)
    val breaks = java.text.BreakIterator.getSentenceInstance(java.util.Locale.forLanguageTag(language))
    breaks.setText(text)
    return buildList {
        var start = breaks.first()
        var previous = start
        var end = breaks.next()
        while (end != java.text.BreakIterator.DONE) {
            if (end - start > targetChars && previous > start) {
                add(text.substring(start, previous).trim())
                start = previous
            }
            previous = end
            end = breaks.next()
        }
        if (start < text.length) add(text.substring(start).trim())
    }
}

internal fun narrationPassages(source: List<String>, language: String): List<PassageAddress> =
    source.flatMapIndexed { paragraph, text -> narrationPieces(text, language).indices.map { PassageAddress(paragraph, it) } }
