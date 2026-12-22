package com.aniket.melodify.app.data.canvas

import java.security.MessageDigest
import java.nio.ByteBuffer

/** Exact pixels, dimensions and model mode only; no approximate skipping or cross-song cache. */
internal fun loopFrameEvidenceKey(pixels: IntArray, width: Int, height: Int, pose: Boolean): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteBuffer.allocate(4096)
    for (p in pixels) {
        if (buffer.remaining() < 4) {
            digest.update(buffer.array(),0,buffer.position())
            buffer.clear()
        }
        buffer.putInt(p)
    }
    digest.update(buffer.array(),0,buffer.position())
    return "$width:$height:$pose:" + digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
}

internal class LoopEvidenceMemo<T: Any>(private val limit: Int) {
    private val values = LinkedHashMap<String,T>(16,.75f,true)
    init { require(limit > 0) }
    fun getOrCompute(key: String, compute: () -> T): T {
        values[key]?.let { return it }
        val value = compute()
        values[key] = value
        if (values.size > limit) values.remove(values.entries.first().key)
        return value
    }
    fun clear() = values.clear()
}

/** Byte-exact cache local to one preview stream. Never extends the logical download budget. */
internal class LoopPreviewRangeCache(private val limit: Int = 4*1024*1024) {
    private val spans = LinkedHashMap<Long, ByteArray>(16,.75f,true)
    private var bytes = 0L
    init { require(limit > 0) }
    fun copyPrefix(start: Long, output: ByteArray, offset: Int): Int {
        val key = spans.entries.firstOrNull { start >= it.key && start-it.key < it.value.size }?.key ?: return 0
        val data = spans.getValue(key)
        val from = (start-key).toInt()
        val count = minOf(data.size-from, output.size-offset)
        data.copyInto(output,offset,from,from+count)
        return count
    }
    fun nextStart(after: Long): Long? = spans.keys.filter { it > after }.minOrNull()
    fun put(start: Long, data: ByteArray) {
        if (data.isEmpty() || data.size > limit) return
        spans.remove(start)?.let { bytes -= it.size }
        spans[start] = data
        bytes += data.size
        while (bytes > limit) {
            val key = spans.entries.first().key
            bytes -= checkNotNull(spans.remove(key)).size
        }
    }
}
