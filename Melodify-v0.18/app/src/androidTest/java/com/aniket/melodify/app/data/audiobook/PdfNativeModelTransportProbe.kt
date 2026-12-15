package com.aniket.melodify.app.data.audiobook

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PdfNativeModelTransportProbe {
    @Test fun downloadsAndVerifiesPinnedAssetThroughAndroidInstaller() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "native-model-transport-probe")
        root.deleteRecursively()
        try {
            val translation = PdfNativeModelSpecs.indic
            val pinned = translation.copy(assets = translation.assets.filter { it.path == "config.json" })
            val installer = PdfNativeModelInstaller(context, root)
            var bytes = 0L
            val directory = installer.installVerified(pinned, { true }) { done, _ -> bytes = done }
            assertEquals(pinned.assets.single().bytes, bytes)
            assertTrue(File(directory, "config.json").isFile)
            assertEquals(directory, installer.installVerified(pinned, { error("Ready pack must not request internet") }))
        } finally {
            root.deleteRecursively()
        }
        Unit
    }
}
