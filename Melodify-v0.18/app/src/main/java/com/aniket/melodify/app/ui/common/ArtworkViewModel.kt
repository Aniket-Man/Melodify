package com.aniket.melodify.app.ui.common

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aniket.melodify.app.data.artwork.ArtworkRepository
import com.aniket.melodify.app.data.network.NetworkMonitor
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import javax.inject.Inject

private const val CRASH_TAG = "ArtworkCrash"

@HiltViewModel
class ArtworkViewModel @Inject constructor(
    private val repository: ArtworkRepository,
    networkMonitor: NetworkMonitor,
) : ViewModel() {

    /** key -> url ("" = confirmed no art anywhere; absent = not yet resolved). */
    val resolved: StateFlow<Map<String, String>> = repository.resolved
    val isCellular: StateFlow<Boolean> = networkMonitor.isCellular

    fun refresh(name: String, artist: String) {
        viewModelScope.launch { repository.forceRefresh(name, artist) }
    }

    suspend fun resolve(name: String, artist: String) {
        // Keep the lookup tied to the requesting composition so a scrolling
        // feed can cancel work for rows that have already left the viewport.
        try {
            repository.resolve(name = name, artist = artist)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (t: Throwable) {
            Log.e(CRASH_TAG, "Unexpected exception escaped ArtworkRepository.resolve() and was suppressed | Track: $name | Artist: $artist", t)
        }
    }
}
