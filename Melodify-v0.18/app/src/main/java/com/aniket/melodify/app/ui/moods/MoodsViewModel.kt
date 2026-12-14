package com.aniket.melodify.app.ui.moods

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aniket.melodify.app.data.music.HomeShelfItem
import com.aniket.melodify.app.data.music.MoodGroup
import com.aniket.melodify.app.data.music.MoodTile
import com.aniket.melodify.app.data.music.MoodsRepository
import com.aniket.melodify.app.ui.navigation.AppRouteNavigator
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal data class MoodsUiState(
    val groups: List<MoodGroup> = emptyList(),
    val isLoading: Boolean = true,
    val failed: Boolean = false,
    val refreshing: Boolean = false,
)

@HiltViewModel
internal class MoodsViewModel @Inject constructor(
    private val repository: MoodsRepository,
    private val navigator: AppRouteNavigator,
) : ViewModel() {
    private val mutableState = MutableStateFlow(MoodsUiState())
    val state = mutableState.asStateFlow()
    private var loadJob: Job? = null
    private val mutableArtwork = MutableStateFlow<Map<String, String>>(emptyMap())
    val artwork = mutableArtwork.asStateFlow()
    private val artworkAttempts = mutableSetOf<String>()
    private val artworkSlots = Semaphore(2)

    /** Only visible cards ask for art, with at most two lookups in flight. */
    suspend fun requestArtwork(tile: MoodTile) {
        if (mutableArtwork.value.containsKey(tile.key) || !artworkAttempts.add(tile.key)) return
        try {
            val cover = artworkSlots.withPermit {
                repository.fetchCategory(tile.browseId, tile.params).shelves.asSequence()
                    .flatMap { it.items.asSequence() }
                    .filterIsInstance<HomeShelfItem.Playlist>()
                    .mapNotNull { it.playlist.artworkUrl?.takeIf(String::isNotBlank) }
                    .firstOrNull()
            }
            if (cover != null) mutableArtwork.value = mutableArtwork.value + (tile.key to cover)
        } catch (cancelled: CancellationException) {
            artworkAttempts.remove(tile.key)
            throw cancelled
        } catch (_: Exception) {
            artworkAttempts.remove(tile.key)
            // The tinted geometry is the normal fallback if no category cover is available.
        }
    }

    init {
        refresh()
    }

    fun refresh() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val previous = mutableState.value
            mutableState.value = previous.copy(isLoading = previous.groups.isEmpty(),
                refreshing = previous.groups.isNotEmpty(), failed = false)
            artworkAttempts.clear()
            try {
                mutableState.value = MoodsUiState(groups = repository.fetchGroups(), isLoading = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableState.value = previous.copy(isLoading = false, refreshing = false, failed = true)
            }
        }
    }

    fun openAll() = navigator.navigateTo(MoodsRoutes.GROUPS)

    fun openTile(tile: MoodTile) = navigator.navigateTo(MoodsRoutes.category(tile))
}
