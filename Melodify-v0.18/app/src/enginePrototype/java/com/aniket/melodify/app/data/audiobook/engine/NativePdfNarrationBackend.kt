package com.aniket.melodify.app.data.audiobook.engine

import android.content.Context
import com.aniket.melodify.app.data.audiobook.BookException
import com.aniket.melodify.app.data.audiobook.NarrationTiming
import com.aniket.melodify.app.data.audiobook.NativePdfEngines
import com.aniket.melodify.app.data.audiobook.PdfNativeModelInstaller
import com.aniket.melodify.app.data.audiobook.narrationLanguageCode
import com.aniket.melodify.app.data.audiobook.preparePdfSentenceAudio
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Path

/** Optional engines keep translation and synthesis independently callable. */
internal class NativePdfNarrationBackend(context: Context, private val pronunciationAssets: Path?) : NativePdfEngines {
    constructor(context: Context) : this(context, null)
    private val app = context.applicationContext
    private val installer = PdfNativeModelInstaller(app)

    override suspend fun translate(units: List<String>, from: String, to: String): List<String> =
        withContext(Dispatchers.IO) {
            val input = narrationLanguageCode(from)
            val output = narrationLanguageCode(to)
            if (input == output) return@withContext units
            if (input != "en" || output !in setOf("hi", "bn")) {
                throw BookException("This IndicTrans2 engine supports English to Bengali and Hindi.")
            }
            localInference.withLock {
                val model = installer.ready(PdfNativeModelInstaller.Pack.TRANSLATION)
                    ?: throw BookException("Download the IndicTrans2 pack before translating.")
                IndicTrans2TextEngine(model.toPath(), IndicPdfTextFrontend(), 2).use { engine ->
                    units.map { text ->
                        currentCoroutineContext().ensureActive()
                        engine.translateEnglishSentence(text, output)
                    }
                }
            }
        }

    override suspend fun synthesize(
        paragraphs: List<String>, ranges: List<List<IntRange>>, language: String, voice: String, destination: File,
    ): NarrationTiming = withContext(Dispatchers.IO) {
        val lang = narrationLanguageCode(language)
        if (lang !in setOf("hi", "bn")) throw BookException("Mithi narration is available for Bengali and Hindi.")
        localInference.withLock {
            val pack = installer.ready(PdfNativeModelInstaller.Pack.VOICE)
                ?: throw BookException("Download the Mithi Edge voice pack before listening.")
            val phonemizer = pronunciationAssets ?: installer.pronunciationReady()?.toPath()
                ?: throw BookException("Download the Mithi Edge pronunciation files before listening.")
            MithiPdfNarrator(app, pack.toPath().resolve("onnx"), phonemizer).use { narrator ->
                preparePdfSentenceAudio(paragraphs, ranges, destination) { sentence, segment ->
                    val pcm = narrator.render(sentence, lang, voice)
                    currentCoroutineContext().ensureActive()
                    MithiEdgeAudioDecoder.writeWav(segment.toPath(), pcm)
                }
            }
        }
    }

    private companion object { val localInference = Mutex() }
}
