package com.aniket.melodify.app.data.audiobook

@kotlinx.serialization.Serializable
internal data class ReadRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun isUsable(): Boolean = listOf(left, top, right, bottom).all { it.isFinite() && it in -0.02f..1.02f } &&
        left < right && top < bottom && right > 0 && left < 1 && bottom > 0 && top < 1
    fun clipped() = ReadRect(left.coerceIn(0f, 1f), top.coerceIn(0f, 1f), right.coerceIn(0f, 1f), bottom.coerceIn(0f, 1f))
    fun union(other: ReadRect) = ReadRect(minOf(left, other.left), minOf(top, other.top), maxOf(right, other.right), maxOf(bottom, other.bottom))
    fun contains(x: Float, y: Float): Boolean = x in left..right && y in top..bottom
}

private val wordSpacing = Regex("[\\s\\u00a0]+")
private fun matchableText(text: String): String =
    java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFC)
        .replace("\u00ad", "").replace(wordSpacing, " ").trim()

/** Match ordered text, never just coordinates or similar-looking words. OCR and PDF extraction
 * may split the exact same text into different groups. An ambiguous/untrusted group draws no glow. */
internal fun verifiedParagraphRegions(
    source: List<String>,
    extracted: List<Pair<String, List<ReadRect>>>,
): List<List<ReadRect>> {
    if (source.isEmpty() || extracted.isEmpty()) return emptyList()
    val spoken = source.map(::matchableText)
    val found = extracted.map { matchableText(it.first) }
    if (spoken.any(String::isBlank) || found.any(String::isBlank) ||
        spoken.joinToString(" ") != found.joinToString(" ")) return emptyList()

    val ranges = found.runningFold(0) { start, value -> start + value.length + 1 }
    var start = 0
    var cursor = 0
    val mapped = spoken.map { item ->
        val end = start + item.length
        while (cursor < found.size && ranges[cursor + 1] - 1 <= start) cursor++
        val bounds = mutableListOf<ReadRect>()
        var ambiguous = false
        var i = cursor
        while (i < found.size && ranges[i] < end) {
            val finish = ranges[i + 1] - 1
            val rects = extracted[i].second
            if (ranges[i] < start || finish > end || rects.isEmpty() || rects.any { !it.isUsable() }) ambiguous = true
            else bounds += rects.map(ReadRect::clipped)
            i++
        }
        start = end + 1
        if (ambiguous) emptyList() else bounds.toList()
    }
    return mapped.takeIf { entries -> entries.any { it.isNotEmpty() } }.orEmpty()
}

/** PDF ink is only used after a verified match; otherwise show the actual narration separately. */
internal data class PdfGlowCue(val rects: List<ReadRect> = emptyList(), val spokenPassage: String? = null)

internal fun pdfGlowCue(
    active: Int,
    regions: List<List<ReadRect>>,
    narrated: List<String>,
): PdfGlowCue {
    val passage = narrated.getOrNull(active)?.takeIf(String::isNotBlank) ?: return PdfGlowCue()
    val verified = regions.getOrNull(active).orEmpty().takeIf { it.all(ReadRect::isUsable) }.orEmpty()
    return if (verified.isEmpty()) PdfGlowCue(spokenPassage = passage) else PdfGlowCue(rects = verified)
}

internal data class ReadGlyph(val start: Int, val end: Int, val box: ReadRect)
internal data class PdfSentenceMarker(val rects: List<ReadRect>, val spokenPassage: String? = null, val progressive: Boolean = false)

internal fun pdfSentenceCue(
    active: Int,
    sentence: SpeechCue?,
    source: List<String>,
    regions: List<List<ReadRect>>,
    glyphs: List<List<ReadGlyph>>,
    narrated: List<String>,
    verifiedSource: Boolean = false,
): PdfSentenceMarker {
    val passage = narrated.getOrNull(active)?.takeIf(String::isNotBlank) ?: return PdfSentenceMarker(emptyList())
    val original = source.getOrNull(active)
    if (sentence == null || original == null || (!verifiedSource && original != passage) ||
        sentence.start !in original.indices || sentence.end !in (sentence.start + 1)..original.length) {
        // A translation without explicit source cues cannot be aligned by text similarity.
        val fallback = if (original == passage) regions.getOrNull(active).orEmpty().filter(ReadRect::isUsable) else emptyList()
        return if (fallback.isEmpty()) PdfSentenceMarker(emptyList(), passage) else PdfSentenceMarker(fallback)
    }
    val hits = glyphs.getOrNull(active).orEmpty().filter { it.start < sentence.end && it.end > sentence.start }
    val spoken = if (verifiedSource && original != passage) passage else original.substring(sentence.start, sentence.end)
    val covered = (sentence.start until sentence.end).all { index ->
        original[index].isWhitespace() || hits.any { index >= it.start && index < it.end } }
    if (hits.isEmpty() || !covered || hits.any { it.start < sentence.start || it.end > sentence.end || !it.box.isUsable() }) {
        val fullPassage = original.take(sentence.start).isBlank() && original.drop(sentence.end).isBlank()
        val fallback = regions.getOrNull(active).orEmpty().filter(ReadRect::isUsable)
        return if (fullPassage && fallback.isNotEmpty()) PdfSentenceMarker(fallback, progressive = true)
            else PdfSentenceMarker(emptyList(), spoken)
    }
    val lines = mutableListOf<ReadRect>()
    hits.forEach { glyph ->
        val box = glyph.box.clipped()
        val last = lines.lastOrNull()
        if (last != null && minOf(last.bottom, box.bottom) > maxOf(last.top, box.top) &&
            box.left >= last.left && box.left - last.right < .035f
        ) lines[lines.lastIndex] = last.union(box) else lines += box
    }
    return PdfSentenceMarker(lines, progressive = true)
}
