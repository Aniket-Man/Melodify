package com.aniket.melodify.app.data.audiobook

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Keep existing paragraph cache entries, but open a translator just once for the missing
 * sentences on this page. The engine still translates each sentence separately so the PDF
 * and translated cue boundaries remain one-to-one at the sentence level. */
internal suspend fun translateUncachedParagraphs(
    source: List<List<String>>,
    readCached: (Int) -> List<String>?,
    writeCached: (Int, List<String>) -> Unit,
    translate: suspend (List<String>) -> List<String>,
): List<List<String>> {
    val result = source.mapIndexed { index, paragraph ->
        readCached(index)?.takeIf { it.size == paragraph.size && it.none(String::isBlank) }
    }.toMutableList()
    val missing = result.indices.filter { result[it] == null }
    if (missing.isEmpty()) return result.map { checkNotNull(it) }

    currentCoroutineContext().ensureActive()
    val sentences = missing.flatMap(source::get)
    val translated = if (sentences.isEmpty()) emptyList() else translate(sentences)
    if (translated.size != sentences.size || translated.any(String::isBlank)) {
        throw BookException("This passage couldn’t be translated. Try again or choose the original language.")
    }
    var next = 0
    for (part in missing) {
        currentCoroutineContext().ensureActive()
        val end = next + source[part].size
        val paragraph = translated.subList(next, end).toList()
        result[part] = paragraph
        writeCached(part, paragraph)
        next = end
    }
    return result.map { checkNotNull(it) }
}
