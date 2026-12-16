package com.aniket.melodify.app.data.canvas

import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BestPartClipDeviceTest {
    @Test fun trimsAndReplaysARealSilentMp4() = runBlocking {
        val inst = InstrumentationRegistry.getInstrumentation()
        val app = inst.targetContext
        val key = UUID.randomUUID().toString()
        val source = File(app.cacheDir, "picked-test-" + key + ".mp4")
        inst.context.assets.open("best-part-clip-fixture.mp4").use { input ->
            source.outputStream().use { output -> input.copyTo(output) }
        }
        val store = BestPartClipStore(app)
        assertNull(store.cached(key))
        assertNull(store.prepare(key, Uri.fromFile(source), 1000, 3000))
        val clip = requireNotNull(store.prepareAuthorized(key, Uri.fromFile(source), 1000, 3000))
        try {
            assertEquals(clip, store.cached(key))
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(requireNotNull(clip.path))
                assertEquals(1, extractor.trackCount)
                val format = extractor.getTrackFormat(0)
                assertTrue(requireNotNull(format.getString(MediaFormat.KEY_MIME)).startsWith("video/"))
                assertTrue(format.getLong(MediaFormat.KEY_DURATION) in 2_800_000L..3_200_000L)
            } finally { extractor.release() }
        } finally {
            source.delete()
            clip.path?.let { File(it).delete() }
        }
    }
}
