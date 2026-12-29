package com.aniket.melodify.app.data.music

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoCandidateMatchTest {
    @Test fun officialFlagRequiresTheSameIdAndADirectPlaybackEndpoint() {
        val nav = """{"watchEndpoint":{"videoId":"mv","watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"MUSIC_VIDEO_TYPE_OMV"}}}}"""
        fun row(value: String) = kotlinx.serialization.json.Json.parseToJsonElement(value) as kotlinx.serialization.json.JsonObject
        val overlay = """{"overlay":{"musicItemThumbnailOverlayRenderer":{"content":{"musicPlayButtonRenderer":{"playNavigationEndpoint":$nav}}}}}"""
        assertTrue(officialWatchRow(row(overlay),"mv",null))
        assertFalse(officialWatchRow(row(overlay),"audio",null))
        assertFalse(officialWatchRow(row(overlay.replace("_OMV","_ATV")),"mv",null))
        assertFalse(officialWatchRow(row("""{"menu":$nav}"""),"mv",null))
        val runs = kotlinx.serialization.json.JsonArray(listOf(row("""{"navigationEndpoint":$nav}""")))
        assertTrue(officialWatchRow(row("{}"),"mv",runs))
        assertFalse(officialWatchRow(row("{}"),"audio",runs))
    }


    private fun matches(
        title: String,
        channel: String = "Label Records",
        seconds: Int? = null,
        song: String,
        artist: String = "Asha Singer",
        durationMs: Long? = null,
    ) = isSameSongVideo(title, channel, seconds, song, artist, durationMs)

    @Test
    fun rejectsADifferentSongWithASimilarName() {
        assertFalse(matches("Haseena", channel = "Crishna", seconds = 200, song = "Hosanna", artist = "Crishna", durationMs = 200_000))
    }

    @Test
    fun rejectsAnOfficialVideoForAnotherSong() {
        assertFalse(
            matches(
                "Abhijay Sharma - sheher (Official Music Video) | dir. harsh",
                channel = "Abhijay Sharma",
                seconds = 180,
                song = "Qissa",
                artist = "Abhijay Sharma",
                durationMs = 180_000,
            ),
        )
    }

    @Test
    fun acceptsTitleWithExtrasWhenItNamesTheArtist() {
        assertTrue(matches("Aasmaan Jaley(Official Video) | Abhay J | Abhijeet S", song = "Aasmaan Jaley", artist = "Abhijeet Srivastava"))
    }

    @Test
    fun acceptsLabelUploadWhenLengthMatches() {
        assertTrue(matches("Kasturi | Amar Prem Ki Prem Kahani", channel = "Tips", seconds = 240, song = "Kasturi", durationMs = 233_000))
    }

    @Test
    fun rejectsSameTitleWithOtherArtistAndLength() {
        assertFalse(matches("Kaagaz", channel = "Other Person", seconds = 400, song = "Kaagaz", durationMs = 205_000))
    }

    @Test
    fun rejectsWhenLengthIsUnknownAndArtistIsAbsent() {
        assertFalse(matches("Kaagaz", song = "Kaagaz", durationMs = 205_000))
    }

    @Test
    fun titleMustMatchWholeWords() {
        assertFalse(matches("Belonging", channel = "Asha Singer", song = "Belong"))
    }

    @Test
    fun shortArtistWordsDoNotCount() {
        assertFalse(matches("Kaagaz", channel = "The Other", song = "Kaagaz", artist = "The Singer"))
    }

    @Test
    fun otherRenditionDoesNotMatchAVersionedSong() {
        assertFalse(matches("Suroor", channel = "Asha Singer", song = "Suroor (2 am Version)"))
    }

    @Test
    fun matchesNonLatinTitles() {
        assertTrue(matches("तुम ही हो | Official Video", channel = "अरिजीत सिंह", song = "तुम ही हो", artist = "अरिजीत सिंह"))
    }

    @Test
    fun blankTitleNeverMatches() {
        assertFalse(matches("Anything", song = "  "))
    }
}
