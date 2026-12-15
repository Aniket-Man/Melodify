package com.aniket.melodify.app.data.audiobook

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PdfImportTest {
    @Test fun streamedCopyReportsRealBytesAndHashesTheRetainedContent() = runBlocking {
        val input = ByteArray(600_000) { it.toByte() }
        val output = ByteArrayOutputStream()
        val progress = mutableListOf<PdfCopyProgress>()
        val fingerprint = copyPdf(input.inputStream(), output, null, { 100_000_000 }, progress::add)
        assertArrayEquals(input, output.toByteArray())
        assertEquals(MessageDigest.getInstance("SHA-256").digest(input).joinToString("") { "%02x".format(it) }, fingerprint)
        assertEquals(PdfCopyProgress(0, null), progress.first())
        assertEquals(PdfCopyProgress(input.size.toLong(), null), progress.last())
    }

    @Test fun copyFailsSafelyForLowDiskShortInputOrCancellation() {
        assertThrows(BookException::class.java) {
            runBlocking { copyPdf(byteArrayOf(1).inputStream(), ByteArrayOutputStream(), 2, { 100_000_000 }) {} }
        }
        assertThrows(BookException::class.java) {
            runBlocking { copyPdf(byteArrayOf(1).inputStream(), ByteArrayOutputStream(), null, { 10 }) {} }
        }
        assertThrows(CancellationException::class.java) {
            runBlocking { copyPdf(byteArrayOf(1).inputStream(), ByteArrayOutputStream(), null, { 100_000_000 }) {
                throw CancellationException()
            } }
        }
    }
}
