package com.aniket.melodify.app.data.audiobook

import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FullPageNarrationDeviceTest {
    @Test fun twoPdfPagesUseIndependentAudioClocksAndVerifiedPageGeometry() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(context.cacheDir, "narration-pages-" + java.util.UUID.randomUUID()).apply { mkdirs() }
        try {
            val labels = listOf("First sentence. Next sentence.", "Here begins the second page.")
            val pdf = File(dir, "two-pages.pdf")
            val doc = PdfDocument()
            try {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 13f }
                labels.forEachIndexed { index, label ->
                    val page = doc.startPage(PdfDocument.PageInfo.Builder(360, 480, index + 1).create())
                    page.canvas.drawText(label, 36f, if (index == 0) 122f else 300f, paint)
                    doc.finishPage(page)
                }
                pdf.outputStream().use(doc::writeTo)
            } finally {
                doc.close()
            }
            val book = Audiobook("test", "Two pages", "", "en", document = Uri.fromFile(pdf).toString(), pages = 2)
            val reader = PdfBooks(context)
            for (index in labels.indices) {
                val original = reader.page(book, index)
                assertEquals(listOf(labels[index]), original)
                val rendered = reader.readAlongPage(book, index, original)
                try {
                    val line = rendered.regions.single().single()
                    assertTrue(line.contains(.2f, if (index == 0) .25f else .62f))
                    assertTrue(!line.contains(.2f, if (index == 0) .62f else .25f))
                } finally {
                    rendered.bitmap.recycle()
                }

                val spoken = if (index == 0) "প্রথম বাক্য। দ্বিতীয় বাক্য।" else "দ্বিতীয় পাতা।"
                val firstCut = spoken.indexOf('।') + 1
                val ranges = if (index == 0) listOf(0 until firstCut, (firstCut + 1) until spoken.length)
                    else listOf(spoken.indices)
                val output = File(dir, "page-$index.wav")
                var sentence = 0
                val timing = preparePdfSentenceAudio(listOf(spoken), listOf(ranges), output) { _, segment ->
                    segment.writeBytes(pcm(if (sentence++ == 0) 800 else 1_600))
                }
                assertEquals(ranges.size, timing.cues.size)
                assertEquals(0L, timing.cues.first().fromMs)
                assertEquals(if (index == 0) 300L else 100L, timing.cues.last().untilMs)
                if (index == 0) assertEquals(timing.cues.first().untilMs, timing.cues.last().fromMs)
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(output.absolutePath)
                    val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong()
                    assertEquals(timing.cues.last().untilMs, duration)
                } finally {
                    retriever.release()
                }
            }
        } finally {
            dir.deleteRecursively()
        }
        Unit
    }

    private fun pcm(samples: Int): ByteArray = ByteBuffer.allocate(44 + samples * 2).apply {
        order(ByteOrder.LITTLE_ENDIAN)
        put("RIFF".toByteArray()); putInt(36 + samples * 2); put("WAVEfmt ".toByteArray())
        putInt(16); putShort(1); putShort(1); putInt(8_000); putInt(16_000)
        putShort(2); putShort(16); put("data".toByteArray()); putInt(samples * 2)
    }.array()
}
