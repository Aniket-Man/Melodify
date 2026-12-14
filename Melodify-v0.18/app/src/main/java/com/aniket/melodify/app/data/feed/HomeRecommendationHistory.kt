package com.aniket.melodify.app.data.feed

import android.content.Context
import com.aniket.melodify.app.data.music.YouTubeMusicTrack
import com.aniket.melodify.app.util.normalizedDiscoveryKey

internal fun YouTubeMusicTrack.homeRecommendationKey(): String = normalizedDiscoveryKey(title, artist)

internal class HomeRecommendationHistory(context: Context) {
    private val prefs = context.getSharedPreferences("home_recommendation_history", Context.MODE_PRIVATE)
    private var cachedKeys: Set<String>? = null

    @Synchronized
    fun keys(): Set<String> = cachedKeys ?: prefs.getString("seen", null).orEmpty()
        .lineSequence().filter(String::isNotBlank).take(400).toCollection(LinkedHashSet())
        .also { cachedKeys = it }

    @Synchronized
    fun remember(impressions: Collection<String>) {
        if (impressions.isEmpty()) return
        val updated = LinkedHashSet(keys())
        impressions.forEach { key ->
            updated.remove(key)
            updated.add(key)
        }
        val recent = updated.toList().takeLast(400).toSet()
        if (recent.toList() == cachedKeys?.toList()) return
        cachedKeys = recent
        prefs.edit().putString("seen", recent.joinToString("\n")).apply()
    }
}

/** Keep shelf order stable and replace at most two previously seen songs per refresh. */
internal fun rotateHomeRecommendations(
    previous: List<YouTubeMusicTrack>,
    ranked: List<YouTubeMusicTrack>,
    seen: Set<String>,
    limit: Int,
): List<YouTubeMusicTrack> {
    val rankedUnique = ranked.distinctBy(YouTubeMusicTrack::homeRecommendationKey)
    if (previous.isEmpty()) {
        return rankedUnique.sortedBy { it.homeRecommendationKey() in seen }.take(limit)
    }
    val result = previous.distinctBy(YouTubeMusicTrack::homeRecommendationKey).take(limit).toMutableList()
    val existing = result.mapTo(mutableSetOf(), YouTubeMusicTrack::homeRecommendationKey)
    val additions = rankedUnique.filter { it.homeRecommendationKey() !in existing }
    val replacements = additions.filter { it.homeRecommendationKey() !in seen }
    result.indices.filter { result[it].homeRecommendationKey() in seen }
        .take(2).zip(replacements).forEach { (index, replacement) -> result[index] = replacement }
    val kept = result.mapTo(mutableSetOf(), YouTubeMusicTrack::homeRecommendationKey)
    return result + additions.filter { it.homeRecommendationKey() !in kept }.take(limit - result.size)
}
