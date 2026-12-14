package com.aniket.melodify.app.playback

import kotlin.math.abs

enum class ObservedAudioCodec(val label: String, val lossless: Boolean) {
    FLAC("FLAC", true), ALAC("ALAC", true), PCM("PCM", true), DSD("DSD", true),
    OPUS("Opus", false), AAC("AAC", false), MP3("MP3", false), VORBIS("Vorbis", false),
    AC3("AC-3", false), EAC3("E-AC-3", false), SPATIAL("Spatial audio", false),
}

/** Decoder evidence for one media item and one concrete source, not an addon quality claim. */
data class PlaybackAudioEvidence(
    val recordingKey: String,
    val streamKey: String,
    val source: String?,
    val codec: ObservedAudioCodec?,
    val sampleRateHz: Int?,
    val bitDepth: Int?,
    val losslessFallback: Boolean,
    val bitrateKbps: Int? = null,
)

/** Retain measured evidence across refreshes, never across a recording or source switch. */
internal fun PlaybackAudioEvidence?.forActiveStream(recordingKey: String?, streamKey: String?): PlaybackAudioEvidence? =
    this?.takeIf { it.recordingKey == recordingKey && it.streamKey == streamKey }

internal fun observedAudioCodec(sampleMime: String?, codecs: String?, formatLabel: String? = null): ObservedAudioCodec? {
    // The selected media format is authoritative; only fall back to codecs if
    // the MIME is a generic container (e.g. audio/mp4).
    fun recognize(value: String?): ObservedAudioCodec? {
        val s = value?.trim()?.lowercase().orEmpty()
        return when {
            s.contains("eac3") || s.contains("eac3-joc") || s.contains("ec-3") -> ObservedAudioCodec.EAC3
            s.contains("ac-3") || s.contains("ac3") -> ObservedAudioCodec.AC3
            s.contains("mha1") || s.contains("mhm1") -> ObservedAudioCodec.SPATIAL
            s.contains("flac") -> ObservedAudioCodec.FLAC
            s.contains("alac") -> ObservedAudioCodec.ALAC
            s.contains("opus") -> ObservedAudioCodec.OPUS
            s.contains("vorbis") -> ObservedAudioCodec.VORBIS
            s == "audio/mpeg" || s == "mp3" || s == "audio/mp3" || s == "mp4a.69" || s == "mp4a.6b" -> ObservedAudioCodec.MP3
            s.contains("aac") || s.startsWith("mp4a") -> ObservedAudioCodec.AAC
            s == "audio/raw" || s.contains("audio/pcm") || s == "pcm" -> ObservedAudioCodec.PCM
            s.startsWith("dsd") || s == "audio/dsd" || s == "audio/dsf" || s == "audio/dff" -> ObservedAudioCodec.DSD
            else -> null
        }
    }
    return recognize(sampleMime) ?: recognize(codecs) ?: formatLabel?.takeIf { it.startsWith("DSD", true) }?.let(::recognize)
}

/** Keep alternate-source duration close, even after the provider's title/artist/version checks. */
internal fun confirmedLosslessDuration(expectedSeconds: Int?, candidateSeconds: Int?): Boolean {
    if (expectedSeconds == null || candidateSeconds == null ||
        expectedSeconds !in 1..86_400 || candidateSeconds !in 1..86_400
    ) return false
    val tolerance = (expectedSeconds / 50).coerceIn(2, 6)
    return abs(expectedSeconds - candidateSeconds) <= tolerance
}
