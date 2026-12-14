package com.aniket.melodify.app.ui.feed

import com.aniket.melodify.app.data.feed.FeedData
import com.aniket.melodify.app.data.generate.GeneratedTrack
import com.aniket.melodify.app.data.music.HomeShelf
import com.aniket.melodify.app.data.music.HomeShelfItem
import com.aniket.melodify.app.data.music.YouTubeMusicTrack

// Project from the original feed so restoring exclusions also restores cached recommendations.
internal fun FeedUiState.withRecommendationExclusions(keys: Set<String>): FeedUiState {
    if (keys.isEmpty()) return this
    fun allowed(track: YouTubeMusicTrack) = track.allowedBy(keys)
    fun shelves(shelves: List<HomeShelf>) = shelves.map { shelf ->
        shelf.copy(items = shelf.items.filterNot { it is HomeShelfItem.Track && !allowed(it.track) })
    }
    fun FeedData.filtered() = copy(
        nativeShelves = shelves(nativeShelves),
        quickPicks = quickPicks.filter(::allowed),
        mixes = mixes.filter { allowed(it.seed) },
        becauseYouListenTo = becauseYouListenTo?.let { it.copy(items = it.items.filter(::allowed)) },
        freshFinds = freshFinds.filter(::allowed),
    )
    return copy(
        feedData = feedData.filtered(),
        lastCompletedFeed = lastCompletedFeed?.filtered(),
        pagedShelves = shelves(pagedShelves),
        chipShelves = shelves(chipShelves),
        homeRecommendations = homeRecommendations.filter { allowed(it.track) },
    )
}

/**
 * [withRecommendationExclusions] with the last result reused while only non-shelf fields change:
 * refiltering every shelf on Main for each isLoadingMore-style flip cost a frame per update.
 * Not thread-safe; one per flow collector.
 */
internal fun recommendationExclusionFilter(): (FeedUiState, Set<String>) -> FeedUiState {
    var lastIn: FeedUiState? = null
    var lastKeys: Set<String>? = null
    var lastOut: FeedUiState? = null
    return { state, keys ->
        val i = lastIn
        val o = lastOut
        if (i != null && o != null && keys == lastKeys && state.feedData === i.feedData &&
            state.lastCompletedFeed === i.lastCompletedFeed && state.pagedShelves === i.pagedShelves &&
            state.chipShelves === i.chipShelves
        ) {
            val tail = state.homeRecommendations
            val oldTail = i.homeRecommendations
            val allowedTail = when {
                tail === oldTail -> o.homeRecommendations
                oldTail.size <= tail.size && (oldTail.isEmpty() || oldTail.last() === tail[oldTail.lastIndex]) ->
                    o.homeRecommendations + tail.drop(oldTail.size).filter { it.track.allowedBy(keys) }
                else -> tail.filter { it.track.allowedBy(keys) }
            }
            state.copy(
                feedData = o.feedData,
                lastCompletedFeed = o.lastCompletedFeed,
                pagedShelves = o.pagedShelves,
                chipShelves = o.chipShelves,
                homeRecommendations = allowedTail,
            )
        } else {
            state.withRecommendationExclusions(keys)
        }.also { lastIn = state; lastKeys = keys; lastOut = it }
    }
}

private fun YouTubeMusicTrack.allowedBy(excluded: Set<String>): Boolean =
    excluded.isEmpty() || GeneratedTrack(title, artist).key !in excluded
