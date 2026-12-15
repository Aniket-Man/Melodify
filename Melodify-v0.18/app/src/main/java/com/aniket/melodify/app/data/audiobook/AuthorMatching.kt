package com.aniket.melodify.app.data.audiobook

internal fun hasAuthorName(name: String): Boolean = name.trim().lowercase(java.util.Locale.ROOT)
    .let { it.length >= 2 && it !in setOf("unknown", "various", "anonymous", "unknown author") }

internal fun selectAuthorIdentity(anchorIds: List<String>, candidateIds: List<String>): String? {
    val anchor = anchorIds.distinct()
    return if (anchor.isNotEmpty()) anchor.singleOrNull() else candidateIds.distinct().singleOrNull()
}

internal fun bookAuthorKey(name: String): String = normalizedBookSearch(name)
    .replace(Regex("[^\\p{L}\\p{N}\\p{M}]+"), " ").trim()
    .replace(Regex("^(sir|dame) "), "")
