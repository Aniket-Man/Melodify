package com.aniket.melodify.app.ui.player

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.aniket.melodify.app.R
import com.aniket.melodify.app.data.canvas.BestPartClipStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToLong


/** Select a user-authorized local video. No external URL or song data is shared. */
@Composable
internal fun rememberSongLoopPicker(
    trackKey: String?,
    suggestedAnchor: Long?,
    onSave: suspend (String, Uri, Long) -> Boolean,
    durationMs: Long = 10_000L,
): () -> Unit {
    var requestedKey by remember { mutableStateOf<String?>(null) }
    var draft by remember(trackKey) { mutableStateOf<Uri?>(null) }
    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (requestedKey != null && requestedKey == trackKey) draft = uri
        requestedKey = null
    }
    if (trackKey != null) draft?.let { video ->
        key(trackKey, video) {
            SongLoopEditor(video, suggestedAnchor, durationMs, onDismiss = { draft = null }, onSave = { start ->
                onSave(trackKey, video, start)
            })
        }
    }
    return {
        if (trackKey != null) {
            requestedKey = trackKey
            videoPicker.launch(arrayOf("video/*"))
        }
    }
}

@Composable
private fun SongLoopEditor(
    video: Uri,
    suggestedAnchor: Long?,
    durationMs: Long,
    onDismiss: () -> Unit,
    onSave: suspend (Long) -> Boolean,
) {
    val context = LocalContext.current
    val store = remember(context) { BestPartClipStore(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var duration by remember { mutableStateOf<Long?>(null) }
    var position by remember { mutableFloatStateOf(0f) }
    var referenceSeconds by remember { mutableStateOf(suggestedAnchor?.let { (it / 1000L).toString() }.orEmpty()) }
    var frame by remember { mutableStateOf<Bitmap?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<Int?>(null) }
    val maxStart = ((duration ?: 0L) - durationMs).coerceAtLeast(0L)
    val referencePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { reference ->
        val anchor = referenceSeconds.toDoubleOrNull()?.takeIf { it in 0.0..86_400.0 }?.times(1000)?.roundToLong()
        if (reference != null && anchor != null) scope.launch {
            busy = true
            message = null
            try {
                val aligned = store.align(video, reference, anchor)
                if (aligned != null) position = aligned.coerceIn(0L, maxStart).toFloat()
                else message = R.string.player_saved_loop_no_match
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = R.string.player_saved_loop_no_match
            } finally {
                busy = false
            }
        }
    }
    LaunchedEffect(video) {
        duration = withContext(Dispatchers.IO) {
            withVideo(context, video) { getDuration() }
        } ?: 0L
        if (duration == 0L) message = R.string.player_saved_loop_error
    }
    LaunchedEffect(video, position, duration) {
        if ((duration ?: 0L) <= 0L) return@LaunchedEffect
        delay(160)
        frame = withContext(Dispatchers.IO) {
            withVideo(context, video) {
                val micros = position.roundToLong() * 1000L
                if (Build.VERSION.SDK_INT >= 27) {
                    val width = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()?.coerceAtLeast(1) ?: 640
                    val height = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()?.coerceAtLeast(1) ?: 360
                    val scale = 640.0 / maxOf(width, height)
                    getScaledFrameAtTime(micros, MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        (width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1))
                } else getFrameAtTime(micros, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.player_saved_loop_title)) },
        text = {
            Column {
                Text(stringResource(R.string.player_saved_loop_help))
                frame?.let { bitmap ->
                    Image(remember(bitmap) { bitmap.asImageBitmap() }, null,
                        modifier = Modifier.fillMaxWidth().height(112.dp), contentScale = ContentScale.Fit)
                }
                Text(stringResource(R.string.player_saved_loop_start, stamp(position.roundToLong())))
                Slider(position, { position = it }, valueRange = 0f..maxStart.toFloat().coerceAtLeast(1f),
                    enabled = maxStart > 0 && !busy)
                OutlinedTextField(referenceSeconds, { referenceSeconds = it }, singleLine = true,
                    label = { Text(stringResource(R.string.player_saved_loop_reference)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), enabled = !busy)
                OutlinedButton(
                    enabled = !busy && (duration ?: 0L) > 0L &&
                        referenceSeconds.toDoubleOrNull()?.let { it in 0.0..86_400.0 } == true,
                    onClick = { referencePicker.launch(arrayOf("audio/*")) },
                ) { Text(stringResource(R.string.player_saved_loop_match)) }
                message?.let { Text(stringResource(it)) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && (duration ?: 0L) >= durationMs,
                onClick = {
                    scope.launch {
                        busy = true
                        try {
                            if (onSave(position.roundToLong())) onDismiss()
                            else message = R.string.player_saved_loop_error
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            message = R.string.player_saved_loop_error
                        } finally {
                            busy = false
                        }
                    }
                },
            ) { Text(stringResource(if (busy) R.string.player_saved_loop_busy else R.string.player_saved_loop_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(R.string.player_saved_loop_cancel)) }
        },
    )
}

private fun MediaMetadataRetriever.getDuration(): Long? =
    extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0L }

private inline fun <T> withVideo(context: android.content.Context, uri: Uri, block: MediaMetadataRetriever.() -> T): T? {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(context, uri)
        retriever.block()
    } catch (_: RuntimeException) {
        null
    } finally {
        runCatching { retriever.release() }
    }
}

private fun stamp(ms: Long): String {
    val seconds = ms / 1000
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}
