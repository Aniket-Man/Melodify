package com.aniket.melodify.app.playback

import android.content.Context
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@UnstableApi
internal class BookStreamCache(context: Context, upstream: DataSource.Factory) : java.io.Closeable {
    private val cache by lazy {
        SimpleCache(
            File(context.cacheDir, "audiobook-streams"),
            LeastRecentlyUsedCacheEvictor(96L * 1024 * 1024),
            StandaloneDatabaseProvider(context),
        )
    }
    private val factory by lazy {
        CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    fun source(): DataSource = factory.createDataSource()

    fun request(original: DataSpec, resolved: Uri): DataSpec = original.buildUpon()
        .setUri(resolved)
        .setKey(key(original.uri.authority.orEmpty(), original.uri.encodedPath.orEmpty(), resolved))
        .build()

    fun hasCachedAudio(bookId: String, section: Int, resolved: Uri): Boolean =
        cache.getCachedSpans(key(bookId, "/$section", resolved)).isNotEmpty()

    private fun key(bookId: String, sectionPath: String, resolved: Uri) = "librivox-v1|$bookId|$sectionPath|$resolved"

    override fun close() = cache.release()

    suspend fun prefetch(origin: Uri, resolved: Uri) = coroutineScope {
        val spec = request(DataSpec.Builder().setUri(origin).setLength(384L * 1024).build(), resolved)
        val writer = CacheWriter(factory.createDataSource(), spec, null, null)
        suspendCancellableCoroutine { continuation ->
            val task = launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                try {
                    writer.cache()
                    continuation.resume(Unit)
                } catch (failure: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(failure)
                }
            }
            continuation.invokeOnCancellation {
                writer.cancel()
                task.cancel()
            }
            task.start()
        }
    }
}
