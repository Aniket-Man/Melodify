package com.aniket.melodify.app.data.canvas

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CanvasMatchingTest {

    @Test
    fun testNormalizeForMatch() {
        val raw = "Beyoncé - CRAZY IN LOVE (feat. JAY-Z)"
        val normalized = raw.normalizeForMatch()
        assertThat(normalized).isEqualTo("beyonce crazy in love feat jay z")
    }

    @Test
    fun testSplitArtists() {
        val artists1 = splitArtists("Taylor Swift feat. Post Malone")
        assertThat(artists1).containsExactly("taylor swift", "post malone")

        val artists2 = splitArtists("Daft Punk & Pharrell Williams")
        assertThat(artists2).containsExactly("daft punk", "pharrell williams")

        val artists3 = splitArtists("Marshmello x Khalid")
        assertThat(artists3).containsExactly("marshmello", "khalid")
    }

    @Test
    fun testCanvasArtworkMatches() {
        val canvas = CanvasArtwork(
            url = "https://example.com/loop.mp4",
            title = "Crazy In Love",
            artist = "Beyoncé ft. Jay-Z",
            album = "Dangerously in Love",
            source = CanvasSource.APPLE,
        )

        // Matching with minor punctuation/case variations
        val isMatch = canvas.matches(
            wantTitle = "Crazy in Love",
            wantArtist = "Beyonce",
            wantAlbum = "Dangerously In Love",
        )
        assertThat(isMatch).isTrue()

        // Mismatched title should be rejected
        val wrongTitle = canvas.matches(
            wantTitle = "Halo",
            wantArtist = "Beyonce",
            wantAlbum = "Dangerously In Love",
        )
        assertThat(wrongTitle).isFalse()
    }

    @Test
    fun testTidalCoverUrlFormatting() {
        val uuid = "a1b2c3d4-e5f6-7890-abcd-ef1234567890"
        val expected = "https://resources.tidal.com/videos/a1b2c3d4/e5f6/7890/abcd/ef1234567890/1280x1280.mp4"
        val url = TidalCanvas.coverUrl(uuid)
        assertThat(url).isEqualTo(expected)

        // Malformed UUID returns null
        assertThat(TidalCanvas.coverUrl("invalid-uuid")).isNull()
    }

    @Test
    fun testSpotifyCanvasIsCheckedAgainstTheTrack() {
        val canvas = CanvasArtwork(
            url = "https://example.com/loop.mp4",
            title = "Crazy In Love",
            artist = "Beyoncé, Jay-Z",
            album = "Dangerously in Love",
            source = CanvasSource.SPOTIFY,
        )

        assertThat(
            canvas.matches(
                wantTitle = "Crazy In Love",
                wantArtist = "Beyoncé ft. Jay-Z",
                wantAlbum = "Dangerously In Love",
            ),
        ).isTrue()

        // A canvas for a different song is refused.
        assertThat(
            canvas.matches(
                wantTitle = "Halo",
                wantArtist = "Beyoncé",
                wantAlbum = "Dangerously In Love",
            ),
        ).isFalse()

        // So is one by a different artist.
        assertThat(
            canvas.matches(
                wantTitle = "Crazy In Love",
                wantArtist = "Adele",
                wantAlbum = "Dangerously in Love",
            ),
        ).isFalse()
    }

    @Test
    fun testSpotifyCanvasAcceptsTheSameReleasePackagedDifferently() {
        val canvas = CanvasArtwork(
            url = "https://example.com/loop.mp4",
            title = "Crazy In Love",
            artist = "Beyoncé",
            album = "Dangerously in Love",
            source = CanvasSource.SPOTIFY,
        )

        assertThat(
            canvas.matches(
                wantTitle = "Crazy In Love (Remastered 2011)",
                wantArtist = "Beyonce",
                wantAlbum = "Dangerously in Love",
            ),
        ).isTrue()

        assertThat(
            canvas.matches(
                wantTitle = "Crazy In Love (feat. Jay-Z)",
                wantArtist = "Beyoncé",
                wantAlbum = "Dangerously in Love",
            ),
        ).isTrue()
    }

    @Test
    fun testTitlesThatOnlyShareAWordAreNotTheSameSong() {
        val canvas = CanvasArtwork(
            url = "https://example.com/loop.mp4",
            title = "Love",
            artist = "Someone",
            album = null,
            source = CanvasSource.SPOTIFY,
        )

        assertThat(
            canvas.matches(
                wantTitle = "Love Story",
                wantArtist = "Someone",
                wantAlbum = null,
            ),
        ).isFalse()
    }
    @Test
    fun expiredCanvasMissDoesNotBlockAnotherSearch() {
        val miss = CachedCanvasResult(artwork = null, queriedWithAlbum = true, resolvedAtMs = 100L)
        assertThat(miss.satisfies(needsAlbumContext = true, nowMs = 30_099L)).isTrue()
        assertThat(miss.satisfies(needsAlbumContext = true, nowMs = 30_100L)).isFalse()
    }

    @Test
    fun newAlbumMetadataBypassesAnEarlierCanvasMiss() {
        val miss = CachedCanvasResult(artwork = null, queriedWithAlbum = false, resolvedAtMs = 100L)
        assertThat(miss.satisfies(needsAlbumContext = false, nowMs = 101L)).isTrue()
        assertThat(miss.satisfies(needsAlbumContext = true, nowMs = 101L)).isFalse()
    }

    @Test
    fun buildsValidSpotifySearchForQuotedSoundtrackTitle() {
        val query = "Aeroplane - From \"Think Indie\" Paal Dabba"
        for (primary in listOf(true, false)) {
            val obj = kotlinx.serialization.json.Json.parseToJsonElement(spotifyCanvasSearchVariables(query, primary))
            val value = (obj as kotlinx.serialization.json.JsonObject)[if (primary) "searchTerm" else "term"]
            assertThat((value as kotlinx.serialization.json.JsonPrimitive).content).isEqualTo(query)
        }
    }

    @Test
    fun canvasMatchingPreservesBengaliAndHindi() {
        assertThat("আমার গান".normalizeForMatch()).isEqualTo("আমার গান")
        assertThat("मेरा गाना".normalizeForMatch()).isEqualTo("मेरा गाना")
        assertThat(sameRecordingTitle("আমার গান", "তোমার গান")).isFalse()
    }

    @Test
    fun spotifyCanvasRejectsWrongArtistAndLiveTakeDespiteMatchingLength() {
        val artists = listOf("Shashwat Sachdev", "Simran Choudhary")
        val requestedArtist = artists.joinToString(", ")
        assertThat(isSpotifyCanvasRecording("Lutt Le Gaya", requestedArtist, 210_000L,
            "Lutt Le Gaya", artists, 212_000L)).isTrue()
        assertThat(isSpotifyCanvasRecording("Lutt Le Gaya", requestedArtist, 210_000L,
            "Lutt Le Gaya (Live)", artists, 210_000L)).isFalse()
        assertThat(isSpotifyCanvasRecording("Lutt Le Gaya", requestedArtist, 210_000L,
            "Lutt Le Gaya", listOf("Different Artist"), 210_000L)).isFalse()
    }

    @Test
    fun albumArtworkAndSongLoopHaveSeparateCacheKeysAndSources() {
        assertThat(CanvasKind.ALBUM_MOTION.songCacheKey("id")).isNotEqualTo(CanvasKind.SONG_LOOP.songCacheKey("id"))
        assertThat(CanvasKind.ALBUM_MOTION.accepts(CanvasSource.APPLE)).isTrue()
        assertThat(CanvasKind.ALBUM_MOTION.accepts(CanvasSource.TIDAL)).isTrue()
        assertThat(CanvasKind.ALBUM_MOTION.accepts(CanvasSource.SPOTIFY)).isFalse()
        assertThat(CanvasKind.ALBUM_MOTION.accepts(CanvasSource.OFFICIAL_MV)).isFalse()
        assertThat(CanvasKind.SONG_LOOP.accepts(CanvasSource.SPOTIFY)).isTrue()
        assertThat(CanvasKind.SONG_LOOP.accepts(CanvasSource.OFFICIAL_MV)).isTrue()
        assertThat(CanvasKind.SONG_LOOP.accepts(CanvasSource.APPLE)).isFalse()
    }

    @Test
    fun albumFallbackRequiresMatchingReleaseAndArtist() {
        val art = CanvasArtwork("https://example.com/cover.mp4", album = "Dhurandhar",
            artist = "Shashwat Sachdev", source = CanvasSource.TIDAL)
        assertThat(art.matchesMotionAlbum("Dhurandhar", "Shashwat Sachdev")).isTrue()
        assertThat(art.matchesMotionAlbum("Dhurandhar Deluxe", "Shashwat Sachdev")).isFalse()
        assertThat(art.matchesMotionAlbum("Dhurandhar", "Different Artist")).isFalse()
        assertThat(art.copy(source = CanvasSource.SPOTIFY).matchesMotionAlbum("Dhurandhar", "Shashwat Sachdev")).isFalse()
    }

    @Test
    fun soundtrackCreditDoesNotPreventMatchingSameSong() {
        assertThat(sameRecordingTitle("Aeroplane", "Aeroplane - From \"Think Indie\"")).isTrue()
        assertThat(sameRecordingTitle("Lutt Le Gaya", "Lutt Le Gaya (From \"Dhurandhar\")")).isTrue()
        assertThat(sameRecordingTitle("Lutt Le Gaya", "Lutt Le Gaya (Live) (From \"Dhurandhar\")")).isFalse()
        assertThat(motionAlbumKey("Aeroplane - Single")).isEqualTo(motionAlbumKey("Aeroplane"))
        assertThat(motionAlbumKey("Dhurandhar Deluxe")).isNotEqualTo(motionAlbumKey("Dhurandhar"))
    }

    @Test
    fun cachedAlbumArtworkUsesSameKeyAsLookupAndNeverUsesSongLoopKey() {
        val bare = canvasTrackCacheKey(CanvasKind.ALBUM_MOTION, "sameId", "Aeroplane")
        assertThat(canvasTrackCacheKey(CanvasKind.ALBUM_MOTION, "sameId", "Aeroplane - Single")).isEqualTo(bare)
        assertThat(canvasTrackCacheKey(CanvasKind.ALBUM_MOTION, "sameId", "Other Album")).isNotEqualTo(bare)
        assertThat(canvasTrackCacheKey(CanvasKind.SONG_LOOP, "sameId", "Aeroplane")).isNotEqualTo(bare)
    }

    @Test
    fun appleMotionRetriesWithoutOverSpecificReleaseMetadata() {
        assertThat(appleMotionSongQueries("Aeroplane", "Paal Dabba", "Think Indie"))
            .containsExactly("Paal Dabba Aeroplane Think Indie", "Paal Dabba Aeroplane").inOrder()
        assertThat(appleMotionSongQueries("Lutt Le Gaya", "Simran Choudhary", null))
            .containsExactly("Simran Choudhary Lutt Le Gaya")
    }

    @Test
    fun unplayableSongLoopFallsBackToMotionArtOrStillCover() {
        val apple = CanvasArtwork("https://example.com/apple.m3u8", source = CanvasSource.APPLE)
        val loop = CanvasArtwork("https://example.com/loop.mp4", source = CanvasSource.SPOTIFY)
        assertThat(albumArtAfterCanvasFailure(loop, apple)).isEqualTo(apple)
        assertThat(albumArtAfterCanvasFailure(loop, null)).isNull()
        assertThat(albumArtAfterCanvasFailure(apple, apple)).isNull()
    }
}
