package com.aniket.melodify.app.ui.player

internal data class ArtworkSleeveSize(val width: Float, val height: Float)

/** Visible cover rectangle within the reserved player space, without cropping. */
internal fun measureArtworkSleeve(maxWidth: Float, maxHeight: Float, aspect: Float): ArtworkSleeveSize {
    require(maxWidth.isFinite() && maxWidth >= 0f && maxHeight.isFinite() && maxHeight >= 0f)
    val ratio = aspect.takeIf { it.isFinite() && it > 0f } ?: 1f
    val width = minOf(maxWidth, maxHeight * ratio)
    return ArtworkSleeveSize(width, width / ratio)
}
