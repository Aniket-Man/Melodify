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
