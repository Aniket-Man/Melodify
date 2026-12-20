package com.aniket.melodify.app.data.canvas

import com.aniket.melodify.app.data.download.YOUTUBE_RANGE_BYTES
import com.aniket.melodify.app.data.download.parseByteRange
import com.aniket.melodify.app.data.hybrid.bestpart.BestPart
import com.aniket.melodify.app.data.hybrid.bestpart.BestPartLyric
import com.aniket.melodify.app.data.hybrid.bestpart.Heatmap
import com.aniket.melodify.app.data.music.SyncedVideoStreamBundle
import com.aniket.melodify.app.data.music.VideoDecoderSupport
import com.aniket.melodify.app.data.music.YouTubeVideoStream
import com.aniket.melodify.app.data.music.preferredVideoStreamPerHeight

private const val MAX_LOOP_VIDEO_HEIGHT = 720

/**
 * Official-video renditions the loop fetcher can read as bounded DASH fragments and
 * hand to Media3's H.264 transformer: MP4 + AVC, at most 720p, decodable, with an
 * init and sidx range that each fit one bounded Range request.
 */
internal fun loopVideoCandidates(
    bundle: SyncedVideoStreamBundle,
    canDecode: (codec: String?, width: Int, height: Int) -> Boolean = VideoDecoderSupport::canDecode,
): List<YouTubeVideoStream> {
    val usable = (bundle.availableStreams + bundle.defaultStream)
        .distinctBy { it.url }
        .filter { stream ->
            val height = stream.height ?: 0
            val init = parseByteRange(stream.initRange)
            val index = parseByteRange(stream.indexRange)
            stream.url.isNotBlank() &&
                stream.mimeType?.equals("video/mp4", ignoreCase = true) == true &&
                stream.codec?.lowercase()?.startsWith("avc") == true &&
                height in 1..MAX_LOOP_VIDEO_HEIGHT &&
                init != null && init.length <= YOUTUBE_RANGE_BYTES &&
                index != null && index.length <= YOUTUBE_RANGE_BYTES &&
                canDecode(stream.codec, stream.width ?: 0, height)
        }
    return preferredVideoStreamPerHeight(usable)
}

/**
 * Picks the clip start on the official video's timeline. The heat curve is already
 * in video time; synced lyric lines move to video time by the measured intro offset.
 */
internal fun chooseLoopAnchor(
    heat: Heatmap?,
    lyrics: List<BestPartLyric>,
    streamDurationMs: Long,
    introOffsetMs: Long,
    clipDurationMs: Long = 10_000L,
): Long? {
    if (clipDurationMs <= 0L || streamDurationMs < clipDurationMs) return null
    val videoLyrics = lyrics.mapNotNull { line ->
        val videoTimeMs = line.timeMs + introOffsetMs
        if (videoTimeMs < 0L || videoTimeMs > streamDurationMs) {
            null
        } else {
            BestPartLyric(videoTimeMs, line.text, line.isGap)
        }
    }.sortedBy { it.timeMs }
    val start = BestPart.pick(heat, videoLyrics, streamDurationMs).startMs
    return start.coerceIn(0L, streamDurationMs - clipDurationMs)
}
