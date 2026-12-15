package com.aniket.melodify.app.data.audiobook

import java.util.Locale

internal data class AudiobookRecommendations(
    val books: List<Audiobook> = emptyList(),
    val personalized: Boolean = false,
)

private val tags = mapOf(
    "200" to setOf("fantasy", "family"), "443" to setOf("fantasy", "family"),
    "332" to setOf("fantasy", "family"), "254" to setOf("romance", "society"),
    "620" to setOf("romance", "society"), "661" to setOf("romance", "society"),
    "140" to setOf("family", "fantasy"), "4135" to setOf("mystery", "adventure"),
    "449" to setOf("adventure", "family"), "56" to setOf("family"),
    "175" to setOf("family", "society"), "5618" to setOf("science-fiction", "adventure"),
    "6987" to setOf("science-fiction", "mystery"),
)
private val edition = Regex("\\s*\\((?:version|edition|abridged|unabridged|dramatic reading)\\b[^)]*\\)\\s*$", RegexOption.IGNORE_CASE)
private fun String.normal() = lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
private fun Audiobook.workKey() = author.normal() + "|" + title.replace(edition, "").normal().removePrefix("the ")

internal fun recommendAudiobooks(
    catalogue: List<Audiobook>,
    progress: List<BookProgress>,
    day: Long,
    limit: Int = 8,
): AudiobookRecommendations {
    val published = catalogue.filter { !it.isPdf && it.id.startsWith("lv-") && it.sectionCount > 0 }
    if (published.isEmpty() || limit <= 0) return AudiobookRecommendations()
    val byId = published.associateBy(Audiobook::id)
    val meaningful = progress.asSequence().sortedByDescending(BookProgress::updatedAt)
        .filter { it.section > 0 || it.positionMs >= 20_000 }
        .mapNotNull { byId[it.bookId] }
        .distinctBy(Audiobook::workKey)
        .toList()
    val listened = meaningful.mapTo(hashSetOf(), Audiobook::workKey)
    val signals = meaningful.take(6)
    val authorWeights = hashMapOf<String, Int>()
    val tagWeights = hashMapOf<String, Int>()
    signals.forEachIndexed { i, heard ->
        val weight = signals.size - i
        val author = heard.author.normal()
        if (author.isNotBlank()) authorWeights[author] = (authorWeights[author] ?: 0) + weight
        tags[heard.id.removePrefix("lv-")].orEmpty().forEach { tag ->
            tagWeights[tag] = (tagWeights[tag] ?: 0) + weight
        }
    }
    fun score(book: Audiobook): Int {
        val sameAuthor = authorWeights[book.author.normal()] ?: 0
        val similar = tags[book.id.removePrefix("lv-")].orEmpty().sumOf { tagWeights[it] ?: 0 }
        return sameAuthor * 20 + similar
    }
    val ranked = published.filterNot { it.workKey() in listened }.sortedWith(
        compareByDescending<Audiobook>(::score)
            .thenByDescending { it.id.removePrefix("lv-") in LibriVox.starterIds }
            .thenBy { (it.id.hashCode() * 0x9e3779b9L xor day * 0xbf58476dL).ushr(1) }
            .thenBy(Audiobook::id),
    ).distinctBy(Audiobook::workKey)
    return AudiobookRecommendations(ranked.take(limit), ranked.firstOrNull()?.let { score(it) > 0 } ?: false)
}
