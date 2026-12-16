package com.aniket.melodify.app.data.audiobook

import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Assemble offline sentence segments into the same WAV and timing format as Android narration.
 * Timestamps are measured from decoded PCM, not inferred word timings.
 * The caller owns the destination staging file and publishes it only after success.
 */
internal suspend fun preparePdfSentenceAudio(
    paragraphs: List<String>,
    utteranceRanges: List<List<IntRange>>,
    destination: File,
    renderSentence: suspend (text: String, staging: File) -> Unit,
): NarrationTiming {
    require(utteranceRanges.size == paragraphs.size)
    val segment = File.createTempFile("voice-sentence-", ".wav", destination.parentFile)
    val offsets = mutableListOf<Long>()
    val cues = mutableListOf<SpeechCue>()
    try {
        WavPage(destination).use { wav ->
            for ((index, paragraph) in paragraphs.withIndex()) {
                offsets += wav.durationMs
                var lastEnd = 0
                for (range in utteranceRanges[index]) {
                    if (range.isEmpty()) continue
                    require(range.first >= lastEnd && range.last < paragraph.length)
                    lastEnd = range.last + 1
                    val sentence = paragraph.substring(range)
                    if (sentence.isBlank()) continue
                    currentCoroutineContext().ensureActive()
                    segment.outputStream().use { }
                    renderSentence(sentence, segment)
                    currentCoroutineContext().ensureActive()
                    val startMs = wav.durationMs
                    wav.append(segment)
                    if (wav.durationMs <= startMs) throw BookException("Narration produced an empty sentence")
                    cues += SpeechCue(index, range.first, lastEnd, startMs, wav.durationMs, TimingPrecision.SENTENCE)
                }
            }
            wav.finish()
        }
        return NarrationTiming(offsets, cues)
    } finally {
        segment.delete()
    }
}
