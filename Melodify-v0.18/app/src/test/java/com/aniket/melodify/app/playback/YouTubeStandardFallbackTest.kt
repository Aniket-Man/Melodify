package com.aniket.melodify.app.playback

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test

class YouTubeStandardFallbackTest {
    @Test fun youtubeSuccessDoesNotLookUpSaavn() = runBlocking {
        assertEquals("youtube", resolveYouTubeThenFallback({ "youtube" }, {
            error("Must not look up JioSaavn")
        }))
    }

    @Test fun unavailableYouTubeTriesSaavnAfterward() = runBlocking {
        val attempts = mutableListOf<String>()
        val picked = resolveYouTubeThenFallback(
            youtube = { attempts += "youtube"; throw IOException("No source") },
            fallback = { attempts += "saavn"; "saavn" },
        )
        assertEquals("saavn", picked)
        assertEquals(listOf("youtube", "saavn"), attempts)
    }

    @Test fun cancellationDoesNotStartFallback() = runBlocking {
        val cancelled = CancellationException("New track")
        try {
            resolveYouTubeThenFallback<String>({ throw cancelled }, { error("Must not look up JioSaavn") })
            fail("Expected cancellation")
        } catch (error: CancellationException) {
            assertSame(cancelled, error)
        }
    }

    @Test fun noFallbackKeepsOriginalFailure() = runBlocking {
        val original = IOException("No YouTube stream")
        try {
            resolveYouTubeThenFallback<String>({ throw original }, { null })
            fail("Expected original failure")
        } catch (error: IOException) {
            assertSame(original, error)
        }
    }
}
