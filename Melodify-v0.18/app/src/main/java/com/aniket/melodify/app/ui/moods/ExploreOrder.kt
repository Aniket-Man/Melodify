package com.aniket.melodify.app.ui.moods

/** The full groups define order, not the repeated shortcuts before them. */
internal fun <G, T> continuousExploreTiles(
    groups: List<G>, title: (G) -> String, items: (G) -> List<T>, key: (T) -> String,
): List<T> {
    val seen = HashSet<String>()
    return groups.asReversed().asSequence()
        .filterNot { title(it).trim().equals("For you", ignoreCase = true) }
        .flatMap { items(it).asReversed().asSequence() }
        .filter { seen.add(key(it)) }
        .toList().asReversed()
}
