package com.aniket.melodify.app.data.audiobook

data class BookReaderSettings(
    val language: String = "",
    val voice: String? = null,
    val speed: Float = 1f,
    val follow: Boolean = true,
    val originalPage: Boolean = false,
    val wifiOnlyTranslation: Boolean = true,
)
