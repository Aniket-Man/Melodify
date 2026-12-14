package com.aniket.melodify.app.data.music

import com.aniket.melodify.app.data.ytmusic.YtMusicAuthManager
import com.aniket.melodify.app.data.ytmusic.YtConnection
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MoodsRepository @Inject constructor(
    private val api: InnerTubeMusicApi,
    private val ytAuth: YtMusicAuthManager,
) {
    private data class CategoryCacheEntry(val value: MoodCategory, val expiresMs: Long)
    private val categoryCache = object : LinkedHashMap<Pair<String, String>, CategoryCacheEntry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, String>, CategoryCacheEntry>?) =
            size > 64
    }
    private var cachedConnection: YtConnection? = null

    suspend fun fetchGroups(): List<MoodGroup> = withContext(Dispatchers.IO) {
        parseMoodGroups(browse(MOODS_BROWSE_ID))
    }

    suspend fun fetchCategory(browseId: String, params: String): MoodCategory = withContext(Dispatchers.IO) {
        require(browseId == MOOD_CATEGORY_BROWSE_ID && params.isNotBlank())
        val connection = ytAuth.awaitLoadedConnection()
        val key = browseId to params
        // Borrow playlist art and reuse the same category shelves when tapped.
        // Never reuse cached shelves after an account or channel switch.
        synchronized(categoryCache) {
            if (cachedConnection != connection) {
                categoryCache.clear()
                cachedConnection = connection
            }
            categoryCache[key]?.takeIf { it.expiresMs > SystemClock.elapsedRealtime() }
        }?.let { return@withContext it.value }
        val category = parseMoodCategory(browse(browseId, params), api)
        if (category.shelves.isNotEmpty()) synchronized(categoryCache) {
            if (cachedConnection == connection && ytAuth.connection.value == connection) {
                categoryCache[key] = CategoryCacheEntry(category, SystemClock.elapsedRealtime() + 600_000L)
            }
        }
        category
    }

    private suspend fun browse(browseId: String, params: String? = null): JsonObject {
        val authenticated = ytAuth.awaitLoadedConnection().isConnected
        val root = try {
            api.browseRoot(browseId, authenticated = authenticated, params = params)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (!authenticated) throw error
            currentCoroutineContext().ensureActive()
            api.browseRoot(browseId, authenticated = false, params = params)
        }
        currentCoroutineContext().ensureActive()
        return root
    }
}
