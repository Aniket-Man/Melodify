package com.aniket.melodify.app.data.canvas

import android.content.Context
import android.net.Uri
import android.media.MediaMetadataRetriever
import android.os.Looper
import android.provider.DocumentsContract
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.effect.Presentation
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume

/** Loops originate from user-picked videos or clips built by the official-MV loop fetcher. */
@OptIn(UnstableApi::class)
internal class BestPartClipStore(context: Context) {
    private val app = context.applicationContext
    private val folder = File(app.cacheDir, "best-part-loops-v1")

    suspend fun cached(trackKey: String): Uri? = io.withLock {
        withContext(Dispatchers.IO) {
            load(trackKey)?.let { Uri.fromFile(it) }
        }
    }

    suspend fun align(source: Uri, reference: Uri, referenceStartMs: Long): Long? =
        io.withLock {
            try {
                withTimeout(15_000) {
                    withContext(Dispatchers.IO) { BestPartClipAlign.align(app, source, reference, referenceStartMs) }
                }
            } catch (_: TimeoutCancellationException) { null }
        }

    suspend fun prepare(
        trackKey: String,
        source: Uri,
        startMs: Long,
        durationMs: Long = 10_000,
        quality: Int = 720,
    ): Uri? {
        if (trackKey.isBlank() || startMs !in 0L..MAX_START_MS ||
            source.scheme != "content" || !DocumentsContract.isDocumentUri(app, source)
        ) return null
        return prepareAuthorized(trackKey, source, startMs, durationMs, quality)
    }

    @androidx.annotation.VisibleForTesting
    internal suspend fun prepareAuthorized(
        trackKey: String, source: Uri, startMs: Long, durationMs: Long,
        maxQuality: Int? = null,
    ): Uri? {
        val boundedDuration = durationMs.coerceIn(3_000, 20_000)
        val targetShortSide = maxQuality?.let { quality ->
            withContext(Dispatchers.IO) { downscaleTarget(source, quality) }
        }
        return io.withLock {
            val temp = withContext(Dispatchers.IO) {
                if (!folder.isDirectory && !folder.mkdirs()) return@withContext null
                File(folder, "${digest(trackKey)}-${java.util.UUID.randomUUID()}.partial.mp4")
            } ?: return@withLock null
            try {
                val ready = withTimeout(90_000) {
                    withContext(Dispatchers.Main.immediate) {
                        transcode(source, startMs, boundedDuration, temp, targetShortSide)
                    }
                }
                if (!ready) return@withLock null
                withContext(Dispatchers.IO) {
                    if (temp.length() !in 1L..MAX_CLIP_BYTES) return@withContext null
                    val target = File(folder, "${digest(trackKey)}-${java.util.UUID.randomUUID()}.mp4")
                    if (!temp.renameTo(target)) return@withContext null
                    target.setLastModified(System.currentTimeMillis())
                    trim(target)
                    Uri.fromFile(target)
                }
            } catch (_: TimeoutCancellationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: SecurityException) {
                null
            } finally {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { temp.delete() }
            }
        }
    }

    private fun load(trackKey: String): File? = folder.listFiles { f ->
        f.name.startsWith("${digest(trackKey)}-") && f.name.endsWith(".mp4") && !f.name.endsWith(".partial.mp4") && f.length() in 1L..MAX_CLIP_BYTES
    }?.maxByOrNull { it.lastModified() }?.also { it.setLastModified(System.currentTimeMillis()) }

    private fun trim(keep: File) {
        val files = folder.listFiles { file -> file.isFile && file.name.endsWith(".mp4") && !file.name.endsWith(".partial.mp4") }
            .orEmpty().sortedBy { it.lastModified() }
        var bytes = files.sumOf { it.length() }
        for (file in files) {
            if (bytes <= MAX_CACHE_BYTES) break
            val len = file.length()
            if (file != keep && file.delete()) {
                bytes -= len
                folder.listFiles { f -> f.name.startsWith(file.name + ".frame-v") }?.forEach { it.delete() }
            }
        }
    }

    private fun downscaleTarget(source: Uri, maxQuality: Int): Int? {
        val cap = maxQuality.takeIf { it in LoopVideoSettings.QUALITIES } ?: 720
        val reader = MediaMetadataRetriever()
        return try {
            reader.setDataSource(app, source)
            val w = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return null
            val h = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return null
            val short = minOf(w, h)
            val long = maxOf(w, h)
            if (short <= 0 || long <= 0) return null
            val target = minOf(cap, (short.toLong() * (cap * 16 / 9) / long).toInt())
            target.takeIf { it < short }?.let { (it / 2 * 2).coerceAtLeast(2) }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { reader.release() }
        }
    }

    private suspend fun transcode(source: Uri, startMs: Long, length: Long, temp: File, targetShortSide: Int?): Boolean =
        suspendCancellableCoroutine { continuation ->
            val item = MediaItem.Builder()
                .setUri(source)
                .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(startMs)
                    .setEndPositionMs(startMs + length)
                    .build())
                .build()
            val edited = EditedMediaItem.Builder(item).setRemoveAudio(true).apply {
                if (targetShortSide != null) {
                    setEffects(Effects(emptyList(), listOf(Presentation.createForShortSide(targetShortSide))))
                }
            }.build()
            val transformer = Transformer.Builder(app)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        if (continuation.isActive) continuation.resume(true)
                    }
                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        if (continuation.isActive) continuation.resume(false)
                    }
                })
                .build()
            continuation.invokeOnCancellation {
                if (Looper.myLooper() == Looper.getMainLooper()) transformer.cancel()
                else android.os.Handler(Looper.getMainLooper()).post { transformer.cancel() }
            }
            if (continuation.isActive) transformer.start(edited, temp.absolutePath)
        }

    private companion object {
        val io = Mutex()
        const val MAX_START_MS = 8 * 60 * 60 * 1000L
        const val MAX_CLIP_BYTES = 64 * 1024 * 1024L
        const val MAX_CACHE_BYTES = 160 * 1024 * 1024L

        fun digest(key: String): String =
            MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
