package com.aniket.melodify.app.data.audiobook

internal data class ReadRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun isUsable(): Boolean = listOf(left, top, right, bottom).all { it.isFinite() && it in -0.02f..1.02f } &&
        left < right && top < bottom && right > 0 && left < 1 && bottom > 0 && top < 1
    fun clipped() = ReadRect(left.coerceIn(0f, 1f), top.coerceIn(0f, 1f), right.coerceIn(0f, 1f), bottom.coerceIn(0f, 1f))
    fun union(other: ReadRect) = ReadRect(minOf(left, other.left), minOf(top, other.top), maxOf(right, other.right), maxOf(bottom, other.bottom))
    fun contains(x: Float, y: Float): Boolean = x in left..right && y in top..bottom
}

internal fun verifiedParagraphRegions(
    source: List<String>,
    extracted: List<Pair<String, List<ReadRect>>>,
): List<List<ReadRect>> {
    if (source.size != extracted.size) return emptyList()
    fun normalized(s: String) = s.replace("\u00ad", "").replace(Regex("[\\s\\u00a0]+"), " ").trim()
    if (source.indices.any {
            normalized(source[it]) != normalized(extracted[it].first) ||
                extracted[it].second.isEmpty() || extracted[it].second.any { rect -> !rect.isUsable() }
        }) return emptyList()
    return extracted.map { it.second }
}
