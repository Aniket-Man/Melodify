package com.aniket.melodify.app.data.audiobook

import kotlinx.serialization.Serializable

/** The ordered original paragraphs are anchors for every rendition of this PDF page. */
@Serializable
internal data class PreparedPage(
    val text: List<String>,
    val startsMs: List<Long>,
    val narratedText: List<String>? = null,
    val cues: List<SpeechCue> = emptyList(),
    val precision: TimingPrecision = if (text.isNotEmpty() && startsMs.size == text.size) TimingPrecision.PARAGRAPH else TimingPrecision.UNAVAILABLE,
    // Text offsets into the original passage, attached only by sentence-by-sentence synthesis.
    val sourceCues: List<SpeechCue> = emptyList(),
    val sourceOffset: Int = 0,
) {
    fun activeCue(paragraph: Int, positionMs: Long, displayed: String, durationMs: Long = 0): SpeechCue? {
        if (!timingsValid() || paragraphAt(positionMs) != paragraph ||
            durationMs > 0 && positionMs >= durationMs || positionMs < 0
        ) return null
        return cues.asSequence().filter { cue ->
            cue.paragraph == paragraph && cue.precision >= TimingPrecision.SENTENCE &&
                cue.start in displayed.indices && cue.end in (cue.start + 1)..displayed.length &&
                cue.fromMs >= startsMs[paragraph] && cue.untilMs > cue.fromMs &&
                positionMs >= cue.fromMs && positionMs < cue.untilMs
        }.maxByOrNull { it.precision }
    }

    fun activeSentence(paragraph: Int, positionMs: Long, displayed: String): SpeechCue? =
        sentenceCues(paragraph, displayed).firstOrNull { positionMs >= it.fromMs && positionMs < it.untilMs }

    fun activeSourceSentence(paragraph: Int, positionMs: Long): SpeechCue? = sourceCues.firstOrNull {
        it.paragraph == paragraph && it.precision == TimingPrecision.SENTENCE &&
            positionMs in it.fromMs until it.untilMs && it.start >= 0 && it.end > it.start
    }?.let { it.copy(start = it.start + sourceOffset, end = it.end + sourceOffset) }

    private fun sentenceCues(paragraph: Int, displayed: String): List<SpeechCue> {
        val start = startsMs.getOrNull(paragraph) ?: return emptyList()
        val end = startsMs.getOrNull(paragraph + 1) ?: Long.MAX_VALUE
        return cues.filter { it.paragraph == paragraph && it.precision == TimingPrecision.SENTENCE &&
            it.start in displayed.indices && it.end in (it.start + 1)..displayed.length &&
            it.fromMs >= start && it.untilMs in (it.fromMs + 1)..end }
            .distinctBy { it.fromMs }.sortedBy { it.fromMs }
    }

    fun readerSegments(displayed: List<String>): List<Triple<Long, Long, String>> {
        if (!timingsValid() || displayed.size != text.size) return emptyList()
        return displayed.flatMapIndexed { paragraph, line ->
            val verified = sentenceCues(paragraph, line)
            val coversLine = verified.isNotEmpty() &&
                line.take(verified.first().start).isBlank() && line.drop(verified.last().end).isBlank() &&
                verified.zipWithNext().all { (a, b) -> a.end <= b.start &&
                    a.untilMs <= b.fromMs && line.substring(a.end, b.start).isBlank() }
            if (coversLine) verified.map { Triple(it.fromMs, it.untilMs, line.substring(it.start, it.end)) }
            else listOf(Triple(startsMs[paragraph], startsMs.getOrNull(paragraph + 1) ?: startsMs[paragraph], line))
        }
    }

    fun displayText(translated: Boolean): List<String>? =
        if (translated) narratedText?.takeIf { it.size == text.size && it.none(String::isBlank) } else text

    fun paragraphAt(position: Long): Int =
        if (timingsValid()) startsMs.indexOfLast { it <= position }.coerceAtLeast(0) else 0

    fun seekStart(paragraph: Int, durationMs: Long = 0): Long? =
        startsMs.getOrNull(paragraph)?.takeIf { timingsValid() && (durationMs <= 0 || it < durationMs) }

    fun timingsValid(): Boolean = text.isNotEmpty() && startsMs.size == text.size &&
        startsMs.firstOrNull() == 0L && startsMs.zipWithNext().all { (a, b) -> b > a }
}
