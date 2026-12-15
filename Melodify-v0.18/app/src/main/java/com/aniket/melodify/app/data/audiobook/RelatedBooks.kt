package com.aniket.melodify.app.data.audiobook

import java.text.Normalizer
import java.util.Locale

private val marks = Regex("\\p{M}+")
private val editionSuffix = Regex("\\s*\\((?:version|edition|unabridged|abridged|dramatic reading)\\b[^)]*\\)\\s*$", RegexOption.IGNORE_CASE)
private val separators = Regex("[^\\p{L}\\p{N}]+")
private fun authorKey(name: String): String = Normalizer.normalize(name, Normalizer.Form.NFKD)
    .replace(marks, "").lowercase(Locale.ROOT).replace(separators, " ").trim()
private fun workKey(title: String): String =
    authorKey(title.replace(editionSuffix, "")).removePrefix("the ").trim()

internal fun relatedByAuthor(book: Audiobook, candidates: List<Audiobook>): List<Audiobook> {
    val author = authorKey(book.author)
    val work = workKey(book.title)
    if (author.isBlank() || author in setOf("unknown", "various", "anonymous", "unknown author")) return emptyList()
    return candidates.asSequence()
        .filter { it.id != book.id && it.isPdf == book.isPdf && authorKey(it.author) == author }
        .filter { val key = workKey(it.title); key.isNotBlank() && key != work }
        .sortedBy { workKey(it.title) }
        .distinctBy { workKey(it.title) }
        .take(12)
        .toList()
}
