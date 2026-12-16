package com.aniket.melodify.app.data.audiobook

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Installs only files from the app-bundled manifest, never a server-supplied file list. */
internal class PdfModelInstallStore(private val root: File) {
    data class Asset(val path: String, val bytes: Long, val digest: String) {
        init {
            require(path.matches(Regex("(onnx/)?[A-Za-z0-9][A-Za-z0-9._-]{0,100}")) || path in setOf("vendor/espeak/espeak-ng.js", "vendor/espeak/espeak-ng.data"))
            require(bytes in 1..800_000_000 && digest.matches(Regex("[0-9a-f]{40}|[0-9a-f]{64}")))
        }
    }

    data class Spec(val id: String, val revision: String, val repo: String, val assets: List<Asset>, val space: Boolean = false) {
        init {
            require(id.matches(Regex("[a-z0-9-]{1,40}")))
            require(revision.matches(Regex("[0-9a-f]{40}")))
            require(repo.matches(Regex("[A-Za-z0-9._-]+/[A-Za-z0-9._-]+")))
            require(assets.isNotEmpty() && assets.map { it.path.removeSuffix(".gz") }.distinct().size == assets.size)
            require(assets.sumOf { it.bytes } <= 800_000_000)
        }
        val key: String get() = "$id-$revision"
        fun uri(asset: Asset): String = "https://huggingface.co/${if (space) "spaces/" else ""}$repo/resolve/$revision/${asset.path}"
    }

    private val lock = Mutex()

    fun ready(spec: Spec): File? {
        val ready = File(root, spec.key)
        return ready.takeIf { File(it, ".ready").isFile && spec.assets.all { a ->
            val installed = File(it, a.path.removeSuffix(".gz"))
            installed.isFile && if (a.path.endsWith(".gz")) installed.length() > 0 else installed.length() == a.bytes
        } }
    }

    suspend fun install(
        spec: Spec,
        permitted: () -> Boolean,
        open: suspend (String) -> InputStream,
        progress: (completeBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): File = withContext(Dispatchers.IO) {
        lock.withLock {
            val total = spec.assets.sumOf { it.bytes }
            ready(spec)?.let { progress(total,total); return@withLock it }
            val target = File(root, spec.key)
            val work = File(root, ".${spec.key}.work")
            val payload = File(work, "payload")
            payload.mkdirs()
            if (!payload.isDirectory) throw IOException("Cannot create model storage")
            var completed = 0L
            for (asset in spec.assets) {
                currentCoroutineContext().ensureActive()
                val packed = File(work, "downloads/${asset.path}")
                if (!matches(packed, asset)) {
                    if (!permitted()) throw IOException("The selected connection does not allow model downloads")
                    packed.parentFile?.mkdirs()
                    if (work.usableSpace < asset.bytes + 64L * 1024 * 1024) {
                        throw IOException("Not enough storage for the language model")
                    }
                    val part = File(packed.parentFile, packed.name + ".part")
                    try {
                        open(spec.uri(asset)).use { input ->
                            part.outputStream().buffered().use { output ->
                                val buffer = ByteArray(64 * 1024)
                                var written = 0L
                                do {
                                    currentCoroutineContext().ensureActive()
                                    if (!permitted()) throw IOException("Model download paused by the connection setting")
                                    val size = input.read(buffer)
                                    if (size < 0) break
                                    written += size
                                    if (written > asset.bytes) throw IOException("Model file exceeds its expected size")
                                    output.write(buffer, 0, size)
                                    progress(completed + written, total)
                                } while (true)
                            }
                        }
                        if (!matches(part, asset)) throw IOException("Model checksum mismatch for ${asset.path}")
                        Files.move(part.toPath(), packed.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    } finally {
                        part.delete()
                    }
                }
                val unpacked = File(payload, asset.path.removeSuffix(".gz"))
                unpacked.parentFile?.mkdirs()
                if (asset.path.endsWith(".gz")) {
                    if (work.usableSpace < 128L * 1024 * 1024) throw IOException("Not enough space to unpack the voice model")
                    GZIPInputStream(packed.inputStream()).use { input ->
                        unpacked.outputStream().buffered().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var bytes = 0L
                            do {
                                currentCoroutineContext().ensureActive()
                                val size = input.read(buffer)
                                if (size < 0) break
                                bytes += size
                                if (bytes > 128L * 1024 * 1024) throw IOException("Voice model exceeds the unpack limit")
                                output.write(buffer, 0, size)
                            } while (true)
                            if (bytes == 0L) throw IOException("Empty voice model")
                        }
                    }
                } else {
                    unpacked.delete()
                    try {
                        Files.createLink(unpacked.toPath(), packed.toPath())
                    } catch (_: IOException) {
                        if (work.usableSpace < asset.bytes + 64L * 1024 * 1024) throw IOException("Not enough space to install the model")
                        Files.copy(packed.toPath(), unpacked.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    } catch (_: UnsupportedOperationException) {
                        if (work.usableSpace < asset.bytes + 64L * 1024 * 1024) throw IOException("Not enough space to install the model")
                        Files.copy(packed.toPath(), unpacked.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    }
                }
                completed += asset.bytes
                progress(completed,total)
            }
            currentCoroutineContext().ensureActive()
            File(payload, ".ready").writeText(spec.revision)
            if (target.exists() && !target.deleteRecursively()) throw IOException("Cannot replace incomplete model")
            Files.move(payload.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            work.deleteRecursively()
            target
        }
    }

    private suspend fun matches(file: File, asset: Asset): Boolean {
        if (!file.isFile || file.length() != asset.bytes) return false
        val gitBlob = asset.digest.length == 40
        val hash = MessageDigest.getInstance(if (gitBlob) "SHA-1" else "SHA-256")
        if (gitBlob) hash.update("blob ${asset.bytes}\u0000".toByteArray(Charsets.UTF_8))
        file.inputStream().buffered().use { src ->
            val buffer = ByteArray(128 * 1024)
            do {
                currentCoroutineContext().ensureActive()
                val n = src.read(buffer)
                if (n < 0) break
                hash.update(buffer,0,n)
            } while (true)
        }
        return hash.digest().joinToString("") { "%02x".format(it) } == asset.digest
    }
}
