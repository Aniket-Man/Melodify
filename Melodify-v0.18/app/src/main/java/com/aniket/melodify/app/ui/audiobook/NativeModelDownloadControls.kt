package com.aniket.melodify.app.ui.audiobook

import android.text.format.Formatter
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aniket.melodify.app.data.audiobook.PdfNativeModelDownloads
import com.aniket.melodify.app.data.audiobook.PdfNativeModelDownloads.State
import com.aniket.melodify.app.data.audiobook.PdfNativeModelInstaller

@Composable
internal fun NativeModelDownloadControls(allowMobile: Boolean) {
    Text("Offline translation and voice packs", style = MaterialTheme.typography.titleMedium)
    for (pack in PdfNativeModelInstaller.Pack.entries) NativeModelPackControl(pack, allowMobile)
}

@Composable
internal fun NativeModelPackControl(pack: PdfNativeModelInstaller.Pack, allowMobile: Boolean): Boolean {
    val context = LocalContext.current
    val downloads = remember(context.applicationContext) { PdfNativeModelDownloads(context) }
    val states = remember(downloads, pack) { downloads.state(pack) }
    val state by states.collectAsStateWithLifecycle(initialValue = State.Missing)
    val label = when (pack) {
        PdfNativeModelInstaller.Pack.TRANSLATION -> "IndicTrans2 translation"
        PdfNativeModelInstaller.Pack.VOICE -> "Mithi Edge voices"
    }
    fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes)
    val total = pack.downloadBytes
    when (val current = state) {
        State.Missing -> BookOptionButton("Download $label", size(total)) {
            downloads.start(pack, allowMobile)
        }
        State.Waiting -> BookOptionButton("Cancel $label download", "Waiting for connection or download slot") {
            downloads.cancel(pack)
        }
        is State.Downloading -> {
            val fraction = if (current.totalBytes > 0) {
                (current.downloadedBytes.toFloat() / current.totalBytes).coerceIn(0f, 1f)
            } else 0f
            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
            BookOptionButton("Cancel $label download", "${size(current.downloadedBytes)} of ${size(current.totalBytes)}") {
                downloads.cancel(pack)
            }
        }
        State.Installed -> Text("$label · Pack installed")
        is State.Failed -> BookOptionButton("Retry $label download", current.message) {
            downloads.start(pack, allowMobile)
        }
    }
    return state == State.Installed
}
