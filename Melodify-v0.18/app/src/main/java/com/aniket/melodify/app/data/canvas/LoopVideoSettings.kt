package com.aniket.melodify.app.data.canvas

enum class LoopFramingMode { SMART, FILL, ORIGINAL, MANUAL }
enum class LoopVideoSource { AUTO, CANVAS_FIRST, MUSIC_VIDEO_FIRST, SAVED_ONLY }
enum class LoopVideoFallback { ARTWORK, COVER, FIT }
enum class LoopSearchMode(val candidateLimit: Int) { FAST(2), BALANCED(5), CINEMATIC(10) }

/** Render-only changes must not restart network lookup. */
data class LoopFetchOptions(
    val quality: Int = 720,
    val durationSeconds: Int = 20,
    val source: LoopVideoSource = LoopVideoSource.AUTO,
    val searchMode: LoopSearchMode = LoopSearchMode.BALANCED,
    val seamless: Boolean = true,
    val beatAware: Boolean = true,
) {
    val durationMs: Long get() = durationSeconds * 1000L
    fun cacheKey(trackKey: String) = "mv-v5|$quality|$durationSeconds|$searchMode|$seamless|$beatAware|$trackKey"
    fun analysisKey(trackKey: String, videoId: String) = "decision-v3|$durationSeconds|$searchMode|$seamless|$beatAware|$trackKey|$videoId"
}

data class LoopVideoSettings(
    val framing: LoopFramingMode = LoopFramingMode.SMART,
    val quality: Int = 720,
    val zoom: Float = 1f,
    val horizontal: Float = 0f,
    val vertical: Float = 0f,
    val darkness: Float = .45f,
    val trackSubject: Boolean = true,
    val durationSeconds: Int = 20,
    val source: LoopVideoSource = LoopVideoSource.AUTO,
    val fallback: LoopVideoFallback = LoopVideoFallback.ARTWORK,
    val searchMode: LoopSearchMode = LoopSearchMode.BALANCED,
    val seamless: Boolean = true,
    val beatAware: Boolean = true,
) {
    val fetchOptions get() = LoopFetchOptions(quality, durationSeconds, source, searchMode, seamless, beatAware)
    fun normalized() = copy(
        quality = quality.takeIf { it in QUALITIES } ?: 720,
        zoom = zoom.takeIf(Float::isFinite)?.coerceIn(1f, 2f) ?: 1f,
        horizontal = horizontal.takeIf(Float::isFinite)?.coerceIn(-1f, 1f) ?: 0f,
        vertical = vertical.takeIf(Float::isFinite)?.coerceIn(-1f, 1f) ?: 0f,
        darkness = darkness.takeIf(Float::isFinite)?.coerceIn(0f, .8f) ?: .45f,
        durationSeconds = durationSeconds.takeIf { it in DURATIONS } ?: 20,
    )
    fun encode(): String = with(normalized()) {
        listOf(framing.name, quality, zoom, horizontal, vertical, darkness,
            trackSubject, durationSeconds, source.name, fallback.name, searchMode.name, seamless, beatAware).joinToString("|")
    }

    companion object {
        val QUALITIES = listOf(360, 480, 720, 1080, 1440, 2160)
        val DURATIONS = listOf(6, 10, 15, 20)
        fun decode(value: String?): LoopVideoSettings {
            val parts = value?.split('|') ?: return LoopVideoSettings()
            return runCatching {
                LoopVideoSettings(
                    LoopFramingMode.valueOf(parts[0]), parts[1].toInt(),
                    parts[2].toFloat(), parts[3].toFloat(), parts[4].toFloat(),
                    parts[5].toFloat(), parts[6].toBooleanStrict(), parts[7].toInt(),
                    LoopVideoSource.valueOf(parts[8]), LoopVideoFallback.valueOf(parts[9]),
                    parts.getOrNull(10)?.let { runCatching { LoopSearchMode.valueOf(it) }.getOrNull() } ?: LoopSearchMode.BALANCED,
                    parts.getOrNull(11)?.toBooleanStrictOrNull() ?: true,
                    parts.getOrNull(12)?.toBooleanStrictOrNull() ?: true,
                ).normalized()
            }.getOrDefault(LoopVideoSettings())
        }
    }
}
