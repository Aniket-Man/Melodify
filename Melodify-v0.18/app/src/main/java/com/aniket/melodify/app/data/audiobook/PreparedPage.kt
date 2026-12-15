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

    fun displayText(translated: Boolean): List<String>? =
        if (translated) narratedText?.takeIf { it.size == text.size && it.none(String::isBlank) } else text

    fun paragraphAt(position: Long): Int =
        if (timingsValid()) startsMs.indexOfLast { it <= position }.coerceAtLeast(0) else 0

    fun seekStart(paragraph: Int, durationMs: Long = 0): Long? =
        startsMs.getOrNull(paragraph)?.takeIf { timingsValid() && (durationMs <= 0 || it < durationMs) }

    fun timingsValid(): Boolean = text.isNotEmpty() && startsMs.size == text.size &&
        startsMs.firstOrNull() == 0L && startsMs.zipWithNext().all { (a, b) -> b > a }
}
