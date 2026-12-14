package com.aniket.melodify.app.ui.feed

/** Uses the current listener's ranking. Missing artwork must not erase a playable pick. */
internal fun <T> topPickPosters(ranked: List<T>, videoId: (T) -> String): List<T> =
    ranked.asSequence()
        .filter { videoId(it).isNotBlank() }
        .distinctBy(videoId)
        .take(14)
        .toList()
