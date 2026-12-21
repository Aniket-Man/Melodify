package com.aniket.melodify.app.data.canvas

import android.content.Context
import android.net.Uri
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File

/**
 * Disk cache for canvas clips — looping video clips played over cover art.
 *
 * A 5-second clip behind a 4-minute track loops ~50 times. Without caching,
 * ExoPlayer consumes each buffer and re-requests bytes from the network at position 0,
 * causing 50 downloads of the same file.
 *
 * Wrapping the upstream in [CacheDataSource] ensures only the first loop reaches the network;
 * all subsequent loops and re-plays stream directly from disk.
 */
@OptIn(UnstableApi::class)
object CanvasCache {

    private const val CACHE_LIMIT_BYTES = 150L * 1024 * 1024 // 150 MB

    @Volatile
    private var cache: SimpleCache? = null

    /**
     * Initializes the cache directory and database provider once per process.
     */
    @Synchronized
    fun init(context: Context) {
        if (cache != null) return
        val cacheDir = File(context.cacheDir, "canvas")
        val evictor = LeastRecentlyUsedCacheEvictor(CACHE_LIMIT_BYTES)
        val dbProvider = StandaloneDatabaseProvider(context)
        cache = SimpleCache(cacheDir, evictor, dbProvider)
    }

    /** Warm only known progressive clips; HLS/DASH playlists need their own segment plan.
     * Bound bytes and read time so prediction does not turn into unbounded streaming. */
    internal suspend fun warmProgressive(context: Context, artwork: CanvasArtwork): Boolean = withContext(Dispatchers.IO) {
        val uri = Uri.parse(artwork.url)
        if (uri.scheme != "https" || !uri.path.orEmpty().endsWith(".mp4", ignoreCase = true)) return@withContext false
        val maxBytes = 8L * 1024L * 1024L
        val http = DefaultHttpDataSource.Factory().setUserAgent(CANVAS_UA)
            .setAllowCrossProtocolRedirects(false).setConnectTimeoutMs(4_000).setReadTimeoutMs(4_000)
        val source = dataSourceFactory(context, DefaultDataSource.Factory(context, http)).createDataSource()
        try {
            val expected = source.open(DataSpec.Builder().setUri(uri).build())
            if (expected <= 0 || expected > maxBytes) return@withContext false
            val buffer = ByteArray(32 * 1024)
            var read = 0L
            while (read < expected) {
                currentCoroutineContext().ensureActive()
                val count = source.read(buffer, 0, minOf(buffer.size.toLong(), expected - read).toInt())
                if (count <= 0) break
                read += count
            }
            read == expected
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        } finally {
            runCatching { source.close() }
        }
    }

    /**
     * Wraps an [upstream] DataSource.Factory in a caching data source.
     */
    fun dataSourceFactory(context: Context, upstream: DataSource.Factory): DataSource.Factory {
        init(context)
        val activeCache = cache ?: return upstream
        return CacheDataSource.Factory()
            .setCache(activeCache)
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }
}
