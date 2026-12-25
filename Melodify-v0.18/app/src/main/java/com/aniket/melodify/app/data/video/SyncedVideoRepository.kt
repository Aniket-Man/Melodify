package com.aniket.melodify.app.data.video

import android.content.Context
import android.util.Log
import com.aniket.melodify.app.data.artwork.awaitSuccessfulBodyOrNull
import com.aniket.melodify.app.data.music.InnerTubeMusicApi
import com.aniket.melodify.app.data.music.SyncedVideoStreamBundle
import com.aniket.melodify.app.data.music.TextMatch
import com.aniket.melodify.app.data.music.isSameSongVideo
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "SyncedVideoRepo"
private const val CACHE_EXPIRY_MS = 3 * 60 * 60 * 1000L // 3 hours
internal const val MIN_VIDEO_CANDIDATE_SCORE = 60
private val UNRELATED_UPLOAD_WORDS = setOf(
    "bgmi", "pubg", "freefire", "game", "gameplay", "gaming", "gamer", "montage", "fortnite", "minecraft",
    "valorant", "gta", "roblox", "playthrough", "walkthrough", "esports", "tournament", "amv", "fmv",
    "edit", "edits", "status", "tiktok", "reels",
)
/** Labels often upload a song under their own channel, without the artist's name. */
private val LABEL_CHANNELS = listOf(
    "tseries", "tips", "saregama", "sonymusic", "zeemusic", "yrf", "universal", "musicindia",
    "warner", "adityamusic", "timesmusic", "laharimusic", "speedrecords",
)
private val ARTIST_SEPARATOR = Regex("""\s*(?:,|&|/|\bfeat\.?\b|\bft\.?\b|\bx\b|\band\b)\s*""", RegexOption.IGNORE_CASE)

data class VideoSearchCandidate(
    val videoId: String,
    val title: String,
    val channel: String,
    val durationSeconds: Int?,
    val matchScore: Int,
)

/** Accepts a YouTube video ID or a standard YouTube watch/share URL. */
internal fun extractYoutubeVideoId(input: String): String? {
    val value = input.trim()
    if (Regex("^[A-Za-z0-9_-]{11}$").matches(value)) return value
    val match = Regex(
        "(?:youtu\\.be/|youtube(?:-nocookie)?\\.com/(?:watch\\?(?:[^#]*&)?v=|embed/|shorts/|live/))([A-Za-z0-9_-]{11})",
        RegexOption.IGNORE_CASE,
    ).find(value) ?: return null
    return match.groupValues[1]
}

/**
 * Scores a search result as the video for a track, or null when it is not that
 * track at all. The title has to match and a known artist has to appear:
 * "official video" on its own only proves it is somebody's official video.
 */
internal fun scoreVideoCandidate(
    candidateTitle: String,
    candidateArtist: String,
    candidateDurationSec: Int?,
    wantedTitle: String,
    wantedArtist: String,
    expectedDurationMs: Long?,
): Int? {
    val wantedTokens = TextMatch.tokens(TextMatch.baseTitle(wantedTitle))
        .ifEmpty { TextMatch.normalize(wantedTitle).split(' ').filter(String::isNotBlank).toSet() }
    val title = TextMatch.normalize(candidateTitle)
    val words = title.split(' ').toSet()
    if (wantedTokens.isEmpty() || !words.containsAll(wantedTokens)) return null

    // Songs get used as background for these. Naming the song in the title
    // doesn't make the upload its video.
    // A different take (live, remix, cover, sped up…) is another recording,
    // not this song's video, in either direction.
    if (!TextMatch.isSameTake(candidateTitle, wantedTitle, wantedArtist, candidateArtist)) return null
    val wantedWordsForUploads = TextMatch.normalize(wantedTitle).split(' ').toSet()
    if (UNRELATED_UPLOAD_WORDS.any { it in words && it !in wantedWordsForUploads } ||
        "free fire" in title || "e sports" in title
    ) return null

    fun compact(value: String) = TextMatch.normalize(value).replace(" ", "")
    val channel = compact(candidateArtist)
    if ("gaming" in channel || "gamer" in channel) return null
    val compactTitle = title.replace(" ", "")
    val fromLabel = LABEL_CHANNELS.any { it in channel }
    var artistOwnsChannel = false
    if (wantedArtist.isNotBlank()) {
        val artists = wantedArtist.split(ARTIST_SEPARATOR).map(::compact).filter { it.length >= 2 }
        artistOwnsChannel = artists.any { it in channel } ||
            (channel.length >= 2 && channel in compact(wantedArtist))
        if (!artistOwnsChannel && !fromLabel && artists.none { it in compactTitle }) return null
    }

    // A copied "Official Music Video" title is not proof: gaming and lyric
    // reposts routinely copy the exact title. Require a trusted uploader.
    if (!artistOwnsChannel && !fromLabel && "vevo" !in channel) return null

    val wantedWords = TextMatch.normalize(wantedTitle).split(' ').toSet()
    fun unwanted(vararg variants: String) = variants.any { it in words && it !in wantedWords }

    var score = 40
    // Anyone can type an artist's name into a title, so that alone can't qualify.
    if (artistOwnsChannel) score += 30 else if (wantedArtist.isNotBlank()) score += 15
    if ("official music video" in title || "official video" in title) score += 50
    else if ("music video" in title || "official visualizer" in title || "video song" in title || "full video" in title) score += 30
    if ("mv" in words || " m v " in " $title ") score += 25
    if ("vevo" in channel) score += 35
    if (fromLabel) score += 20 else if ("official" in channel) score += 15

    if ("lyric" in words || "lyrics" in words) score -= 30
    if ("audio" in words || "topic" in words || candidateArtist.endsWith("- Topic")) score -= 40
    if (unwanted("live")) score -= 50
    if (unwanted("remix")) score -= 70
    if (unwanted("cover", "karaoke", "reaction")) score -= 80
    if (unwanted("mashup", "parody", "tribute")) score -= 90
    if (unwanted("slowed", "reverb", "sped", "8d")) score -= 80
    if (unwanted("teaser", "trailer", "preview", "bts", "short", "shorts")) score -= 100

    if (expectedDurationMs != null && expectedDurationMs > 30_000L &&
        candidateDurationSec != null && candidateDurationSec > 0
    ) {
        val expectedSec = (expectedDurationMs / 1000L).toInt()
        val delta = kotlin.math.abs(candidateDurationSec - expectedSec)
        // A real music video may add or remove an intro, duet section or outro.
        // Duration is only a small ranking hint; it cannot disqualify the match.
        when {
            delta <= 15 -> score += 10
            delta <= 45 -> score += 3
        }
    }
    return score
}

/** A YouTube Music counterpart is useful only when its metadata names this recording. */
internal fun isVerifiedCounterpart(
    candidateTitle: String,
    candidateChannel: String,
    candidateDurationSec: Int?,
    wantedTitle: String,
    wantedArtist: String,
    expectedDurationMs: Long?,
): Boolean = isSameSongVideo(
    candidateTitle = candidateTitle,
    candidateChannel = candidateChannel,
    candidateSeconds = candidateDurationSec,
    songTitle = wantedTitle,
    songArtist = wantedArtist,
    songDurationMs = expectedDurationMs,
) && TextMatch.isSameTake(candidateTitle, wantedTitle, wantedArtist, candidateChannel)

private const val ALIGNMENT_BUDGET_MS = 45_000L
private const val SONG_ALIGNMENT_SECONDS = 50
/** Longer than the song window so a long video intro still leaves the song in range. */
private const val VIDEO_ALIGNMENT_SECONDS = 100
private const val MAX_ALIGNMENT_SECONDS = 480
private const val EXTENDED_BYTES_PER_STREAM = 4L * 1024 * 1024
private const val FALLBACK_AUDIO_BITRATE = 160_000
private const val OFFSET_PREFS_NAME = "synced_video_offsets"
private const val MAX_SAVED_OFFSETS = 2_000
private const val VIDEO_MATCH_PREFS_NAME = "synced_video_matches"
private const val MATCH_EXPIRY_MS = 30L * 24 * 60 * 60 * 1000
private const val MAX_SAVED_MATCHES = 512
private const val STREAM_EXPIRY_MARGIN_MS = 15_000L
private const val NO_CONFIDENT_OFFSET = Long.MIN_VALUE

/**
 * Resolves and caches direct video streams for synchronized music video playback.
 * Implements a 2-tier pipeline:
 *  Tier 1: Innertube /next counterpart lookup (official YouTube Music OMV link)
 *  Tier 2: Verified Innertube search fallback with candidate scoring
 * Plus SponsorBlock API offset integration for frame-accurate music intro synchronization.
 */
@Singleton
class SyncedVideoRepository @Inject constructor(
    private val innerTube: InnerTubeMusicApi,
    private val http: OkHttpClient,
    @ApplicationContext private val appContext: Context,
) {
    private val cache = ConcurrentHashMap<String, CachedVideoBundle>()
    private val musicBrainzGate = Mutex()
    private var lastMusicBrainzCall = 0L
    private val savedMatches by lazy { appContext.getSharedPreferences(VIDEO_MATCH_PREFS_NAME, Context.MODE_PRIVATE) }
    private val introHints = android.util.LruCache<String, Long>(MAX_SAVED_MATCHES)
    private val envelopeReader by lazy { AudioEnvelopeReader(http, appContext.cacheDir) }

    private val savedOffsets by lazy { appContext.getSharedPreferences(OFFSET_PREFS_NAME, Context.MODE_PRIVATE) }
    private val savedTimelines by lazy {
        appContext.getSharedPreferences("synced_video_timelines", Context.MODE_PRIVATE)
    }

    private data class CachedAlignment(val extended: Boolean, val points: List<VideoSyncPoint>)

    private fun offsetKey(bundle: SyncedVideoStreamBundle, audioVideoId: String?): String? =
        audioVideoId?.takeIf { it.isNotBlank() && it != bundle.videoId }?.let { "$it|${bundle.videoId}" }

    private fun cachedAlignment(key: String): CachedAlignment? {
        val record = savedTimelines.getString(key, null) ?: return null
        val extended = record.substringBefore('|').toBooleanStrictOrNull() ?: return null
        val entries = record.substringAfter('|', "")
        val points = if (entries.isEmpty()) emptyList() else entries.split(',').map { entry ->
            val position = entry.substringBefore(':').toLongOrNull() ?: return null
            val offset = entry.substringAfter(':', "").toLongOrNull() ?: return null
            VideoSyncPoint(position, offset)
        }
        return CachedAlignment(extended, points)
    }

    internal fun savedSyncPoints(bundle: SyncedVideoStreamBundle, audioVideoId: String?): List<VideoSyncPoint> =
        offsetKey(bundle, audioVideoId)?.let(::cachedAlignment)?.points.orEmpty()

    /** Keep using earlier scalar results for startup while the new timeline is measured. */
    fun savedOffsetMs(bundle: SyncedVideoStreamBundle, audioVideoId: String?): Long? {
        val key = offsetKey(bundle, audioVideoId) ?: return null
        return cachedAlignment(key)?.points?.firstOrNull()?.offsetMs
            ?: savedOffsets.getLong(key, NO_CONFIDENT_OFFSET).takeIf { it != NO_CONFIDENT_OFFSET }
    }

    private fun saveAlignment(key: String, extended: Boolean, points: List<VideoSyncPoint>) {
        synchronized(savedTimelines) {
            val current = cachedAlignment(key)
            if (current?.extended == true && !extended) return
            val effectivePoints = points.ifEmpty { current?.points.orEmpty() }
            val encoded = effectivePoints.joinToString(",") { "${it.songPositionMs}:${it.offsetMs}" }
            val edit = savedTimelines.edit()
            if (current == null && savedTimelines.all.size >= MAX_SAVED_OFFSETS) {
                savedTimelines.all.keys.firstOrNull()?.let { edit.remove(it) }
            }
            edit.putString(key, "$extended|$encoded").apply()
        }
    }

    internal suspend fun measureContentAlignment(
        bundle: SyncedVideoStreamBundle,
        audioVideoId: String?,
        extended: Boolean,
        onInitialAlignment: suspend (List<VideoSyncPoint>) -> Unit,
    ): List<VideoSyncPoint> = withContext(Dispatchers.IO) {
        val key = offsetKey(bundle, audioVideoId) ?: return@withContext emptyList()
        val cached = cachedAlignment(key)
        if (cached != null && (cached.extended || !extended)) return@withContext cached.points

        try {
            withTimeoutOrNull(ALIGNMENT_BUDGET_MS) {
                val songStream = innerTube.resolveAudioStream(audioVideoId!!)
                val alignmentAudio = if (bundle.clientName == "IOS") {
                    innerTube.resolveVideoAudioForAlignment(bundle.videoId)
                } else null
                val videoAudioUrl = alignmentAudio?.url ?: bundle.pairedAudioStreamUrl
                    ?: return@withTimeoutOrNull cached?.points.orEmpty()
                val videoDurationMs = alignmentAudio?.durationMs ?: bundle.defaultStream.durationMs
                val canScanPastIntro = analysisSeconds(songStream.durationMs, SONG_ALIGNMENT_SECONDS, true) >
                    analysisSeconds(songStream.durationMs, SONG_ALIGNMENT_SECONDS, false) ||
                    analysisSeconds(videoDurationMs, VIDEO_ALIGNMENT_SECONDS, true) >
                    analysisSeconds(videoDurationMs, VIDEO_ALIGNMENT_SECONDS, false)
                envelopeReader.open(
                    songStream.url, songStream.requestHeaders,
                    songStream.bitrate.takeIf { it > 0 } ?: FALLBACK_AUDIO_BITRATE,
                ).use { songSource ->
                    envelopeReader.open(
                        videoAudioUrl,
                        alignmentAudio?.requestHeaders ?: bundle.pairedAudioHeaders,
                        alignmentAudio?.bitrate?.takeIf { it > 0 }
                            ?: bundle.pairedAudioBitrate?.takeIf { it > 0 }
                            ?: FALLBACK_AUDIO_BITRATE,
                    ).use { videoSource ->
                        suspend fun sample(scanExtended: Boolean): List<VideoSyncPoint> {
                            val song = songSource.read(
                                analysisSeconds(songStream.durationMs, SONG_ALIGNMENT_SECONDS, scanExtended),
                                EXTENDED_BYTES_PER_STREAM,
                            )
                            val video = videoSource.read(
                                analysisSeconds(videoDurationMs, VIDEO_ALIGNMENT_SECONDS, scanExtended),
                                EXTENDED_BYTES_PER_STREAM,
                            )
                            val points = alignEnvelopes(song, video)
                            ensureActive()
                            saveAlignment(key, scanExtended, points)
                            return cachedAlignment(key)?.points.orEmpty()
                        }

                        if (extended && cached == null && canScanPastIntro) {
                            onInitialAlignment(sample(scanExtended = false))
                        }
                        sample(scanExtended = extended)
                    }
                }
            } ?: cachedAlignment(key)?.points.orEmpty()
        } catch (cancellation: CancellationException) {
            ensureActive()
            cachedAlignment(key)?.points.orEmpty()
        } catch (error: Exception) {
            Log.w(TAG, "Could not measure offset for ${bundle.videoId}: ${error.message}")
            cachedAlignment(key)?.points.orEmpty()
        }
    }

    private suspend fun alignEnvelopes(song: FloatArray, video: FloatArray): List<VideoSyncPoint> =
        withContext(Dispatchers.Default) {
            val songOnsets = onsetEnvelope(song)
            val videoOnsets = onsetEnvelope(video)
            val scope = this
            estimateVideoSyncPoints(songOnsets, videoOnsets) { scope.ensureActive() }.ifEmpty {
                val songStart = songOnsets.copyOf(minOf(songOnsets.size, SONG_ALIGNMENT_SECONDS * 1_000 / ALIGNMENT_HOP_MS))
                val videoStart = videoOnsets.copyOf(minOf(videoOnsets.size, VIDEO_ALIGNMENT_SECONDS * 1_000 / ALIGNMENT_HOP_MS))
                listOfNotNull(estimateConsistentVideoOffsetMs(songStart, videoStart)?.let { VideoSyncPoint(0L, it) })
            }
        }

    private fun analysisSeconds(durationMs: Long?, shortSeconds: Int, extended: Boolean): Int {
        val limit = if (extended) MAX_ALIGNMENT_SECONDS else shortSeconds
        val durationSeconds = durationMs?.takeIf { it > 0 }?.let { (it - 1L) / 1_000L + 1L }
        return minOf(limit.toLong(), durationSeconds ?: limit.toLong()).toInt()
    }

    private data class CachedVideoBundle(
        val bundle: SyncedVideoStreamBundle,
        val expiresAtMs: Long,
    )

    fun invalidate(videoId: String?) {
        if (!videoId.isNullOrBlank()) {
            // Bundles are keyed by the official video id, which can differ from the resolved one.
            cache.entries.removeIf { (key, cached) -> key == videoId || cached.bundle.videoId == videoId }
        }
    }

    private suspend fun resolveBundle(videoId: String, avoidClientName: String?): SyncedVideoStreamBundle =
        innerTube.resolveVideoStreamBundle(videoId, avoidClientName)
            ?: throw IllegalStateException("No playable video stream found for $videoId")

    // Automatic backgrounds use a native OMV link or independently verified search metadata.
    internal suspend fun officialLoop(title: String, artist: String, id: String?, duration: Long?): SyncedVideoStreamBundle? {
        if (title.isBlank() || artist.isBlank() || artist.equals("Unknown artist", true)) return null
        val target = findOfficialVideoId(title, artist, id, duration, strict = true) ?: return null
        return getVideoBundle(target, null).takeIf { it.videoId == target }
    }

    suspend fun resolveVideo(
        trackTitle: String,
        trackArtist: String,
        videoId: String?,
        expectedDurationMs: Long? = null,
        avoidClientName: String? = null,
        selectedVideoId: String? = null,
    ): Result<SyncedVideoStreamBundle> = withContext(Dispatchers.IO) {
        runCatching {
            val override = selectedVideoId?.takeIf(String::isNotBlank)
            val matchKey = videoId?.takeIf(String::isNotBlank)?.let {
                "$it|${TextMatch.normalize(trackTitle)}|${TextMatch.normalize(trackArtist)}"
            }
            fun cachedMatch(key: String): String? {
                val entry = savedMatches.getString(key, null) ?: return null
                val expires = entry.substringBefore('|').toLongOrNull() ?: return null
                return entry.substringAfter('|', "").takeIf { it.isNotBlank() && expires > System.currentTimeMillis() }
            }
            suspend fun findMatch(): String = findOfficialVideoId(trackTitle, trackArtist, videoId, expectedDurationMs)
                ?: throw IllegalStateException("No verified music video found for $trackTitle — $trackArtist")

            val saved = matchKey?.let(::cachedMatch)
            var target = override ?: saved ?: findMatch()
            val bundle = try {
                getVideoBundle(target, avoidClientName)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (override != null || saved == null || avoidClientName != null) throw e
                ensureActive()
                val rematched = findMatch()
                if (rematched == saved) throw e
                target = rematched
                getVideoBundle(target, avoidClientName)
            }

            ensureActive()
            if (override == null && matchKey != null && target != saved && bundle.videoId == target) {
                synchronized(savedMatches) {
                    val entries = savedMatches.all
                    val edit = savedMatches.edit()
                    if (entries.size >= MAX_SAVED_MATCHES) {
                        entries.entries.minByOrNull { (_, value) ->
                            (value as? String)?.substringBefore('|')?.toLongOrNull() ?: 0L
                        }?.key?.let { edit.remove(it) }
                    }
                    edit.putString(matchKey, "${System.currentTimeMillis() + MATCH_EXPIRY_MS}|$target").apply()
                }
            }
            // The pairing is per recording, even if multiple recordings reuse the same video bundle.
            val measured = savedOffsetMs(bundle, videoId)
            val hint = introHints.get(bundle.videoId).takeIf { bundle.videoId != videoId && bundle.videoId == target }
            bundle.copy(introOffsetMs = measured ?: hint ?: 0L, isDirectOmv = bundle.videoId != videoId)
        }.onFailure { error ->
            if (error is CancellationException) throw error
            Log.w(TAG, "Failed to resolve video stream for $trackTitle: ${error.message}", error)
        }
    }

    private suspend fun getVideoBundle(videoId: String, avoidClientName: String?): SyncedVideoStreamBundle {
        val now = System.currentTimeMillis()
        val entry = cache[videoId]
        if (entry != null && avoidClientName == null && entry.expiresAtMs > now + STREAM_EXPIRY_MARGIN_MS) {
            return entry.bundle
        }
        val bundle = resolveBundle(videoId, avoidClientName)
        val signedExpiry = bundle.availableStreams.mapNotNull { it.expiresAtEpochMs }.minOrNull()
        if (cache.size >= 16) cache.entries.minByOrNull { it.value.expiresAtMs }?.key?.let { cache.remove(it) }
        cache[videoId] = CachedVideoBundle(bundle, minOf(now + CACHE_EXPIRY_MS, signedExpiry ?: Long.MAX_VALUE))
        return bundle
    }

    /** Search results for the correction picker that pass the automatic match checks. */
    suspend fun searchVideoCandidates(
        trackTitle: String,
        trackArtist: String,
        expectedDurationMs: Long? = null,
    ): List<VideoSearchCandidate> = withContext(Dispatchers.IO) {
        val cleanTitle = cleanTrackTitle(trackTitle)
        val cleanArtist = trackArtist.takeUnless { it.equals("Unknown artist", ignoreCase = true) }.orEmpty()
        val queries = officialVideoSearchQueries(trackTitle, trackArtist)
        val found = linkedMapOf<String, com.aniket.melodify.app.data.music.YouTubeMusicTrack>()
        for (query in queries) {
            runCatching { innerTube.searchVideos(query, limit = 20) }
                .getOrDefault(emptyList())
                .forEach { candidate ->
                    if (candidate.videoId.isNotBlank()) found.putIfAbsent(candidate.videoId, candidate)
                }
        }
        found.values.mapNotNull { candidate ->
            val score = scoreVideoCandidate(
                candidateTitle = candidate.title,
                candidateArtist = candidate.artist,
                candidateDurationSec = candidate.durationSeconds,
                wantedTitle = cleanTitle,
                wantedArtist = cleanArtist,
                expectedDurationMs = expectedDurationMs,
            )?.takeIf { it >= MIN_VIDEO_CANDIDATE_SCORE } ?: return@mapNotNull null
            VideoSearchCandidate(
                videoId = candidate.videoId,
                title = candidate.title,
                channel = candidate.artist,
                durationSeconds = candidate.durationSeconds,
                matchScore = score,
            )
        }.sortedWith(
            compareByDescending<VideoSearchCandidate> { it.matchScore }
                .thenBy {
                    val expected = expectedDurationMs?.takeIf { it > 0 }?.div(1_000L)
                    val actual = it.durationSeconds?.takeIf { value -> value > 0 }?.toLong()
                    if (expected != null && actual != null) kotlin.math.abs(expected - actual) else Long.MAX_VALUE
                },
        ).take(20)
    }

    private suspend fun findOfficialVideoId(
        trackTitle: String,
        trackArtist: String,
        audioTrackVideoId: String? = null,
        expectedDurationMs: Long? = null,
        strict: Boolean = false,
    ): String? = withContext(Dispatchers.IO) {
        // Tier 1: Native Innertube next endpoint counterpart lookup
        if (!audioTrackVideoId.isNullOrBlank()) {
            val counterpartId = runCatching {
                innerTube.findCounterpartVideoId(audioTrackVideoId)
            }.getOrNull()
            ensureActive()
            if (!counterpartId.isNullOrBlank()) {
                val details = runCatching { innerTube.fetchSongDetails(counterpartId) }.getOrNull()
                ensureActive()
                val verified = details != null && isVerifiedCounterpart(
                    candidateTitle = details.title,
                    candidateChannel = details.artist,
                    candidateDurationSec = details.durationSeconds,
                    wantedTitle = cleanTrackTitle(trackTitle),
                    wantedArtist = trackArtist,
                    expectedDurationMs = expectedDurationMs,
                )
                if (verified && (!strict || acceptsLoopVersion(details?.title.orEmpty(), details?.durationSeconds?.toLong(), expectedDurationMs)) && (!strict || hasPlayableOfficialVideo(counterpartId))) {
                    Log.i(TAG, "Found verified Tier 1 official video for '$trackTitle': $counterpartId (${details?.title.orEmpty()})")
                    return@withContext counterpartId
                }
                Log.w(
                    TAG,
                    "Rejected Tier 1 counterpart for '$trackTitle': id=$counterpartId title=${details?.title.orEmpty()} channel=${details?.artist.orEmpty()}",
                )
            }
        }

        // Tier 2: Verified Innertube search fallback
        val cleanTitle = cleanTrackTitle(trackTitle)
        val cleanArtist = trackArtist.takeUnless { it.equals("Unknown artist", ignoreCase = true) }.orEmpty()
        val queries = officialVideoSearchQueries(trackTitle, trackArtist)

        for (query in queries) {
            ensureActive()
            val videoResults = runCatching {
                innerTube.searchVideos(query, limit = 20)
            }.getOrNull().orEmpty()

            ensureActive()
            val candidates = videoResults.filter { candidate ->
                candidate.videoId.isNotBlank() && (!strict || acceptsOfficialSearch(
                    candidate.title, candidate.artist, candidate.durationSeconds, cleanTitle, cleanArtist,
                    expectedDurationMs, candidate.officialMusicVideo, candidate.verifiedUploader,
                )) && isSameSongVideo(
                    candidateTitle = candidate.title,
                    candidateChannel = candidate.artist,
                    candidateSeconds = candidate.durationSeconds,
                    songTitle = cleanTitle,
                    songArtist = cleanArtist,
                    songDurationMs = expectedDurationMs,
                )
            }
            if (candidates.isEmpty()) continue

            val scored = candidates.mapNotNull { track ->
                val score = if (strict && track.officialMusicVideo) 150 else scoreVideoCandidate(
                    candidateTitle = track.title,
                    candidateArtist = track.artist,
                    candidateDurationSec = track.durationSeconds,
                    wantedTitle = cleanTitle,
                    wantedArtist = cleanArtist,
                    expectedDurationMs = expectedDurationMs,
                ) ?: return@mapNotNull null
                track to if (track.videoId == audioTrackVideoId) score + 10 else score
            }.sortedByDescending { it.second }

            for ((best, score) in scored.filter { it.second >= MIN_VIDEO_CANDIDATE_SCORE }.take(if (strict) 3 else 1)) {
                if (strict && !hasPlayableOfficialVideo(best.videoId)) continue
                Log.i(TAG, "Found Tier 2 official video for '$trackTitle': ${best.videoId} (${best.title}; ${best.artist}) score=$score")
                return@withContext best.videoId
            }
        }
        if (strict) {
            val linked = withTimeoutOrNull(12_000L) { searchMusicBrainzVideo(cleanTitle, cleanArtist, expectedDurationMs) }
            if (linked != null && hasPlayableOfficialVideo(linked)) return@withContext linked
            Log.i(TAG, "No verified official video found; using original cover")
        }
        null
    }

    private suspend fun musicBrainzJson(path: String, parameters: Map<String, String>): org.json.JSONObject? {
        val url = HttpUrl.Builder().scheme("https").host("musicbrainz.org")
            .addPathSegments("ws/2/$path").addQueryParameter("fmt", "json").apply {
                parameters.forEach { (key, value) -> addQueryParameter(key, value) }
            }.build()
        return musicBrainzGate.withLock {
            val elapsed = android.os.SystemClock.elapsedRealtime() - lastMusicBrainzCall
            if (elapsed < 1100L) delay(1100L - elapsed)
            lastMusicBrainzCall = android.os.SystemClock.elapsedRealtime()
            val request = okhttp3.Request.Builder().url(url)
                .header("User-Agent", "Melodify/5.8.1 (https://github.com/Aniket-Man/Melodify)")
                .build()
            val body = withTimeoutOrNull(4_000L) { http.newCall(request).awaitSuccessfulBodyOrNull() }
                ?: return@withLock null
            runCatching { org.json.JSONObject(body) }.getOrNull()
        }
    }

    /** Cross-catalog discovery, inspired by MVidarr. Catalog links are leads,
     * never authorization: the supported provider must independently confirm OMV. */
    private suspend fun searchMusicBrainzVideo(title: String, artist: String, duration: Long?): String? {
        fun quoted(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        val query = "recording:" + quoted(title) + " AND artist:" + quoted(artist) + " AND video:true"
        val result = musicBrainzJson("recording", mapOf("query" to query, "limit" to "5")) ?: return null
        val recordings = result.optJSONArray("recordings") ?: return null
        for (i in 0 until recordings.length()) {
            val recording = recordings.optJSONObject(i) ?: continue
            if (!recording.optBoolean("video") || TextMatch.normalize(recording.optString("title")) != TextMatch.normalize(title)) continue
            val credits = recording.optJSONArray("artist-credit") ?: continue
            val matches = (0 until credits.length()).any { index ->
                val credit = credits.optJSONObject(index)
                val name = credit?.optString("name").orEmpty()
                artist.split(ARTIST_SEPARATOR).any { TextMatch.normalize(it) == TextMatch.normalize(name) && name.isNotBlank() }
            }
            if (!matches || !acceptsLoopVersion(recording.optString("title"), recording.optLong("length", 0L) / 1000L, duration)) continue
            val mbid = recording.optString("id")
            if (!Regex("^[a-fA-F0-9-]{36}$").matches(mbid)) continue
            val relations = musicBrainzJson("recording/$mbid", mapOf("inc" to "url-rels"))
                ?.optJSONArray("relations") ?: continue
            for (index in 0 until relations.length()) {
                val resource = relations.optJSONObject(index)?.optJSONObject("url")?.optString("resource").orEmpty()
                val uri = runCatching { java.net.URI(resource) }.getOrNull() ?: continue
                if (uri.scheme != "https" && uri.scheme != "http") continue
                if (uri.host?.lowercase() !in setOf("youtube.com", "www.youtube.com", "music.youtube.com", "youtu.be")) continue
                val id = extractYoutubeVideoId(resource) ?: continue
                val official = try { innerTube.findCounterpartVideoId(id) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                if (official != id) continue
                val details = try { innerTube.fetchSongDetails(id) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                if (details != null && acceptsOfficialSearch(details.title, details.artist, details.durationSeconds,
                    title, artist, duration, officialMusicVideo = true, verifiedUploader = false)) {
                    Log.i(TAG, "Found MusicBrainz-linked, provider-confirmed official music video")
                    return id
                }
            }
            break
        }
        return null
    }

    private suspend fun hasPlayableOfficialVideo(id: String): Boolean = try {
        val bundle = getVideoBundle(id, null)
        bundle.videoId == id && com.aniket.melodify.app.data.canvas.loopVideoCandidates(bundle, 2160).isNotEmpty()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.i(TAG, "Verified video stream unavailable; trying another candidate")
        false
    }

    internal suspend fun fetchIntroOffsetMs(videoId: String): Long? {
        if (videoId.isBlank()) return null
        introHints.get(videoId)?.let { return it }
        val request = okhttp3.Request.Builder()
            .url("https://sponsor.ajay.app/api/skipSegments?videoID=$videoId&category=music_offtopic")
            .header("User-Agent", "Melodify-Android/1.0")
            .build()
        val body = withTimeoutOrNull(2_000L) { http.newCall(request).awaitSuccessfulBodyOrNull() } ?: return null
        val offset = withContext(Dispatchers.Default) {
            runCatching {
                val segments = org.json.JSONArray(body)
                (0 until segments.length()).firstNotNullOfOrNull { index ->
                    val range = segments.optJSONObject(index)?.optJSONArray("segment")
                        ?: return@firstNotNullOfOrNull null
                    val start = range.optDouble(0, 0.0)
                    val end = range.optDouble(1, 0.0)
                    (end * 1000.0).toLong().takeIf { start in 0.0..2.5 && end > start && end.isFinite() }
                } ?: 0L
            }.getOrNull()
        }
        return offset?.also { introHints.put(videoId, it) }
    }

    private fun officialVideoSearchQueries(trackTitle: String, trackArtist: String): List<String> {
        val title = cleanTrackTitle(trackTitle)
        val artist = trackArtist.takeUnless { it.equals("Unknown artist", ignoreCase = true) }.orEmpty()
        return listOf(
            "$artist - $title Official Music Video",
            "$title $artist official video",
            "$title $artist",
        ).map(String::trim).filter(String::isNotBlank).distinct()
    }

    private fun cleanTrackTitle(title: String): String {
        return title
            .replace(Regex("""\s*\(feat\..*?\)""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*\(with.*?\)""", RegexOption.IGNORE_CASE), "")
            // Video titles rarely repeat (From "Film"). Version clauses stay: they mean another rendition.
            .replace(Regex("""\s*[(\[]\s*from\s+[^)\]]*[)\]]""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*\[feat\..*?\]""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*-\s*remaster(?:ed)?(?:\s*\d{4})?""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*\(official\s*(?:music\s*)?video\)""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*\[official\s*(?:music\s*)?video\]""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*\(official\s*audio\)""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*\[official\s*audio\]""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*\(visualizer\)""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*\[visualizer\]""", RegexOption.IGNORE_CASE), "")
            .trim()
    }
}

private val alternateVersion = Regex(
    """\b(remix|rmx|mash[ -]?up|fan[ -]?(made|edit)|edit(ed)?|slowed|reverb|sped[ -]?up|nightcore|cover|lyrics?|lyrical|visuali[sz]er|karaoke|reaction|audio|topic|teaser|trailer|live|concert|performance|shorts?|bts|behind[ -]the[ -]scenes)\b""",
    RegexOption.IGNORE_CASE,
)

internal fun acceptsLoopVersion(title: String, seconds: Long?, expectedMs: Long?): Boolean =
    title.isNotBlank() && seconds != null && seconds > 0 &&
        !alternateVersion.containsMatchIn(title) &&
        (expectedMs == null || expectedMs <= 0L ||
            kotlin.math.abs(seconds * 1000L - expectedMs) <= (expectedMs / 5).coerceIn(20_000L, 60_000L))

/** Search cannot infer official provenance from a title alone. Use the provider's OMV
 * classification or verified uploader badge, plus a same-recording metadata gate. */
internal fun acceptsOfficialSearch(
    title: String, channel: String, seconds: Int?, wantedTitle: String, wantedArtist: String,
    expectedMs: Long?, officialMusicVideo: Boolean, verifiedUploader: Boolean,
): Boolean {
    if (!acceptsLoopVersion(title, seconds?.toLong(), expectedMs)) return false
    val normalizedTitle = TextMatch.normalize(title)
    val expectedTitle = TextMatch.normalize(wantedTitle)
    if (expectedTitle.isBlank() || " $expectedTitle " !in " $normalizedTitle ") return false
    if (!TextMatch.isSameTake(title, wantedTitle, wantedArtist, channel)) return false
    if (UNRELATED_UPLOAD_WORDS.any { it in normalizedTitle.split(' ') && it !in expectedTitle.split(' ') }) return false
    fun compact(value: String) = TextMatch.normalize(value).replace(" ", "")
    val uploader = compact(channel)
    val artists = wantedArtist.split(ARTIST_SEPARATOR).map(::compact).filter { it.length >= 3 }
    val artistChannel = artists.any { uploader == it || uploader == it + "vevo" || uploader == it + "official" }
    val artistInTitle = artists.any { it in compact(title) }
    if (officialMusicVideo) return artistChannel || artists.any { it in uploader } || artistInTitle
    if (!verifiedUploader) return false
    val label = LABEL_CHANNELS.any { uploader == it || uploader == it + "official" ||
        (it.length >= 5 && uploader.startsWith(it)) }
    val explicitVideo = listOf("official music video", "official video", "music video", "video song", "full video")
        .any { it in normalizedTitle }
    return explicitVideo && (artistChannel || (label && artistInTitle))
}
