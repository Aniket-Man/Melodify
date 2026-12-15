package com.aniket.melodify.app.data.audiobook

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class BookNarration(private val context: Context) {
    private val ttsMutex = Mutex()
    private class PendingSpeech {
        val finished = CompletableDeferred<Boolean>()
        private val ranges = mutableListOf<EngineRange>()
        fun mark(range: EngineRange) = synchronized(ranges) {
            if (ranges.size <= 3_000) ranges.add(range)
        }
        fun markers(): List<EngineRange> = synchronized(ranges) { ranges.toList() }
    }

    private val pending = ConcurrentHashMap<String, PendingSpeech>()
    private var engine: TextToSpeech? = null

    suspend fun voices(language: String): List<Voice> = ttsMutex.withLock { localVoices(engine(), language) }

    fun supportsTranslation(source: String, target: String) =
        translationStatus(source, target) { supportsLocalTranslation() && TranslateLanguage.fromLanguageTag(it) != null }

    suspend fun translate(paragraphs: List<String>, source: String, target: String): List<String> {
        if (narrationLanguageCode(source) == narrationLanguageCode(target)) return paragraphs
        val translator = Translation.getClient(translationOptions(source, target))
        try {
            return paragraphs.map { paragraph ->
                BookText.chunks(paragraph, Locale.forLanguageTag(source), 3000)
                    .map { translator.translate(it).awaitResult("Translation is unavailable. Download the language pack or choose Original.") }
                    .joinToString(" ")
                    .takeIf(String::isNotBlank) ?: throw BookException("Translation returned no text. Try again or choose Original.")
            }
        } finally {
            translator.close()
        }
    }

    suspend fun installModels(source: String, target: String, wifiOnly: Boolean) {
        if (narrationLanguageCode(source) == narrationLanguageCode(target)) return
        val translator = Translation.getClient(translationOptions(source, target))
        try {
            val conditions = DownloadConditions.Builder().apply { if (wifiOnly) requireWifi() }.build()
            try {
                kotlinx.coroutines.withTimeout(240_000L) {
                    translator.downloadModelIfNeeded(conditions).awaitResult(
                        if (wifiOnly) "Couldn’t download the language packs. Connect to Wi-Fi or turn off Wi-Fi only to allow mobile data."
                        else "Couldn’t download the language packs. Check your connection and retry.",
                    )
                }
            } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                throw BookException(if (wifiOnly) "The pack download didn’t finish. Check Wi-Fi or allow mobile data and retry."
                    else "The pack download didn’t finish. Check your internet connection and retry.")
            }
        } finally {
            translator.close()
        }
    }

    suspend fun modelsReady(source: String, target: String): Boolean {
        if (narrationLanguageCode(source) == narrationLanguageCode(target)) return true
        val from = TranslateLanguage.fromLanguageTag(Locale.forLanguageTag(source).language) ?: return false
        val to = TranslateLanguage.fromLanguageTag(Locale.forLanguageTag(target).language) ?: return false
        val available = try {
            withTimeoutOrNull(8_000L) { installedModels() }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: BookException) {
            null
        }
        if (available != null) {
            val builtIn = available + TranslateLanguage.ENGLISH
            return from in builtIn && to in builtIn
        }
        // A failed inventory call does not mean the actual translation model is missing.
        // This checks an installed model without downloading anything or reading the PDF.
        val translator = Translation.getClient(translationOptions(source, target))
        return try {
            withTimeoutOrNull(6_000L) { translator.translate("1").awaitResult("Couldn’t check translation packs.") } != null
        } finally {
            translator.close()
        }
    }

    suspend fun installedModels(): Set<String> = RemoteModelManager.getInstance()
        .getDownloadedModels(TranslateRemoteModel::class.java)
        .awaitResult("Couldn’t check the translation packs.").map { it.language }.toSet()

    suspend fun installModel(language: String, wifiOnly: Boolean) {
        val model = downloadableModel(language)
        val conditions = DownloadConditions.Builder().apply { if (wifiOnly) requireWifi() }.build()
        val done = withTimeoutOrNull(120_000L) {
            RemoteModelManager.getInstance().download(model, conditions)
                .awaitResult("The translation pack couldn’t download. Check your connection and available storage.")
            true
        }
        if (done != true) throw BookException("The pack hasn’t finished. Check Wi-Fi and try again.")
    }

    suspend fun removeModel(language: String) {
        RemoteModelManager.getInstance().deleteDownloadedModel(downloadableModel(language))
            .awaitResult("The translation pack couldn’t be removed.")
    }

    private fun downloadableModel(language: String): TranslateRemoteModel {
        val code = TranslateLanguage.fromLanguageTag(narrationLanguageCode(language))
        if (!supportsLocalTranslation() || code == null || code == TranslateLanguage.ENGLISH) {
            throw BookException("There is no optional ML Kit download for this language on this device.")
        }
        return TranslateRemoteModel.Builder(code).build()
    }

    private fun supportsLocalTranslation(): Boolean = listOf(
        android.content.pm.PackageManager.FEATURE_LEANBACK,
        android.content.pm.PackageManager.FEATURE_TELEVISION,
        android.content.pm.PackageManager.FEATURE_AUTOMOTIVE,
        android.content.pm.PackageManager.FEATURE_WATCH,
        android.content.pm.PackageManager.FEATURE_EMBEDDED,
    ).none(context.packageManager::hasSystemFeature)

    private fun translationOptions(source: String, target: String): TranslatorOptions {
        if (!supportsLocalTranslation()) throw BookException("On-device translation is available on phones and tablets. Choose Original on this device.")
        val from = TranslateLanguage.fromLanguageTag(Locale.forLanguageTag(source).language) ?: throw BookException("Translation is unavailable for this source language.")
        val to = TranslateLanguage.fromLanguageTag(Locale.forLanguageTag(target).language) ?: throw BookException("Translation is unavailable for this narration language.")
        return TranslatorOptions.Builder().setSourceLanguage(from).setTargetLanguage(to).build()
    }

    suspend fun synthesize(
        paragraphs: List<String>,
        language: String,
        voiceName: String?,
        destination: File,
        utteranceRanges: List<List<IntRange>>? = null,
    ): NarrationTiming = ttsMutex.withLock {
        val tts = engine()
        val candidates = localVoices(tts, language)
        val voice = (if (voiceName == null) candidates.firstOrNull() else candidates.firstOrNull { it.name == voiceName })
            ?: throw BookException("No matching offline voice is installed. Install a voice in Android settings or choose another voice.")
        if (tts.setVoice(voice) != TextToSpeech.SUCCESS || tts.voice?.name != voice.name) {
            throw BookException("The selected offline voice is unavailable.")
        }
        val offsets = mutableListOf<Long>()
        val cues = mutableListOf<SpeechCue>()
        val segment = File.createTempFile("speech-", ".wav", destination.parentFile)
        try {
            WavPage(destination).use { wav ->
                for ((index, paragraph) in paragraphs.withIndex()) {
                    offsets += wav.durationMs
                    val limit = minOf(2_500, TextToSpeech.getMaxSpeechInputLength())
                    val sentences = utteranceRanges?.getOrNull(index) ?: sentenceRanges(paragraph, voice.locale)
                    for (sentence in sentences.ifEmpty { listOf(paragraph.indices) }) {
                        if (sentence.isEmpty()) continue
                        val sentenceText = paragraph.substring(sentence)
                        val sentenceStartMs = wav.durationMs
                        var previousEnd = sentence.first
                        for (chunk in BookText.chunks(sentenceText, voice.locale, limit)) {
                            if (chunk.isBlank()) continue
                            val id = UUID.randomUUID().toString()
                            val result = PendingSpeech()
                            pending[id] = result
                            try {
                                if (tts.synthesizeToFile(chunk, Bundle(), segment, id) != TextToSpeech.SUCCESS ||
                                    withTimeoutOrNull(45_000L) { result.finished.await() } != true
                                ) throw BookException("The offline voice couldn’t prepare audio. Try another installed voice.")
                                val startMs = wav.durationMs
                                val pcm = wav.append(segment)
                                val start = paragraph.indexOf(chunk, previousEnd)
                                if (start >= 0 && start + chunk.length <= sentence.last + 1) {
                                    cues += verifiedSpeechCues(chunk, voice.locale, index, start, startMs, pcm, result.markers())
                                        .filter { it.precision == TimingPrecision.WORD }
                                    previousEnd = start + chunk.length
                                }
                            } finally {
                                if (pending.remove(id) != null && !result.finished.isCompleted) tts.stop()
                            }
                        }
                        if (wav.durationMs > sentenceStartMs) cues += SpeechCue(
                            index, sentence.first, sentence.last + 1, sentenceStartMs, wav.durationMs, TimingPrecision.SENTENCE,
                        )
                    }
                }
                wav.finish()
            }
            validateAudio(destination)
            NarrationTiming(offsets, cues)
        } finally {
            segment.delete()
        }
    }

    private suspend fun engine(): TextToSpeech {
        engine?.let { return it }
        return withContext(Dispatchers.Main.immediate) {
            val ready = CompletableDeferred<Int>()
            val tts = TextToSpeech(context) { ready.complete(it) }
            try {
                if (withTimeoutOrNull(12_000L) { ready.await() } != TextToSpeech.SUCCESS) {
                    throw BookException("Android’s text-to-speech engine is unavailable.")
                }
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String) = Unit
                    override fun onRangeStart(utteranceId: String, start: Int, end: Int, frame: Int) {
                        pending[utteranceId]?.mark(EngineRange(start, end, frame))
                    }
                    override fun onDone(utteranceId: String) { pending[utteranceId]?.finished?.complete(true) }
                    @Deprecated("Engine compatibility")
                    override fun onError(utteranceId: String) { pending[utteranceId]?.finished?.complete(false) }
                    override fun onError(utteranceId: String, errorCode: Int) { pending[utteranceId]?.finished?.complete(false) }
                })
                engine = tts
                tts
            } finally {
                if (engine !== tts) tts.shutdown()
            }
        }
    }

    private fun localVoices(tts: TextToSpeech, language: String): List<Voice> {
        if (language.isBlank()) return emptyList()
        return tts.voices.orEmpty().filter {
            !it.isNetworkConnectionRequired && it.locale.language == Locale.forLanguageTag(language).language &&
                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()
        }.sortedWith(compareByDescending<Voice> { it.quality }.thenBy { it.locale.toLanguageTag() }.thenBy { it.name })
    }

    private fun validateAudio(file: File) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw BookException("The voice produced an unsupported audio file.")
            extractor.selectTrack(track)
            if (extractor.readSampleData(java.nio.ByteBuffer.allocate(64 * 1024), 0) <= 0) {
                throw BookException("The voice produced empty audio.")
            }
        } finally {
            extractor.release()
        }
    }

    private suspend fun <T> Task<T>.awaitResult(message: String): T = suspendCancellableCoroutine { continuation ->
        addOnCompleteListener { task ->
            if (task.isSuccessful) continuation.resume(task.result)
            else {
                val code = (task.exception as? com.google.mlkit.common.MlKitException)?.errorCode
                continuation.resumeWithException(BookException(if (code == null) message else "$message (ML Kit code $code)"))
            }
        }
    }
}

/** Android TTS emits PCM WAV. Join segments without re-encoding, and keep exact paragraph times. */
internal class WavPage(file: File) : AutoCloseable {
    private val output = RandomAccessFile(file, "rw")
    private var format: ByteArray? = null
    private var bytesPerSecond = 0L
    private var frames = 0L
    val durationMs: Long get() = if (bytesPerSecond > 0) frames * 1000 / bytesPerSecond else 0

    fun append(file: File): PcmSegment {
        RandomAccessFile(file, "r").use { input ->
            if (input.tag() != "RIFF") invalid()
            input.little32()
            if (input.tag() != "WAVE") invalid()
            while (input.filePointer + 8 <= input.length()) {
                val type = input.tag()
                val size = input.little32()
                val end = input.filePointer + size
                if (end > input.length()) invalid()
                when (type) {
                    "fmt " -> {
                        if (size != 16L) invalid()
                        val actual = ByteArray(size.toInt()).also(input::readFully)
                        val fmt = java.nio.ByteBuffer.wrap(actual).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        val pcm = fmt.getShort(0).toInt()
                        val block = fmt.getShort(12).toInt()
                        val rate = fmt.getInt(8).toLong()
                        if (pcm != 1 || block <= 0 || rate <= 0) invalid()
                        val expected = format
                        if (expected == null) {
                            format = actual
                            bytesPerSecond = rate
                            output.setLength(0)
                            output.writeBytes("RIFF")
                            output.writeInt(0)
                            output.writeBytes("WAVEfmt ")
                            output.writeLittle32(16)
                            output.write(actual)
                            output.writeBytes("data")
                            output.writeInt(0)
                        } else if (!expected.contentEquals(actual)) invalid()
                    }
                    "data" -> {
                        if (format == null || size <= 0 || frames + size > 64L * 1024 * 1024) invalid()
                        val buffer = ByteArray(32 * 1024)
                        var remaining = size
                        while (remaining > 0) {
                            val n = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                            if (n <= 0) invalid()
                            output.write(buffer, 0, n)
                            remaining -= n
                        }
                        val pcm = java.nio.ByteBuffer.wrap(requireNotNull(format)).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        val blockSize = pcm.getShort(12).toInt()
                        val sampleRate = pcm.getInt(4)
                        if (size % blockSize != 0L || sampleRate <= 0 || sampleRate.toLong() * blockSize != bytesPerSecond) invalid()
                        frames += size
                        return PcmSegment(sampleRate, size / blockSize)
                    }
                }
                input.seek(end + (size and 1L))
            }
            invalid()
        }
    }

    fun finish() {
        if (frames <= 0) invalid()
        if (frames and 1L != 0L) output.writeByte(0)
        output.seek(4)
        output.writeLittle32(output.length() - 8)
        output.seek(40)
        output.writeLittle32(frames)
    }

    override fun close() = output.close()

    private fun RandomAccessFile.tag() = ByteArray(4).also(::readFully).toString(Charsets.US_ASCII)
    private fun RandomAccessFile.little32() = Integer.reverseBytes(readInt()).toLong() and 0xffffffffL
    private fun RandomAccessFile.writeLittle32(value: Long) = writeInt(Integer.reverseBytes(value.toInt()))
    private fun invalid(): Nothing = throw BookException("The offline voice produced an unsupported audio format.")
}
