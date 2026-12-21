package com.aniket.melodify.app.data.canvas

import com.aniket.melodify.app.data.download.YOUTUBE_RANGE_BYTES
import com.aniket.melodify.app.data.hybrid.bestpart.BestPartLyric
import com.aniket.melodify.app.data.hybrid.bestpart.Heatmap
import com.aniket.melodify.app.data.music.SyncedVideoStreamBundle
import com.aniket.melodify.app.data.music.YouTubeVideoStream
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SongLoopPolicyTest {

    private fun stream(
        url: String = "https://media.example/video",
        width: Int? = 1280,
        height: Int? = 720,
        bitrate: Int? = 1_500_000,
        mimeType: String? = "video/mp4",
        codec: String? = "avc1.64001f",
        initRange: String? = "0-739",
        indexRange: String? = "740-1500",
    ) = YouTubeVideoStream(
        videoId = "dQw4w9WgXcQ",
        url = url,
        itag = height?.let { 100 + it },
        mimeType = mimeType,
        codec = codec,
        resolution = height?.let { "${it}p" },
        width = width,
        height = height,
        bitrate = bitrate,
        initRange = initRange,
        indexRange = indexRange,
    )

    private fun bundle(streams: List<YouTubeVideoStream>) = SyncedVideoStreamBundle(
        videoId = "dQw4w9WgXcQ",
        defaultStream = streams.first(),
        availableStreams = streams,
    )

    @Test
    fun loopCandidatesKeepOnlyBoundedDecodableMp4AvcRenditionsUpTo720p() {
        val maxRange = "0-${YOUTUBE_RANGE_BYTES - 1}"
        val tooLong = "0-$YOUTUBE_RANGE_BYTES"
        val valid720 = stream(url = "u-720", bitrate = 1_000_000)
        val higherBitrate720 = stream(url = "u-720-hi", bitrate = 2_000_000)
        val uppercase480 = stream(
            url = "u-480",
            width = 854,
            height = 480,
            mimeType = "Video/MP4",
            codec = "AVC1.4D401E",
        )
        val maxRange360 = stream(
            url = "u-360",
            width = 640,
            height = 360,
            bitrate = 600_000,
            initRange = maxRange,
            indexRange = maxRange,
        )
        val duplicateUrl = stream(url = "u-720", height = 360, bitrate = 9_000_000)
        val streams = listOf(
            valid720,
            higherBitrate720,
            uppercase480,
            maxRange360,
            duplicateUrl,
            stream(url = "u-1080", height = 1080, width = 1920),
            stream(url = "u-no-height", height = null),
            stream(url = "u-zero-height", height = 0),
            stream(url = "u-vp9", codec = "vp09.00.10.08"),
            stream(url = "u-webm", mimeType = "video/webm"),
            stream(url = "u-no-init", initRange = null),
            stream(url = "u-blank-index", indexRange = " "),
            stream(url = "u-big-init", initRange = tooLong),
            stream(url = "u-big-index", indexRange = tooLong),
            stream(url = "u-bad-range", indexRange = "900-800"),
        )

        val candidates = loopVideoCandidates(bundle(streams), canDecode = { _, _, _ -> true })

        assertThat(candidates).containsExactly(higherBitrate720, uppercase480, maxRange360).inOrder()
    }

    @Test
    fun selectedQualityAllowsNative4kOnlyWhenSelected() {
        val fullHd = stream(url = "1080", width = 1920, height = 1080)
        val portraitHd = stream(url = "portrait720", width = 720, height = 1280)
        val sd = stream(url = "480", width = 854, height = 480)
        val fourK = stream(url = "4k", width = 3840, height = 2160)
        val sources = bundle(listOf(fullHd, portraitHd, sd, fourK))
        assertThat(loopVideoCandidates(sources, maxQuality = 2160) { _, _, _ -> true })
            .containsExactly(fourK,fullHd,portraitHd,sd).inOrder()
        assertThat(loopVideoCandidates(sources, maxQuality = 2160) { _, w, h -> minOf(w,h) <= 1080 })
            .containsExactly(fullHd,portraitHd,sd).inOrder()
        assertThat(loopVideoCandidates(sources, maxQuality = 1080) { _, _, _ -> true })
            .containsExactly(fullHd, portraitHd, sd).inOrder()
        assertThat(loopVideoCandidates(sources) { _, _, _ -> true })
            .containsExactly(portraitHd, sd).inOrder()
        assertThat(loopVideoCandidates(sources, maxQuality = 480) { _, _, _ -> true })
            .containsExactly(sd)
    }

    @Test fun highMp4AlternativeIsAvailableOnlyForHighLoopPreference() {
        val hd = stream(url="hd")
        val webm = stream(url="webm4k",width=3840,height=2160,codec="vp09.00.51.08",mimeType="video/webm")
        val mp4 = stream(url="mp4-4k",width=3840,height=2160,codec="av01.0.12M.08")
        val sources = bundle(listOf(hd,webm)).copy(loopStreams=listOf(mp4))
        assertThat(loopVideoCandidates(sources,2160) { _,_,_ -> true }).containsExactly(mp4,hd).inOrder()
        assertThat(loopVideoCandidates(sources,720) { _,_,_ -> true }).containsExactly(hd)
    }

    @Test
    fun loopCandidatesIncludeTheDefaultStreamAndRespectDecoderSupport() {
        val rejectedByDecoder = stream(url = "u-720", height = 720)
        val onlyDefault = stream(url = "u-480", width = 854, height = 480)
        val bundle = SyncedVideoStreamBundle(
            videoId = "dQw4w9WgXcQ",
            defaultStream = onlyDefault,
            availableStreams = listOf(rejectedByDecoder),
        )

        val candidates = loopVideoCandidates(bundle) { codec, width, height ->
            codec == "avc1.64001f" && width == 854 && height == 480
        }

        assertThat(candidates).containsExactly(onlyDefault)
    }

    @Test
    fun loopAnchorShiftsSongLyricsIntoVideoTimeBeforeScoring() {
        val lyrics = listOf(
            BestPartLyric(2_000, "intro line"),
            BestPartLyric(8_000, "verse line one"),
            BestPartLyric(15_000, "chorus line"),
            BestPartLyric(25_000, "verse line two"),
            BestPartLyric(35_000, "chorus line"),
            BestPartLyric(45_000, "verse line two"),
        )

        assertThat(chooseLoopAnchor(null, lyrics, streamDurationMs = 120_000L, introOffsetMs = 0L))
            .isEqualTo(14_750L)
        assertThat(chooseLoopAnchor(null, lyrics, streamDurationMs = 120_000L, introOffsetMs = 4_000L))
            .isEqualTo(18_750L)
        assertThat(chooseLoopAnchor(null, lyrics, streamDurationMs = 120_000L, introOffsetMs = -50_000L))
            .isEqualTo(36_000L)
    }

    @Test
    fun loopAnchorUsesTheVideoHeatCurveAndClampsToTheStream() {
        val heat = Heatmap(
            segmentMs = 1_000L,
            intensity = List(120) { i -> if (i in 40..50) 1f else 0.1f },
        )

        assertThat(chooseLoopAnchor(heat, emptyList(), streamDurationMs = 120_000L, introOffsetMs = 5_000L))
            .isEqualTo(39_000L)
        assertThat(chooseLoopAnchor(heat, emptyList(), streamDurationMs = 120_000L, introOffsetMs = 0L, clipDurationMs = 100_000L))
            .isEqualTo(20_000L)
    }

    @Test
    fun loopAnchorFallsBackAndRejectsUnusableClips() {
        assertThat(chooseLoopAnchor(null, emptyList(), streamDurationMs = 100_000L, introOffsetMs = 0L))
            .isEqualTo(30_000L)
        assertThat(chooseLoopAnchor(null, emptyList(), streamDurationMs = 10_000L, introOffsetMs = 0L))
            .isEqualTo(0L)
        assertThat(chooseLoopAnchor(null, emptyList(), streamDurationMs = 9_000L, introOffsetMs = 0L))
            .isNull()
        assertThat(chooseLoopAnchor(null, emptyList(), streamDurationMs = 10_000L, introOffsetMs = 0L, clipDurationMs = 0L))
            .isNull()
        assertThat(chooseLoopAnchor(null, emptyList(), streamDurationMs = 100_000L, introOffsetMs = 0L, clipDurationMs = -1L))
            .isNull()
    }
}
