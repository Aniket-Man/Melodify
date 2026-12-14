package com.aniket.melodify.app.data.audiobook

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WavPageTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun joiningKeepsSampleDurationAndWritesRiffAndDataSizes() {
        val segment = temporary.newFile("segment.wav").apply { writeBytes(pcm(8_000, 1_600)) }
        val joined = temporary.newFile("page.wav")
        WavPage(joined).use { page ->
            page.append(segment)
            assertEquals(100L, page.durationMs)
            page.append(segment)
            assertEquals(200L, page.durationMs)
            page.finish()
        }
        val data = ByteBuffer.wrap(joined.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(3_236, data.getInt(4))
        assertEquals(3_200, data.getInt(40))
    }

    @Test fun rejectsAudioWhenTheVoiceChangesFormatMidPage() {
        val first = temporary.newFile("one.wav").apply { writeBytes(pcm(8_000, 1_600)) }
        val second = temporary.newFile("two.wav").apply { writeBytes(pcm(16_000, 1_600)) }
        WavPage(temporary.newFile("mixed.wav")).use { page ->
            page.append(first)
            assertThrows(BookException::class.java) { page.append(second) }
        }
    }

    private fun pcm(rate: Int, length: Int): ByteArray = ByteBuffer.allocate(44 + length).apply {
        order(ByteOrder.LITTLE_ENDIAN)
        put("RIFF".toByteArray()); putInt(36 + length); put("WAVEfmt ".toByteArray())
        putInt(16); putShort(1); putShort(1); putInt(rate); putInt(rate * 2)
        putShort(2); putShort(16); put("data".toByteArray()); putInt(length)
    }.array()
}
