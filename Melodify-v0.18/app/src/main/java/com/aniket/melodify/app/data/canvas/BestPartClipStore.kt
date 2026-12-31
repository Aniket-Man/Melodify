package com.aniket.melodify.app.data.canvas

import android.content.Context
import android.net.Uri
import android.media.MediaMetadataRetriever
import android.os.Looper
import android.os.Environment
import android.provider.DocumentsContract
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.effect.Presentation
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.ensureActive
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
    private val internalFolder = File(app.cacheDir, "best-part-loops-v1")
    private fun removableFolders(): List<File> = app.externalCacheDirs.filterNotNull()
        .filter { directory -> runCatching {
            Environment.isExternalStorageRemovable(directory) &&
                Environment.getExternalStorageState(directory) == Environment.MEDIA_MOUNTED
        }.getOrDefault(false) }
        .map { File(it, "best-part-loops-v1") }

    private fun availableFolders(): List<File> = listOf(internalFolder) + removableFolders()
    private fun targetFolder(trackKey: String): File =
        if (preferRemovable && trackKey.startsWith("mv-v"))
            removableFolders().firstOrNull { (it.isDirectory || it.mkdirs()) && it.canWrite() } ?: internalFolder
        else internalFolder

    suspend fun cached(trackKey: String): Uri? = cachedFirst(listOf(trackKey))?.second

    /** Read only published files; never queue behind a transcode, alignment or validation. */
    suspend fun cachedFirst(trackKeys: List<String>, protect: Boolean = false): Pair<String, Uri>? =
        withContext(Dispatchers.IO) {
            synchronized(filesGuard) {
                trackKeys.firstNotNullOfOrNull { key ->
                    load(key)?.let { file ->
                        if (protect) pinned = file
                        key to Uri.fromFile(file)
                    }
                }
            }
        }

    /** Global generated-video cache budget, with the playing file protected from speculative eviction. */
    suspend fun configureCacheLimit(cacheLimitMb: Int, keep: Uri? = null, removable: Boolean = false) =
        withContext(Dispatchers.IO) { synchronized(filesGuard) {
            cacheLimitBytes = (cacheLimitMb.takeIf { it in LoopVideoSettings.CACHE_LIMITS_MB } ?: 512) * 1024L * 1024L
            preferRemovable = removable
            pinned = keep?.takeIf { it.scheme == "file" }?.path?.let(::File)
                ?.takeIf { it.parentFile in availableFolders() }
            trim(null)
        } }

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
        preserveSourceCodec: Boolean = false,
        edit: List<DirectorSource>? = null,
        validateStaged: suspend (File) -> Boolean = { true },
        onPublished: (File) -> Unit = {},
    ): Uri? {
        val boundedDuration = durationMs.coerceIn(3_000, 20_000)
        val targetShortSide = maxQuality?.let { quality ->
            withContext(Dispatchers.IO) { downscaleTarget(source, quality) }
        }
        return io.withLock {
            val temp = withContext(Dispatchers.IO) {
                synchronized(filesGuard) {
                    val folder = targetFolder(trackKey)
                    if (!folder.isDirectory && !folder.mkdirs()) return@synchronized null
                    File(folder, "${digest(trackKey)}-${java.util.UUID.randomUUID()}.partial.mp4")
                }
            } ?: return@withLock null
            try {
                val ready = if (edit != null) LoopEditWorker.runEdit(app,edit,boundedDuration,destination=temp) != null
                else withTimeout(90_000) {
                    withContext(Dispatchers.Main.immediate) {
                        transcode(source, startMs, boundedDuration, temp, targetShortSide, preserveSourceCodec)
                    }
                }
                if (!ready) return@withLock null
                withContext(Dispatchers.IO) {
                    if (temp.length() !in 1L..MAX_CLIP_BYTES || !validateStaged(temp)) return@withContext null
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    synchronized(filesGuard) {
                        val marker = edit?.let { "merged${it.size}-" }.orEmpty()
                        val target = File(temp.parentFile, "${digest(trackKey)}-$marker${java.util.UUID.randomUUID()}.mp4")
                        if (!temp.renameTo(target)) return@synchronized null
                        target.setLastModified(System.currentTimeMillis())
                        onPublished(target)
                        trim(target)
                        Uri.fromFile(target)
                    }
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

    /** Render a private preview from the already cached, silent video only. */
    internal suspend fun previewStudio(original: File, shots: List<EditShot>): File? =
        withContext(Dispatchers.IO) {
            require(original.parentFile in availableFolders() && original.isFile)
            require(shots.size in 2..6 && shots.sumOf { it.length } in 3000L..20000L)
            val input = File.createTempFile("studio-", ".mp4",app.cacheDir)
            val output = File(internalFolder,"${java.util.UUID.randomUUID()}.partial.mp4")
            var done = false
            try {
                internalFolder.mkdirs()
                original.copyTo(input,overwrite=true)
                val parts = shots.map { DirectorSource(input,it.start,it.start,it.length,1f) }
                val duration = shots.sumOf { it.length }
                if (LoopEditWorker.runEdit(app,parts,duration,destination=output)==null ||
                    output.length() !in 1L..MAX_CLIP_BYTES) return@withContext null
                val reader = MediaMetadataRetriever()
                try {
                    reader.setDataSource(output.path)
                    val actual = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                        ?: return@withContext null
                    if (kotlin.math.abs(actual-duration)>250L ||
                        reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)=="yes") return@withContext null
                } finally { reader.release() }
                done = true
                output
            } finally {
                input.delete()
                if (!done) output.delete()
            }
        }

    internal suspend fun publishStudio(original: File, preview: File, shots: List<EditShot>): File =
        withContext(Dispatchers.IO) {
            val prefix = original.name.substringBefore('-')
            require(prefix.matches(Regex("[0-9a-f]{64}")) && original.parentFile in availableFolders())
            require(preview.parentFile == internalFolder && preview.name.endsWith(".partial.mp4"))
            val target = File(internalFolder,"$prefix-merged${shots.size}-${java.util.UUID.randomUUID()}.mp4")
            synchronized(filesGuard) {
                check(original.exists() && preview.isFile)
                check(preview.renameTo(target))
                target.setLastModified(System.currentTimeMillis())
                runCatching {
                    File(target.path+".studio").writeText("Custom edit · previous loop times\n"+
                        shots.joinToString("\n") { "${it.start}|${it.length}" })
                }
                trim(target)
                target
            }
        }

    private fun matchingClips(trackKey: String): List<File> {
        val prefix = "${digest(trackKey)}-"
        return availableFolders().flatMap { folder -> folder.listFiles { f ->
            f.isFile && f.name.startsWith(prefix) && f.name.endsWith(".mp4") &&
                !f.name.endsWith(".partial.mp4") && f.length() in 1L..MAX_CLIP_BYTES
        }.orEmpty().toList() }
    }

    private fun load(trackKey: String): File? = matchingClips(trackKey)
        .maxByOrNull { it.lastModified() }?.also { touchLoopAccess(it) }

    /** Called only after final resolution validation and framing publication. */
    suspend fun confirmGenerated(trackKey: String, keep: File) =
        withContext(Dispatchers.IO) { synchronized(filesGuard) {
            if (trackKey.startsWith("mv-v") && keep in matchingClips(trackKey)) {
                matchingClips(trackKey).filter { it != keep && it != pinned }.forEach { deleteGeneratedLoopFile(it) }
            }
        } }

    private fun trim(keep: File?) = trimGeneratedLoopFiles(availableFolders(), cacheLimitBytes, setOfNotNull(keep, pinned))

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

    internal suspend fun renderEdit(sources: List<DirectorSource>, temp: File): Boolean {
        require(sources.size in 2..6)
        val items = sources.map { s ->
            val media = MediaItem.Builder().setUri(Uri.fromFile(s.file))
                .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(s.offset).setEndPositionMs(s.offset+s.length).build()).build()
            EditedMediaItem.Builder(media).setRemoveAudio(true).build()
        }
        val sequence = EditedMediaItemSequence.Builder(items).build()
        return export(temp,false) { it.start(Composition.Builder(sequence).build(),temp.absolutePath) }
    }

    private suspend fun transcode(source: Uri, startMs: Long, length: Long, temp: File, targetShortSide: Int?, preserveSourceCodec: Boolean): Boolean =
        export(temp,preserveSourceCodec && targetShortSide == null) { transformer ->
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
            transformer.start(edited,temp.absolutePath)
        }

    private suspend fun export(temp: File, preserve: Boolean, start: (Transformer) -> Unit): Boolean =
        suspendCancellableCoroutine { continuation ->
            require(!temp.exists())
            val transformer = Transformer.Builder(app)
                .apply { if (!preserve) setVideoMimeType(MimeTypes.VIDEO_H264) }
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
            if (continuation.isActive) start(transformer)
        }

    private companion object {
        val io = Mutex()
        val filesGuard = Any()
        const val MAX_START_MS = 8 * 60 * 60 * 1000L
        const val MAX_CLIP_BYTES = 64 * 1024 * 1024L
        private var cacheLimitBytes = 512 * 1024 * 1024L
        private var preferRemovable = false
        private var pinned: File? = null

        fun digest(key: String): String =
            MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}

/** Oldest generated clip first; an active player and a new export must remain readable. */
internal fun trimGeneratedLoopFiles(folder: File, byteLimit: Long, protected: Set<File>) =
    trimGeneratedLoopFiles(listOf(folder), byteLimit, protected)

/** Access is separate from the immutable content timestamp used by framing sidecars. */
internal fun touchLoopAccess(file: File, now: Long = System.currentTimeMillis()) {
    runCatching {
        val marker = File(file.path + ".access")
        if (!marker.exists()) marker.createNewFile()
        marker.setLastModified(now)
    }
}

private fun loopLastAccess(file: File): Long =
    maxOf(file.lastModified(), File(file.path + ".access").lastModified())

private fun deleteGeneratedLoopFile(file: File): Boolean {
    if (!file.delete()) return false
    File(file.path + ".access").delete()
    File(file.path + ".studio").delete()
    file.parentFile?.listFiles { f -> f.name.startsWith(file.name + ".frame-v") }?.forEach { it.delete() }
    return true
}

internal fun trimGeneratedLoopFiles(folders: List<File>, byteLimit: Long, protected: Set<File>) {
    val files = folders.distinct().flatMap { folder -> folder.listFiles { file ->
        file.isFile && file.name.endsWith(".mp4") && !file.name.endsWith(".partial.mp4")
    }.orEmpty().toList() }.sortedBy(::loopLastAccess)
    var bytes = files.sumOf { it.length() }
    for (file in files) {
        if (bytes <= byteLimit) break
        val len = file.length()
        if (file !in protected && deleteGeneratedLoopFile(file)) {
            bytes -= len
        }
    }
}
