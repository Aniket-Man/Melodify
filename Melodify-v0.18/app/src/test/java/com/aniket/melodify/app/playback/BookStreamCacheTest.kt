package com.aniket.melodify.app.playback

import android.app.Application
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = Application::class)
class BookStreamCacheTest {
    @Test fun prefetchWarmsThePlaybackKeyAndCachedSeekWorksOffline() = runBlocking {
        val bytes = ByteArray(600 * 1024) { (it % 251).toByte() }
        val misses = mutableListOf<Long>()
        var online = true
        val upstream = ResolvingDataSource.Factory(DataSource.Factory { ByteArrayDataSource(bytes) }) { request ->
            if (!online) throw IOException("Offline fixture")
            misses += request.position
            request
        }
        val origin = Uri.parse("melodify-book://edition-a/1?lang=en")
        val remote = Uri.parse("https://archive.org/download/fiction-a/chapter.mp3")
        BookStreamCache(RuntimeEnvironment.getApplication(), upstream).use { cache ->
            cache.prefetch(origin, remote)
            assertEquals(listOf(0L), misses)
            assertTrue(cache.hasCachedAudio("edition-a", 1, remote))
            online = false
            val data = DataSpec.Builder().setUri(origin).setPosition(120_000).setLength(128).build()
            val source = cache.source()
            try {
                source.open(cache.request(data, remote))
                val read = ByteArray(128)
                assertEquals(128, source.read(read, 0, read.size))
                assertArrayEquals(bytes.copyOfRange(120_000, 120_128), read)
            } finally {
                source.close()
            }
            assertThrows(IOException::class.java) {
                try {
                    source.open(cache.request(data.buildUpon().setPosition(500_000).build(), remote))
                } finally {
                    source.close()
                }
            }
            assertThrows(IOException::class.java) {
                try {
                    val other = data.withUri(Uri.parse("melodify-book://edition-b/1?lang=en"))
                    source.open(cache.request(other, remote))
                } finally {
                    source.close()
                }
            }
            online = true
            try {
                source.open(cache.request(data.buildUpon().setPosition(500_000).build(), remote))
                assertTrue(source.read(ByteArray(128), 0, 128) > 0)
            } finally {
                source.close()
            }
            assertTrue(misses.contains(500_000))
        }
    }
}
