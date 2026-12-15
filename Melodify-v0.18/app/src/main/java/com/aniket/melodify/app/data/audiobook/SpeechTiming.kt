package com.aniket.melodify.app.data.audiobook

import java.text.BreakIterator
import java.util.Locale
import kotlinx.serialization.Serializable

@Serializable
internal enum class TimingPrecision { UNAVAILABLE, PARAGRAPH, SENTENCE, WORD }

@Serializable
internal data class SpeechCue(
    val paragraph: Int,
    val start: Int,
    val end: Int,
    val fromMs: Long,
    val untilMs: Long,
    val precision: TimingPrecision,
)

internal data class EngineRange(val start: Int, val end: Int, val frame: Int)
internal data class PcmSegment(val sampleRate: Int, val frames: Long)
internal data class NarrationTiming(val paragraphs: List<Long>, val cues: List<SpeechCue>)

private fun BreakIterator.ranges(text: String): List<IntRange> {
    setText(text)
    return buildList {
        var from = this@ranges.first()
        var to = this@ranges.next()
        while (to != BreakIterator.DONE) {
            add(from until to)
            from = to
            to = this@ranges.next()
        }
    }
}

/** Engine markers are useful only when their offsets refer to the PCM that was successfully appended. */
internal fun verifiedSpeechCues(
    text: String,
    locale: Locale,
    paragraph: Int,
    textOffset: Int,
    audioOffsetMs: Long,
    pcm: PcmSegment,
    markers: List<EngineRange>,
): List<SpeechCue> {
    if (pcm.sampleRate <= 0 || pcm.frames <= 0L || markers.isEmpty() || markers.size > 3_000) return emptyList()
    if (markers.any { it.frame < 0 || it.frame >= pcm.frames || it.start !in text.indices ||
            it.end !in (it.start + 1)..text.length ||
            Character.isLowSurrogate(text[it.start]) || it.end < text.length && Character.isLowSurrogate(text[it.end])
        } || markers.zipWithNext().any { (a, b) -> a.frame >= b.frame || a.end > b.start }) return emptyList()
    val words = BreakIterator.getWordInstance(locale).ranges(text)
        .filter { range -> range.any { text[it].isLetterOrDigit() } }.toSet()
    val sentences = BreakIterator.getSentenceInstance(locale).ranges(text)
        .mapNotNull { range ->
            val first = range.firstOrNull { text[it].isLetterOrDigit() } ?: return@mapNotNull null
            val last = range.lastOrNull { !text[it].isWhitespace() } ?: return@mapNotNull null
            first..last
        }
    val byStart = markers.associateBy(EngineRange::start)
    fun cue(range: IntRange, from: Long, to: Long, level: TimingPrecision): SpeechCue? {
        val start = audioOffsetMs + from * 1000 / pcm.sampleRate
        val end = audioOffsetMs + to * 1000 / pcm.sampleRate
        return if (end > start) SpeechCue(paragraph, textOffset + range.first, textOffset + range.last + 1, start, end, level) else null
    }
    return buildList {
        for ((i, range) in sentences.withIndex()) {
            val marker = byStart[range.first] ?: continue
            val next = sentences.getOrNull(i + 1)
            val end = if (next == null) pcm.frames else byStart[next.first]?.frame?.toLong() ?: continue
            cue(range, marker.frame.toLong(), end, TimingPrecision.SENTENCE)?.let(::add)
        }
        for ((i, marker) in markers.withIndex()) {
            val range = marker.start until marker.end
            if (range !in words) continue
            val end = markers.getOrNull(i + 1)?.frame?.toLong() ?: pcm.frames
            cue(range, marker.frame.toLong(), end, TimingPrecision.WORD)?.let(::add)
        }
    }
}

/** Keep offsets into the exact synthesis input, including text with no terminal punctuation. */
internal fun sentenceRanges(text: String, locale: Locale): List<IntRange> =
    BreakIterator.getSentenceInstance(locale).ranges(text).mapNotNull { range ->
        val start = range.firstOrNull { !text[it].isWhitespace() } ?: return@mapNotNull null
        start..(range.lastOrNull { !text[it].isWhitespace() } ?: return@mapNotNull null)
    }

internal fun markerProgress(positionMs: Long, startMs: Long, endMs: Long): Float =
    if (endMs <= startMs) 0f else ((positionMs - startMs).toDouble() / (endMs - startMs)).coerceIn(0.0, 1.0).toFloat()
