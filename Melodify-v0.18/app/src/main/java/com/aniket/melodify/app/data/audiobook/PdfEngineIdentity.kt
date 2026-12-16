package com.aniket.melodify.app.data.audiobook

/**
 * Snapshot selected when a PDF rendition is created. The text key deliberately
 * excludes the voice so changing a speaker does not translate the book again.
 * Until an alternate engine can actually generate audio, callers select Default.
 */
internal data class PdfEngineIdentity(
    val translation: String = DEFAULT_TRANSLATION,
    val speech: String = DEFAULT_SPEECH,
) {
    init {
        require(TRANSLATORS.matches(translation) && SPEAKERS.matches(speech))
    }

    fun translationLayerKey(base: String): String = "$translation-$base"

    fun speechMaterial(base: String): String =
        if (this == Default) base else "$base|translator=$translation|speaker=$speech"

    companion object {
        const val DEFAULT_TRANSLATION = "mlkit-17.0.3"
        const val DEFAULT_SPEECH = "android-tts"
        private val TRANSLATORS = Regex("mlkit-17\\.0\\.3|indictrans2-[a-f0-9]{12,40}")
        private val SPEAKERS = Regex("android-tts|mithi-edge-[a-f0-9]{12,40}")
        val Default = PdfEngineIdentity()
    }
}
