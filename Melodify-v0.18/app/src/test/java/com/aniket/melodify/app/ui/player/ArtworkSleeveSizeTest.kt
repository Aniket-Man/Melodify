package com.aniket.melodify.app.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

class ArtworkSleeveSizeTest {
    @Test fun wideThumbnailGetsAWideFrameWithNoExtraSquareCard() {
        val size = measureArtworkSleeve(320f, 320f, 16f / 9f)
        assertEquals(320f, size.width, 0.01f)
        assertEquals(180f, size.height, 0.01f)
    }

    @Test fun squareArtAndPortraitBookKeepTheirProportions() {
        assertEquals(ArtworkSleeveSize(320f, 320f), measureArtworkSleeve(320f, 320f, 1f))
        val book = measureArtworkSleeve(320f, 300f, 2f / 3f)
        assertEquals(200f, book.width, 0.01f)
        assertEquals(300f, book.height, 0.01f)
    }

    @Test fun unavailableImageDimensionsStartWithASquare() {
        assertEquals(ArtworkSleeveSize(240f, 240f), measureArtworkSleeve(280f, 240f, Float.NaN))
    }
}
