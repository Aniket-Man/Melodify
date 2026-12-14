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
    private val pending = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private var engine: TextToSpeech? = null

    suspend fun voices(language: String): List<Voice> = ttsMutex.withLock { localVoices(engine(), language) }

    suspend fun translate(paragraphs: List<String>, source: String, target: String): List<String> {
        if (source == target) return paragraphs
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
        if (source == target) return
        val translator = Translation.getClient(translationOptions(source, target))
        try {
            val conditions = DownloadConditions.Builder().apply { if (wifiOnly) requireWifi() }.build()
            translator.downloadModelIfNeeded(conditions).awaitResult("The language packs couldn’t download. Check your connection and try again.")
        } finally {
            translator.close()
        }
    }

    suspend fun modelsReady(source: String, target: String): Boolean {
        if (source == target) return true
        val from = TranslateLanguage.fromLanguageTag(Locale.forLanguageTag(source).language) ?: return false
        val to = TranslateLanguage.fromLanguageTag(Locale.forLanguageTag(target).language) ?: return false
        val list = com.google.mlkit.common.model.RemoteModelManager.getInstance()
            .getDownloadedModels(com.google.mlkit.nl.translate.TranslateRemoteModel::class.java)
            .awaitResult("Couldn’t check the translation packs.")
        val available = list.map { it.language }.toSet() + TranslateLanguage.ENGLISH
        return from in available && to in available
    }

    private fun translationOptions(source: String, target: String): TranslatorOptions {
        val features = context.packageManager
        if (listOf(
                android.content.pm.PackageManager.FEATURE_LEANBACK,
                android.content.pm.PackageManager.FEATURE_TELEVISION,
                android.content.pm.PackageManager.FEATURE_AUTOMOTIVE,
                android.content.pm.PackageManager.FEATURE_WATCH,
                android.content.pm.PackageManager.FEATURE_EMBEDDED,
            ).any(features::hasSystemFeature)
        ) throw BookException("On-device translation is available on phones and tablets. Choose Original on this device.")
        val from = TranslateLanguage.fromLanguageTag(Locale.forLanguageTag(source).language) ?: throw BookException("Translation is unavailable for this source language.")
        val to = TranslateLanguage.fromLanguageTag(Locale.forLanguageTag(target).language) ?: throw BookException("Translation is unavailable for this narration language.")
        return TranslatorOptions.Builder().setSourceLanguage(from).setTargetLanguage(to).build()
    }

    suspend fun synthesize(
        paragraphs: List<String>,
        language: String,
        voiceName: String?,
        destination: File,
    ): List<Long> = ttsMutex.withLock {
        val tts = engine()
        val candidates = localVoices(tts, language)
        val voice = (if (voiceName == null) candidates.firstOrNull() else candidates.firstOrNull { it.name == voiceName })
            ?: throw BookException("No matching offline voice is installed. Install a voice in Android settings or choose another voice.")
        if (tts.setVoice(voice) != TextToSpeech.SUCCESS || tts.voice?.name != voice.name) {
            throw BookException("The selected offline voice is unavailable.")
        }
        val offsets = mutableListOf<Long>()
        val segment = File.createTempFile("speech-", ".wav", destination.parentFile)
        try {
            WavPage(destination).use { wav ->
                for (paragraph in paragraphs) {
                    offsets += wav.durationMs
                    val limit = minOf(2_500, TextToSpeech.getMaxSpeechInputLength())
                    for (chunk in BookText.chunks(paragraph, voice.locale, limit)) {
                        val id = UUID.randomUUID().toString()
                        val result = CompletableDeferred<Boolean>()
                        pending[id] = result
                        try {
                            if (tts.synthesizeToFile(chunk, Bundle(), segment, id) != TextToSpeech.SUCCESS ||
                                withTimeoutOrNull(45_000L) { result.await() } != true
                            ) throw BookException("The offline voice couldn’t prepare audio. Try another installed voice.")
                            wav.append(segment)
                        } finally {
                            if (pending.remove(id) != null && !result.isCompleted) tts.stop()
                        }
                    }
                }
                wav.finish()
            }
            validateAudio(destination)
            offsets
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
                    override fun onDone(utteranceId: String) { pending[utteranceId]?.complete(true) }
                    @Deprecated("Engine compatibility")
                    override fun onError(utteranceId: String) { pending[utteranceId]?.complete(false) }
                    override fun onError(utteranceId: String, errorCode: Int) { pending[utteranceId]?.complete(false) }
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
            else continuation.resumeWithException(BookException(message))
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

    fun append(file: File) {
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
                        frames += size
                        return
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
