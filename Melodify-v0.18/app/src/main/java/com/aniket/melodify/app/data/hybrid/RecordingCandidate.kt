package com.aniket.melodify.app.data.hybrid

/** Narrow metadata adapter for BitChord's TrackMatcher. No audio URLs or credentials. */
data class RecordingCandidate(
    val title: String,
    val artist: String,
    val durationText: String? = null,
    val albumName: String? = null,
    val isExplicit: Boolean? = null,
    val isVideo: Boolean = false,
)

/** For future authorized source adapters. Unknown or mismatched credits never auto-substitute. */
object RecordingMatcher {
    fun bestAlternative(target: TrackMatcher.Target, candidates: List<RecordingCandidate>): RecordingCandidate? {
        if (target.artist.isBlank() || target.durationSec == null || target.durationSec <= 0) return null
        return TrackMatcher.ranked(candidates.filter { candidate ->
            val duration = TrackMatcher.secondsOf(candidate.durationText)
            duration != null && duration > 0 &&
                kotlin.math.abs(duration.toLong() - target.durationSec.toLong()) <= 10L &&
                TrackMatcher.sharesArtist(target.artist, candidate.artist) &&
                (target.isExplicit == null || candidate.isExplicit == target.isExplicit) &&
                candidate.isVideo == target.isVideo
        }, target).firstOrNull()
    }
}
