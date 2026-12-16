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

    @Test fun downloadsInstallsAndReopensFullMithiPack() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pack = PdfNativeModelInstaller.Pack.VOICE
        val installer = PdfNativeModelInstaller(context)
        var last = 0L
        val finished = installer.install(pack, { true }) { done, _ -> last = done }
        assertEquals(pack.spec.assets.sumOf { it.bytes } + PdfNativeModelSpecs.pronunciation.assets.sumOf { it.bytes }, last)
        val pronunciation = requireNotNull(installer.pronunciationReady())
        PdfNativeModelSpecs.pronunciation.assets.forEach { asset ->
            assertEquals(asset.path, asset.bytes, File(pronunciation, asset.path).length())
        }
        assertEquals(finished, installer.ready(pack))
        pack.spec.assets.forEach { asset ->
            val file = File(finished, asset.path.removeSuffix(".gz"))
            assertTrue(asset.path, file.isFile && file.length() > 0)
        }
        val reopened = PdfNativeModelInstaller(context)
        assertEquals(finished, reopened.install(pack, { error("Installed model must not use the network") }) { _, _ -> })
        Unit
    }

    @Test fun installsTheFullIndicPackForOfflinePdfPlaybackTests() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pack = PdfNativeModelInstaller.Pack.TRANSLATION
        val installer = PdfNativeModelInstaller(context)
        var downloaded = 0L
        val root = installer.install(pack, { true }) { bytes, _ -> downloaded = bytes }
        assertEquals(pack.spec.assets.sumOf { it.bytes }, downloaded)
        assertEquals(root, installer.ready(pack))
        for (asset in pack.spec.assets) {
            assertEquals(asset.path, asset.bytes, File(root, asset.path).length())
        }
    }
}
