package com.aniket.melodify.app.data.audiobook

import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PdfModelInstallStoreTest {
    @get:Rule val disk=TemporaryFolder()
    private val bytes="verified-model".toByteArray()
    private val digest=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private val spec=PdfModelInstallStore.Spec("test","a".repeat(40),"Org/Model",
        listOf(PdfModelInstallStore.Asset("weights.onnx",bytes.size.toLong(),digest)))

    @Test fun installsVerifiedBytesAndReusesOffline() = runBlocking {
        val store=PdfModelInstallStore(disk.newFolder())
        assertNull(store.ready(spec))
        val result=store.install(spec,{true},{bytes.inputStream()})
        assertArrayEquals(bytes,result.resolve("weights.onnx").readBytes())
        assertEquals(result,store.install(spec,{false},{error("Offline install must use its cache")}))
    }

    @Test fun rejectedNetworkAndCorruptAssetAreNeverPublished() = runBlocking {
        val store=PdfModelInstallStore(disk.newFolder())
        try {
            store.install(spec,{false},{error("Connection not allowed")})
            fail("Unexpected network use")
        } catch (_: IOException) { assertNull(store.ready(spec)) }
        try {
            store.install(spec,{true},{ByteArray(bytes.size).inputStream()})
            fail("Accepted corrupt model")
        } catch (_: IOException) { assertNull(store.ready(spec)) }
        store.install(spec,{true},{bytes.inputStream()})
        assertNotNull(store.ready(spec))
    }
}
