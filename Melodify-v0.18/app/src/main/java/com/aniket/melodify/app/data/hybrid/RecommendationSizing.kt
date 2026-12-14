// Adapted from Cubic Music (GPL-3.0), pinned revision ec18170926c47cd005e8cf2705baff5df1845c53.
package com.aniket.melodify.app.data.hybrid

internal object RecommendationSizing {
    fun cubicAdaptiveCount(playlistSize: Int): Int = when {
                    playlistSize <= 50 -> 10
                    playlistSize <= 100 -> 20
                    playlistSize <= 250 -> 30
                    playlistSize <= 500 -> 50
                    playlistSize <= 1000 -> 75
                    playlistSize <= 2000 -> 100
                    else -> 120
    }
    // Keep the initial shelf substantial, while bounding client-side work.
    fun quickPicks(librarySize: Int): Int = cubicAdaptiveCount(librarySize).coerceIn(30, 50)
    fun freshFinds(librarySize: Int): Int = (quickPicks(librarySize) * 4 / 5)
}
