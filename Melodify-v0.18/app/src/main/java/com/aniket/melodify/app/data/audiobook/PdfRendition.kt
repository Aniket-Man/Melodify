package com.aniket.melodify.app.data.audiobook

import android.content.Context
import com.aniket.melodify.app.BuildConfig
import java.io.File

/**
 * The selected providers are carried in the existing cursor voice key so background
 * preparation, after-restart playback, and Read Along all use the same snapshot.
 * Existing Android voice identifiers keep their exact value and disk key.
 */
internal data class PdfRendition(val indic: Boolean, val mithi: Boolean, val voice: String?) {
    val identity: PdfEngineIdentity
        get() = PdfEngineIdentity(
            if (indic) "indictrans2-${PdfNativeModelSpecs.indic.revision}" else PdfEngineIdentity.DEFAULT_TRANSLATION,
            if (mithi) "mithi-edge-${PdfNativeModelSpecs.edge.revision}" else PdfEngineIdentity.DEFAULT_SPEECH,
        )

    fun voiceKey(): String? {
        if (!indic && !mithi) return voice
        return "@pdf1:${if (indic) "indic" else "mlkit"}:${if (mithi) "mithi" else "android"}:${voice.orEmpty()}"
    }

    companion object {
        val mithiVoices = listOf("satvik", "charvi", "ahana", "vaidehi", "malini", "jahnavi", "anirban", "nakul", "vasant", "siddhant")
        
        fun mithiSupports(language: String) = narrationLanguageCode(language) in setOf("hi", "bn")

        fun indicSupports(source: String, target: String) =
            narrationLanguageCode(source) == "en" && mithiSupports(target)

        fun parse(key: String?): PdfRendition {
            if (key?.startsWith("@pdf1:") != true) return PdfRendition(false, false, key)
            val values = key.split(':', limit = 4)
            if (values.size != 4 || values[1] !in setOf("mlkit", "indic") ||
                values[2] !in setOf("android", "mithi")) throw BookException("Unrecognized PDF narration setup.")
            return PdfRendition(values[1] == "indic", values[2] == "mithi", values[3].ifEmpty { null })
        }
    }
}

internal interface NativePdfEngines {
    suspend fun translate(units: List<String>, from: String, to: String): List<String>
    suspend fun synthesize(
        paragraphs: List<String>, ranges: List<List<IntRange>>, language: String, voice: String, destination: File,
    ): NarrationTiming
}

internal fun loadNativePdfEngines(context: Context): NativePdfEngines {
    if (!BuildConfig.DEBUG || !BuildConfig.NATIVE_AUDIOBOOK_DOWNLOAD_QA) {
        throw BookException("The selected PDF engine is unavailable in this build.")
    }
    return try {
        Class.forName("com.aniket.melodify.app.data.audiobook.engine.NativePdfNarrationBackend")
            .getConstructor(Context::class.java).newInstance(context.applicationContext) as NativePdfEngines
    } catch (_: ReflectiveOperationException) {
        throw BookException("The selected PDF engine couldn’t be started.")
    } catch (_: LinkageError) {
        throw BookException("The selected PDF engine does not support this device.")
    }
}
