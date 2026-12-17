package com.aniket.melodify.app.data.canvas

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sqrt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Match short audio landmarks, not absolute track times. PCM stays in-memory. */
internal object BestPartClipAlign {
    private const val FRAME_MS = 120L
    private const val HOP_MS = 30L
    private const val EXCLUSION_HOPS = 10
    private const val QUERY_MS = 7_200L
    private const val SEARCH_MS = 42_000L
    private val bands = doubleArrayOf(110.0, 165.0, 247.0, 370.0, 554.0, 831.0, 1245.0, 1867.0)

    suspend fun align(context: Context, source: Uri, reference: Uri, referenceStartMs: Long, report: (String) -> Unit = {}): Long? {
        if (referenceStartMs !in 0L..28_800_000L ||
            source.scheme != "content" || reference.scheme != "content") return null
        val from = (referenceStartMs - SEARCH_MS).coerceAtLeast(0)
        val offset = referenceStartMs - from
        val query = decode(context, reference, referenceStartMs, QUERY_MS)
        val candidate = decode(context, source, from, offset + SEARCH_MS + QUERY_MS)
        android.util.Log.d("BestPartClipAlign", "decoded windows query=${query.size} candidate=${candidate.size}")
        report("query size=${query.size}, candidate size=${candidate.size}")
        return match(query, candidate, report)?.let { from + it * HOP_MS }
    }

    /** Unit feature vectors, no match for ambiguous/repeated sections or insufficient evidence. */
    internal fun match(query: List<DoubleArray>, candidate: List<DoubleArray>, report: (String) -> Unit = {}): Int? {
        if (query.size < 40 || candidate.size < query.size) return null
        val scored = (0..candidate.size - query.size).map { start ->
            var sum = 0.0
            var count = 0
            for (i in query.indices) {
                val q = query[i]
                val v = candidate[start + i]
                if (q.all { it == 0.0 } || v.all { it == 0.0 }) continue
                sum += q.indices.sumOf { q[it] * v[it] }
                count++
            }
            start to if (count >= query.size * 0.75) sum / count else -1.0
        }
        val top = scored.maxByOrNull { it.second } ?: return null
        val alternate = scored.filter { kotlin.math.abs(it.first - top.first) > EXCLUSION_HOPS }.maxOfOrNull { it.second } ?: -1.0
        report("score=${top.second} at ${top.first}, alternate=$alternate")
        return top.first.takeIf { top.second >= 0.91 && top.second - alternate >= 0.04 }
    }

    private suspend fun decode(context: Context, uri: Uri, startMs: Long, lengthMs: Long): List<DoubleArray> {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, emptyMap())
            val track = (0 until extractor.trackCount).firstOrNull { i ->
                extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return emptyList()
            val inputFormat = extractor.getTrackFormat(track)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: return emptyList()
            extractor.selectTrack(track)
            val startUs = startMs * 1000
            val endUs = (startMs + lengthMs) * 1000
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            if (mime == MediaFormat.MIMETYPE_AUDIO_RAW) {
                return rawPcm(extractor, inputFormat, startUs, endUs)
            }
            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()
            val info = MediaCodec.BufferInfo()
            var inputEnd = false
            var done = false
            var idle = 0
            var stride = 1
            var rate = 0
            var channels = 0
            var samples = FloatArray(1)
            var fill = 0
            var point = 0
            val result = ArrayList<DoubleArray>()
            while (!done && idle < 150) {
                currentCoroutineContext().ensureActive()
                idle++
                if (!inputEnd) {
                    val index = decoder.dequeueInputBuffer(2_000)
                    if (index >= 0) {
                        val buffer = decoder.getInputBuffer(index) ?: return emptyList()
                        buffer.clear()
                        val pts = extractor.sampleTime
                        val size = if (pts < 0 || pts > endUs + 100_000) -1 else extractor.readSampleData(buffer, 0)
                        inputEnd = size < 0
                        if (inputEnd) decoder.queueInputBuffer(index, 0, 0, endUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        else {
                            decoder.queueInputBuffer(index, 0, size, pts, 0)
                            extractor.advance()
                        }
                        idle = 0
                    }
                }
                val output = decoder.dequeueOutputBuffer(info, 2_000)
                if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val format = decoder.outputFormat
                    if (format.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        format.getInteger(MediaFormat.KEY_PCM_ENCODING) != AudioFormat.ENCODING_PCM_16BIT
                    ) return emptyList()
                    rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    if (rate !in 8_000..192_000 || channels !in 1..8) return emptyList()
                    stride = (rate / 8_000).coerceAtLeast(1)
                    samples = FloatArray((rate * FRAME_MS / (1000 * stride)).toInt().coerceAtLeast(1))
                    idle = 0
                }
                if (output < 0) continue
                try {
                    val pcm = decoder.getOutputBuffer(output)
                    if (pcm != null && info.size > 0 && rate > 0) {
                        pcm.position(info.offset)
                        pcm.limit(info.offset + info.size)
                        pcm.order(ByteOrder.LITTLE_ENDIAN)
                        var sampleIndex = 0
                        while (pcm.remaining() >= channels * 2) {
                            val us = info.presentationTimeUs + sampleIndex++ * 1_000_000L / rate
                            var mono = 0
                            repeat(channels) { mono += pcm.getShort().toInt() }
                            if (us < startUs) continue
                            if (us >= endUs) { done = true; break }
                            if (point++ % stride != 0) continue
                            samples[fill++] = (mono / channels) / 32768f
                            if (fill == samples.size) {
                                result.add(features(samples, rate.toDouble() / stride))
                                fill = carryWindow(samples)
                            }
                        }
                    }
                } finally { decoder.releaseOutputBuffer(output, false) }
                done = done || info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                idle = 0
            }
            return result
        } catch (_: IllegalArgumentException) { return emptyList() }
        catch (_: IllegalStateException) { return emptyList() }
        catch (_: java.io.IOException) { return emptyList() }
        catch (_: SecurityException) { return emptyList() }
        finally {
            try { codec?.release() } finally { extractor.release() }
        }
    }

    private suspend fun rawPcm(extractor: MediaExtractor, format: MediaFormat, startUs: Long, endUs: Long): List<DoubleArray> {
        val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        if (rate !in 8_000..192_000 || channels !in 1..8) return emptyList()
        if (format.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
            format.getInteger(MediaFormat.KEY_PCM_ENCODING) != AudioFormat.ENCODING_PCM_16BIT) return emptyList()
        val stride = (rate / 8_000).coerceAtLeast(1)
        val samples = FloatArray((rate * FRAME_MS / (1000 * stride)).toInt())
        val pcm = java.nio.ByteBuffer.allocateDirect(256 * 1024).order(ByteOrder.LITTLE_ENDIAN)
        val output = ArrayList<DoubleArray>()
        var counter = 0
        var fill = 0
        while (extractor.sampleTime in 0L until endUs) {
            currentCoroutineContext().ensureActive()
            val pts = extractor.sampleTime
            pcm.clear()
            val bytes = extractor.readSampleData(pcm, 0)
            if (bytes <= 0 || bytes > pcm.capacity()) break
            pcm.position(0)
            pcm.limit(bytes)
            var index = 0
            while (pcm.remaining() >= channels * 2) {
                val us = pts + (index++).toLong() * 1_000_000L / rate
                var mono = 0
                repeat(channels) { mono += pcm.getShort().toInt() }
                if (us < startUs) continue
                if (us >= endUs) break
                if (counter++ % stride != 0) continue
                samples[fill++] = (mono / channels) / 32768f
                if (fill == samples.size) {
                    output.add(features(samples, rate.toDouble() / stride))
                    fill = carryWindow(samples)
                }
            }
            if (!extractor.advance()) break
        }
        return output
    }

    private fun carryWindow(samples: FloatArray): Int {
        val hop = (samples.size * HOP_MS / FRAME_MS).toInt().coerceAtLeast(1)
        samples.copyInto(samples, destinationOffset = 0, startIndex = hop)
        return samples.size - hop
    }

    private fun features(pcm: FloatArray, rate: Double): DoubleArray {
        val energy = pcm.sumOf { it.toDouble() * it }
        if (energy / pcm.size < 0.000003) return DoubleArray(bands.size)
        val out = DoubleArray(bands.size) { index ->
            val k = 2 * cos(2 * PI * bands[index] / rate)
            var a = 0.0
            var b = 0.0
            for (s in pcm) {
                val next = s + k * a - b
                b = a
                a = next
            }
            ln(1 + (a * a + b * b - k * a * b).coerceAtLeast(0.0))
        }
        val mean = out.average()
        for (i in out.indices) out[i] -= mean
        val norm = sqrt(out.sumOf { it * it })
        if (norm > 0.001) for (i in out.indices) out[i] /= norm
        return out
    }
}
