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

internal const val MITHI_READY_PAGES = 4

/** Prefer an explicit start in the outline; never guess beyond an early part of the PDF. */
internal fun pdfNarrationStart(book: Audiobook): Int {
    val end = minOf(book.pages, 80, maxOf(12, book.pages / 4))
    val headings = book.headings.filter { it.page in book.firstReadablePage until end }
        .sortedBy(BookHeading::page)
    val main = Regex("""^(?:chapter\s+(?:0?1|one|i)|अध्याय\s*(?:1|१|एक)|অধ্যায়\s*(?:1|১|এক))(?=\s|[.:–—-]|$)""",
        RegexOption.IGNORE_CASE)
    val intro = Regex("""^(?:introduction|prologue|ভূমিকা|प्रस्तावना)(?=\s|[.:–—-]|$)""", RegexOption.IGNORE_CASE)
    return headings.firstOrNull { main.containsMatchIn(it.title.trim()) }?.page
        ?: headings.firstOrNull { intro.containsMatchIn(it.title.trim()) }?.page
        ?: book.firstReadablePage
}

internal fun mithiStartupPages(index: Int, pageCount: Int, fresh: Boolean): IntRange {
    if (index !in 0 until pageCount) return IntRange.EMPTY
    return index..(index + if (fresh && index < pageCount - 1) 1 else 0)
}
