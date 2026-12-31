package com.aniket.melodify.app.ui.player

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import com.aniket.melodify.app.data.canvas.BestPartClipStore
import com.aniket.melodify.app.data.canvas.EditShot
import java.io.File
import kotlinx.coroutines.*

private data class StudioPart(val shot: EditShot, val sourceMs: Long, val bitmap: Bitmap?)
private data class StudioMovie(val reason: String, val parts: List<StudioPart>)

private fun readStudio(file: File): StudioMovie {
    val reader = MediaMetadataRetriever()
    try {
        reader.setDataSource(file.path)
        val duration = requireNotNull(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION))
            .toLong().coerceAtMost(20000L)
        require(duration >= 3000L)
        val lines = runCatching { File(file.path+".studio").readLines() }.getOrDefault(emptyList())
        val times = lines.drop(1).mapNotNull { line ->
            val values = line.split('|').mapNotNull { it.toLongOrNull() }
            if (values.size == 2 && values[0]>=0 && values[1] in 1000L..20000L) EditShot(values[0],values[1]) else null
        }
        val known = times.size in 2..6 && kotlin.math.abs(times.sumOf { it.length }-duration)<=250
        val count = if (known) times.size else (duration/3000).toInt().coerceIn(2,6)
        var start = 0L
        val parts = List(count) { i ->
            val end = when {
                i==count-1 -> duration
                known -> start+times[i].length
                else -> duration*(i+1)/count
            }
            val shot = EditShot(start,end-start)
            val source = if (known) times[i].start else (times.singleOrNull()?.start ?: 0L)+start
            val t = (start+end)*500L
            val bitmap = runCatching {
                if (android.os.Build.VERSION.SDK_INT>=27)
                    reader.getScaledFrameAtTime(t,MediaMetadataRetriever.OPTION_CLOSEST,144,100)
                else reader.getFrameAtTime(t,MediaMetadataRetriever.OPTION_CLOSEST)?.let { frame ->
                    Bitmap.createScaledBitmap(frame,144,100,true).also { if (it !== frame) frame.recycle() }
                }
            }.getOrNull()
            start = end
            StudioPart(shot,source,bitmap)
        }
        val reason = lines.firstOrNull() ?: "Cached loop"
        return StudioMovie(if (known) reason else "$reason · split locally",parts)
    } finally { reader.release() }
}

private fun studioTime(ms: Long) = "%d:%02d.%d".format(ms/60000,ms/1000%60,ms/100%10)

@Composable
internal fun LoopStudio(file: File, close: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val store = remember { BestPartClipStore(context) }
    val scope = rememberCoroutineScope()
    var movie by remember { mutableStateOf<StudioMovie?>(null) }
    var order by remember { mutableStateOf(emptyList<Int>()) }
    var selected by remember { mutableIntStateOf(0) }
    var preview by remember { mutableStateOf<File?>(null) }
    var original by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("Reading loop…") }
    LaunchedEffect(file) {
        try {
            val data = withContext(Dispatchers.IO) { readStudio(file) }
            movie = data
            order = data.parts.indices.toList()
            message = ""
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { message = "This loop is no longer available." }
    }
    DisposableEffect(file) { onDispose { preview?.delete() } }
    fun change(next: List<Int>) {
        preview?.delete()
        preview = null
        original = true
        order = next
        message = ""
    }
    Dialog(onDismissRequest={ if (!busy) close() }) {
        Surface(shape=MaterialTheme.shapes.extraLarge) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("Loop Studio",style=MaterialTheme.typography.titleLarge)
                movie?.let { data ->
                    Text(data.reason,style=MaterialTheme.typography.bodySmall)
                    val active = if (original) file else preview ?: file
                    key(active) {
                        AndroidView(factory={ ctx ->
                            VideoView(ctx).apply {
                                if (android.os.Build.VERSION.SDK_INT>=26) setAudioFocusRequest(android.media.AudioManager.AUDIOFOCUS_NONE)
                                setOnPreparedListener { player ->
                                    player.setVolume(0f,0f)
                                    player.isLooping = true
                                    start()
                                }
                                setOnErrorListener { _,_,_ -> message="Preview unavailable"; true }
                                setVideoPath(active.path)
                            }
                        },modifier=Modifier.fillMaxWidth().height(152.dp),onRelease={ it.stopPlayback() })
                    }
                    if (!saved) {
                        Text("Timeline · tap a slot",style=MaterialTheme.typography.labelLarge)
                        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                            order.forEachIndexed { index,id ->
                                val part = data.parts[id]
                                Surface(color=if (index==selected) MaterialTheme.colorScheme.primaryContainer
                                    else MaterialTheme.colorScheme.surfaceVariant,shape=MaterialTheme.shapes.small) {
                                    Column(Modifier.clickable(enabled=!busy) { selected=index }.padding(6.dp)) {
                                        part.bitmap?.let { Image(it.asImageBitmap(),null,Modifier.size(74.dp,46.dp)) }
                                        Text("${index+1} · ${studioTime(part.sourceMs)}",style=MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                        Text("Replace slot ${selected+1} with a cached scene",style=MaterialTheme.typography.bodySmall)
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            data.parts.forEachIndexed { id,part ->
                                TextButton(enabled=!busy,onClick={
                                    val next = order.toMutableList().apply { set(selected,id) }
                                    if (next.sumOf { data.parts[it].shot.length } in 3000L..20000L) change(next)
                                    else message="Choose a shorter scene to keep the loop within 20 seconds."
                                }) { Text(studioTime(part.sourceMs)) }
                            }
                        }
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            TextButton(enabled=!busy,onClick={
                                val ids = data.parts.indices.toList()
                                change(ids.shuffled().let { if (it==order) it.drop(1)+it.first() else it })
                            }) { Text("Regenerate") }
                            TextButton(enabled=!busy,onClick={ change(data.parts.indices.toList()) }) { Text("Reset") }
                        }
                        val shots = order.map { data.parts[it].shot }
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            Button(enabled=!busy,onClick={
                                if (preview!=null) original=!original else scope.launch {
                                    busy=true
                                    message="Rendering on device…"
                                    try {
                                        preview=store.previewStudio(file,shots)
                                        original=preview==null
                                        message=if (original) "Render failed. Try a different order." else ""
                                    } catch (e: CancellationException) { throw e }
                                    catch (_: Exception) { message="Render failed. Original preserved." }
                                    finally { busy=false }
                                }
                            }) { Text(if (preview==null) "Preview edit" else if (original) "Show edit" else "Original") }
                            TextButton(enabled=!busy && preview!=null && !original,onClick={
                                scope.launch {
                                    busy=true
                                    try {
                                        store.publishStudio(file,requireNotNull(preview),shots)
                                        preview=null
                                        original=true
                                        saved=true
                                        message="Saved to the loop cache. Plays on next reload."
                                    } catch (e: CancellationException) { throw e }
                                    catch (_: Exception) { message="Could not save this edit." }
                                    finally { busy=false }
                                }
                            }) { Text("Save loop") }
                        }
                    }
                }
                if (message.isNotBlank()) Text(message)
                TextButton(enabled=!busy,onClick=close) { Text("Close") }
            }
        }
    }
}
