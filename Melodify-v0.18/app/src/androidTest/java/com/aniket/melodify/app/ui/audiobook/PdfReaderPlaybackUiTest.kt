package com.aniket.melodify.app.ui.audiobook

import android.content.Intent
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aniket.melodify.app.MainActivity
import com.aniket.melodify.app.MainShellActivity
import com.aniket.melodify.app.data.audiobook.*
import com.aniket.melodify.app.data.local.NowPlayingDesign
import com.aniket.melodify.app.data.local.SeekbarStyle
import com.aniket.melodify.app.ui.player.LyricsStyle
import com.aniket.melodify.app.ui.theme.LocalLiquidGlass
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PdfReaderPlaybackUiTest {
    @get:Rule val compose = createEmptyComposeRule()
    @Test fun normalThemeFollowsAudioFromPageOneToPageTwo() = verify(false)
    @Test fun glassThemeFollowsAudioFromPageOneToPageTwo() = verify(true)

    private fun verify(glass: Boolean) {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val id = "ui-pdf-" + java.util.UUID.randomUUID()
        val temp = File(ctx.cacheDir, id).apply { mkdirs() }
        val pdf = File(temp, "two-pages.pdf")
        val lines = listOf("The first spoken line appears here.", "The second spoken line appears lower.")
        val doc = PdfDocument()
        try {
            lines.forEachIndexed { index, line ->
                val page = doc.startPage(PdfDocument.PageInfo.Builder(360, 480, index + 1).create())
                page.canvas.drawText(line, 40f, if (index == 0) 120f else 295f, Paint().apply { textSize = 13f })
                doc.finishPage(page)
            }
            pdf.outputStream().use(doc::writeTo)
        } finally { doc.close() }
        val voice = "@pdf1:indic:mithi:anirban"
        val audioRoot = File(ctx.cacheDir, "audiobook-pages/" + id)
        try {
            ActivityScenario.launch<MainShellActivity>(Intent(ctx, MainActivity::class.java)).use { scenario ->
                lateinit var vm: AudiobooksViewModel
                scenario.onActivity { activity ->
                    vm = ViewModelProvider(activity)[AudiobooksViewModel::class.java]
                }
                val book = runBlocking {
                    val staging = File(ctx.noBackupFilesDir, "audiobooks/documents/pending").apply { mkdirs() }
                    val imported = pdf.copyTo(File(staging, "import-$id.pdf"))
                    vm.library.save(Audiobook(id, "Two-page reader fixture", "", "en",
                        document = Uri.fromFile(imported).toString(), pages = 2))
                }
                scenario.onActivity { activity ->
                    activity.setContent {
                        val state by vm.playback.player.stateWithoutProgress.collectAsStateWithLifecycle()
                        CompositionLocalProvider(LocalLiquidGlass provides glass) {
                            MaterialTheme {
                                Box(Modifier.fillMaxSize().testTag("reader-root")) {
                                    BookReadAlong(vm, book, state.current?.cursor()?.takeIf { it.id == id }
                                        ?: BookCursor(id, 0, "bn", voice),
                                        LyricsStyle.OLD, 1f, true, true, false, true, {},
                                        {}, onControlsVisible = {}, design = NowPlayingDesign.HYBRID,
                                        seekbarStyle = SeekbarStyle.entries.first(), wavySeekbar = false)
                                }
                            }
                        }
                    }
                }
                for ((i, text) in lines.withIndex()) {
                    val pcmFile = vm.library.javaClass.getDeclaredMethod(
                        "pdfFile", Audiobook::class.java, Int::class.javaPrimitiveType,
                        String::class.java, String::class.java, Boolean::class.javaPrimitiveType,
                    ).apply { isAccessible = true }.invoke(vm.library, book, i, "bn", voice, false) as File
                    pcmFile.parentFile!!.mkdirs()
                    val ms = if (i == 0) 9_000 else 14_000
                    pcmFile.writeBytes(pcm(ms))
                    val narrated = if (i == 0) "প্রথম বাক্য।" else "দ্বিতীয় বাক্য।"
                    val speech = SpeechCue(0, 0, narrated.length, 0, ms.toLong(), TimingPrecision.SENTENCE)
                    val timing = PreparedPage(listOf(text), listOf(0L), listOf(narrated), listOf(speech),
                        TimingPrecision.SENTENCE, sourceCues = listOf(speech.copy(end = text.length)))
                    File(pcmFile.parentFile, pcmFile.nameWithoutExtension + ".json").writeText(Json.encodeToString(timing))
                }
                scenario.onActivity { vm.playback.play(book, language = "bn", voice = voice) }
                try {
                    await(hasTestTag("reader-root"))
                    await(hasContentDescription("Original PDF page 1"))
                } catch (error: Throwable) {
                    val state = vm.playback.player.state.value
                    val tree = runCatching { compose.onRoot(useUnmergedTree = true).printToString() }.getOrElse { it.toString() }
                    throw AssertionError("reader mount: current=${state.current?.playbackUrl} playing=${state.isPlaying} buffering=${state.isBuffering} playerError=${state.error} readerError=${vm.playback.error.value}\n$tree", error)
                }
                val pageBounds = compose.onNodeWithContentDescription("Original PDF page 1").fetchSemanticsNode().boundsInRoot
                val rootBounds = compose.onNodeWithTag("reader-root").fetchSemanticsNode().boundsInRoot
                assertTrue(kotlin.math.abs(pageBounds.width / pageBounds.height - .75f) < .03f)
                assertTrue(pageBounds.bottom < rootBounds.bottom && pageBounds.top > rootBounds.top)
                compose.onNodeWithText("Now reading").assertDoesNotExist()
                compose.onNodeWithText("Back to audio").assertDoesNotExist()
                compose.onNodeWithContentDescription("Exit Theater").assertExists()
                await(hasTestTag("pdf-printed-marker"))
                await(hasContentDescription("Expand playback controls"))
                compose.onNodeWithContentDescription("Pause narration").assertIsDisplayed()
                await(hasContentDescription("Original PDF page 2"))
                compose.onNodeWithContentDescription("Original PDF page 1").assertDoesNotExist()
                await(hasTestTag("pdf-printed-marker"))
                scenario.onActivity { vm.playback.player.pause() }
            }
        } finally {
            audioRoot.deleteRecursively()
            temp.deleteRecursively()
        }
    }

    private fun await(matcher: SemanticsMatcher) = compose.waitUntil(25_000L) {
        compose.onAllNodes(matcher).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }

    private fun pcm(ms: Int): ByteArray {
        val samples = 8 * ms
        return ByteBuffer.allocate(44 + samples * 2).apply {
            order(ByteOrder.LITTLE_ENDIAN)
            put("RIFF".toByteArray()); putInt(36 + samples * 2); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(8_000); putInt(16_000)
            putShort(2); putShort(16); put("data".toByteArray()); putInt(samples * 2)
        }.array()
    }
}
