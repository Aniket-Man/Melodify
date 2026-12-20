package com.aniket.melodify.app.data.canvas

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import java.text.Normalizer
import java.util.Locale

internal const val CANVAS_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

private val releaseTags = setOf(
    "remaster", "remastered", "live", "mix", "edit", "version", "mono", "stereo",
    "deluxe", "bonus", "anniversary", "acoustic", "instrumental", "radio", "single",
    "album", "remix", "dub", "demo", "explicit", "clean", "reissue", "expanded",
    "original",
)
private val creditTokens = setOf("feat", "ft", "featuring", "with")
private val latinAccentMarksRegex = Regex("(\\p{IsLatin})\\p{M}+")
private val symbolStripRegex = Regex("[^\\p{L}\\p{M}\\p{N}\\s]")
private val spaceCollapseRegex = Regex("\\s+")
private val artistSplitRegex = Regex(
    "(?:\\s*,\\s*|\\s*&\\s*|\\s+×\\s+|\\s+x\\s+|\\bfeat\\.?\\b|\\bft\\.?\\b|\\bfeaturing\\b|\\bwith\\b)",
    RegexOption.IGNORE_CASE,
)

enum class CanvasSource {
    SPOTIFY,
    APPLE,
    TIDAL,
    LOCAL_CLIP,
    OFFICIAL_MV,
}

fun CanvasSource.displayName(): String = when (this) {
    CanvasSource.APPLE -> "Apple Music Motion"
    CanvasSource.TIDAL -> "TIDAL Video Cover"
    CanvasSource.SPOTIFY -> "Spotify Canvas"
    CanvasSource.LOCAL_CLIP -> "Saved video loop"
    CanvasSource.OFFICIAL_MV -> "Official MV loop"
}

data class CanvasArtwork(
    val url: String,
    val fallbackUrl: String? = null,
    val tallUrl: String? = null,
    val wideUrl: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val source: CanvasSource = CanvasSource.APPLE,
) {
    fun matches(wantTitle: String, wantArtist: String, wantAlbum: String?): Boolean {
        if (title != null && wantTitle.isNotBlank() && !sameRecordingTitle(title, wantTitle)) {
            return false
        }
        if (artist != null && wantArtist.isNotBlank() && !sameCreditedArtists(wantArtist, artist)) {
            return false
        }
        if (!album.isNullOrBlank() && !wantAlbum.isNullOrBlank()) {
            return motionAlbumKey(album) == motionAlbumKey(wantAlbum)
        }
        return true
    }
}

internal fun String.normalizeForMatch(): String {
    val decomposed = Normalizer.normalize(this, Normalizer.Form.NFD)
    val clean = Normalizer.normalize(latinAccentMarksRegex.replace(decomposed, "$1"), Normalizer.Form.NFC)
        .lowercase(Locale.ROOT)
    return spaceCollapseRegex.replace(symbolStripRegex.replace(clean, " "), " ").trim()
}

internal fun splitArtists(raw: String): List<String> =
    raw.split(artistSplitRegex)
        .mapNotNull { part -> part.normalizeForMatch().takeIf { it.isNotEmpty() } }

internal fun canvasGet(
    client: OkHttpClient,
    url: String,
    headers: Map<String, String> = emptyMap(),
): String? {
    val builder = Request.Builder().url(url).header("User-Agent", CANVAS_UA)
    for ((headerName, headerValue) in headers) {
        builder.header(headerName, headerValue)
    }

    return try {
        client.newCall(builder.build()).execute().use { res ->
            if (res.isSuccessful) res.body?.string() else null
        }
    } catch (ex: Exception) {
        Log.w("CanvasArtwork", "GET $url failed: ${ex.message}")
        null
    }
}

internal fun sameCreditedArtists(wantedRaw: String, actualRaw: String): Boolean {
    val wantedList = splitArtists(wantedRaw)
    val actualList = splitArtists(actualRaw)
    if (wantedList.isEmpty() || actualList.isEmpty()) return false
    return wantedList.all { expected ->
        actualList.any { candidate ->
            candidate == expected || candidate.contains(expected) || expected.contains(candidate)
        }
    }
}

// Release metadata may append a storefront suffix without changing the album title.
internal fun motionAlbumKey(raw: String): String =
    raw.replace(Regex("""\s*[-–—]\s*(?:single|ep)\s*$""", RegexOption.IGNORE_CASE), "").normalizeForMatch()

// Some providers append movie/series credits to the song title. Preserve remix/live qualifiers.
private val soundtrackCredit = Regex(
    """\s*(?:\(\s*from\s+[^)]+\)|\s+[-–—]\s+from\s+["“][^"”]+["”])\s*$""",
    RegexOption.IGNORE_CASE,
)

internal fun sameRecordingTitle(firstRaw: String, secondRaw: String): Boolean {
    val a = firstRaw.replace(soundtrackCredit, "").normalizeForMatch()
    val b = secondRaw.replace(soundtrackCredit, "").normalizeForMatch()
    if (a.isEmpty() || b.isEmpty()) return false
    if (a == b) return true

    val aTokens = a.split(' ')
    val bTokens = b.split(' ')
    val (shortForm, longForm) = if (aTokens.size <= bTokens.size) a to b else b to a
    if (!longForm.startsWith("$shortForm ")) return false

    val remainder = longForm.removePrefix(shortForm).trim().split(' ').filter { it.isNotEmpty() }
    if (remainder.isEmpty()) return true
    if (remainder.size > 3) return false
    if (remainder.any { it in setOf("live", "remix", "acoustic", "instrumental", "karaoke", "sped", "slowed", "demo", "dub") }) return false
    if (remainder[0] in creditTokens) return true
    return remainder.all { token -> token in releaseTags || token.all(Char::isDigit) }
}

internal fun isSpotifyCanvasRecording(
    requestedTitle: String, requestedArtist: String, requestedDurationMs: Long?,
    candidateTitle: String?, candidateArtists: List<String>, candidateDurationMs: Long?,
): Boolean {
    if (candidateTitle.isNullOrBlank() || !sameRecordingTitle(requestedTitle, candidateTitle)) return false
    if (!sameCreditedArtists(requestedArtist, candidateArtists.joinToString(", "))) return false
    if (requestedDurationMs != null && requestedDurationMs > 0 &&
        candidateDurationMs != null && candidateDurationMs > 0 &&
        kotlin.math.abs(requestedDurationMs - candidateDurationMs) > 8_000L
    ) return false
    return true
}


/** Album promos and per-recording video loops are not interchangeable. */
enum class CanvasKind(private val suffix: String) {
    ANY(""), ALBUM_MOTION("|album-motion"), SONG_LOOP("|song-loop");

    internal fun songCacheKey(trackKey: String): String = "song|$trackKey$suffix"

    internal fun accepts(source: CanvasSource): Boolean = when (this) {
        ANY -> true
        ALBUM_MOTION -> source == CanvasSource.APPLE || source == CanvasSource.TIDAL
        SONG_LOOP -> source == CanvasSource.SPOTIFY || source == CanvasSource.OFFICIAL_MV
    }
}

internal fun CanvasArtwork.matchesMotionAlbum(wantedAlbum: String, wantedArtist: String): Boolean {
    val albumKey = motionAlbumKey(wantedAlbum)
    return CanvasKind.ALBUM_MOTION.accepts(source) && albumKey.isNotBlank() &&
        album?.let(::motionAlbumKey) == albumKey && sameCreditedArtists(wantedArtist, artist.orEmpty())
}

internal fun albumArtAfterCanvasFailure(active: CanvasArtwork, album: CanvasArtwork?): CanvasArtwork? =
    album?.takeIf { active.source == CanvasSource.SPOTIFY && CanvasKind.ALBUM_MOTION.accepts(it.source) }
