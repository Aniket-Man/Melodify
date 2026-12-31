package com.aniket.melodify.app.data.canvas

enum class LoopEngineMode { CLASSIC, HYBRID, ADVANCED }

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
    val engine: LoopEngineMode = LoopEngineMode.HYBRID,
    val sourceQualityBoost: Boolean = false,
    val experimentalHardwareAnalysis: Boolean = false,
) {
    val durationMs: Long get() = durationSeconds * 1000L
    fun legacyCacheKey(trackKey: String) = "mv-v5|$quality|$durationSeconds|$searchMode|$seamless|$beatAware|$trackKey" +
        if (sourceQualityBoost) "|boost" else ""
    fun classicalCacheKey(trackKey: String) = legacyCacheKey(trackKey).replaceFirst("mv-v5|","mv-v6|") + hardwareSuffix()
    fun cacheKey(trackKey: String) = classicalCacheKey(trackKey) +
        (if (engine == LoopEngineMode.CLASSIC) "" else "|director-v11|$engine")
    /** Local hits must be considered before any provider or regeneration, including prior compatible engine revisions. */
    internal fun localCacheKeys(trackKey: String): List<String> = buildList {
        add("user|$trackKey")
        val legacyUser = source == LoopVideoSource.SAVED_ONLY || (quality == 720 && durationSeconds == 10)
        if (legacyUser) add(trackKey)
        if (source != LoopVideoSource.SAVED_ONLY) {
            add(cacheKey(trackKey))
            val base = classicalCacheKey(trackKey)
            if (engine != LoopEngineMode.CLASSIC) {
                add("$base|ai-rank-v3|$engine")
                add("$base|ai-rank-v2|$engine")
            }
            add(base)
            add(legacyCacheKey(trackKey) + "|ai-rank-v1|$engine")
            add(legacyCacheKey(trackKey))
            add(legacyCacheKey(trackKey).replaceFirst("mv-v5|", "mv-v4|"))
            add("mv-v2|$quality|$durationSeconds|$trackKey")
        }
    }.distinct()
    // Earlier generated clips carry no evidence of an official counterpart.
    internal fun verifiedPlaybackKeys(trackKey: String) = buildList {
        add("user|$trackKey")
        if (source == LoopVideoSource.SAVED_ONLY) add(trackKey) else {
            add(cacheKey(trackKey) + "|official-v8")
            if (engine != LoopEngineMode.CLASSIC) add(cacheKey(trackKey) + "|continuous-v1|official-v8")
        }
    }

    private fun hardwareSuffix() = if (experimentalHardwareAnalysis) "|hardware-preview-v1" else ""
    fun analysisKey(trackKey: String, videoId: String) = "decision-v11|$durationSeconds|$searchMode|$seamless|$beatAware|$engine|$trackKey|$videoId" + hardwareSuffix()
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
    val engine: LoopEngineMode = LoopEngineMode.HYBRID,
    val sourceQualityBoost: Boolean = false,
    val prefetchEnabled: Boolean = true,
    val prefetchRecommendations: Boolean = true,
    val prefetchCount: Int = 5,
    val prefetchOverCellular: Boolean = false,
    val cacheLimitMb: Int = 512,
    val preferRemovableCache: Boolean = false,
    val experimentalHardwareAnalysis: Boolean = false,
) {
    val fetchOptions get() = LoopFetchOptions(quality, durationSeconds, source, searchMode, seamless, beatAware, engine, sourceQualityBoost, experimentalHardwareAnalysis)
    fun normalized() = copy(
        quality = quality.takeIf { it in QUALITIES } ?: 720,
        zoom = zoom.takeIf(Float::isFinite)?.coerceIn(1f, 2f) ?: 1f,
        horizontal = horizontal.takeIf(Float::isFinite)?.coerceIn(-1f, 1f) ?: 0f,
        vertical = vertical.takeIf(Float::isFinite)?.coerceIn(-1f, 1f) ?: 0f,
        darkness = darkness.takeIf(Float::isFinite)?.coerceIn(0f, .8f) ?: .45f,
        durationSeconds = durationSeconds.takeIf { it in DURATIONS } ?: 20,
        prefetchCount = prefetchCount.takeIf { it in PREFETCH_COUNTS } ?: 5,
        cacheLimitMb = cacheLimitMb.takeIf { it in CACHE_LIMITS_MB } ?: 512,
    )
    fun encode(): String = with(normalized()) {
        listOf(framing.name, quality, zoom, horizontal, vertical, darkness,
            trackSubject, durationSeconds, source.name, fallback.name, searchMode.name, seamless, beatAware,
            engine.name, sourceQualityBoost, prefetchEnabled, prefetchRecommendations,
            prefetchCount, prefetchOverCellular, cacheLimitMb, preferRemovableCache, experimentalHardwareAnalysis).joinToString("|")
    }

    companion object {
        val QUALITIES = listOf(360, 480, 720, 1080, 1440, 2160)
        val DURATIONS = listOf(6, 8, 10, 15, 20)
        val PREFETCH_COUNTS = listOf(3, 5, 10)
        val CACHE_LIMITS_MB = listOf(256, 512, 1024, 2048, 5120)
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
                    parts.getOrNull(13)?.let { runCatching { LoopEngineMode.valueOf(it) }.getOrNull() } ?: LoopEngineMode.HYBRID,
                    parts.getOrNull(14)?.toBooleanStrictOrNull() ?: false,
                    parts.getOrNull(15)?.toBooleanStrictOrNull() ?: true,
                    parts.getOrNull(16)?.toBooleanStrictOrNull() ?: true,
                    parts.getOrNull(17)?.toIntOrNull() ?: 5,
                    parts.getOrNull(18)?.toBooleanStrictOrNull() ?: false,
                    parts.getOrNull(19)?.toIntOrNull() ?: 512,
                    parts.getOrNull(20)?.toBooleanStrictOrNull() ?: false,
                    parts.getOrNull(21)?.toBooleanStrictOrNull() ?: false,
                ).normalized()
            }.getOrDefault(LoopVideoSettings())
        }
    }
}
