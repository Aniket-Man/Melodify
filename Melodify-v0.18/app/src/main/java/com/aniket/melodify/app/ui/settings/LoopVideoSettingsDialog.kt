package com.aniket.melodify.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.aniket.melodify.app.data.canvas.LoopEngineMode
import com.aniket.melodify.app.data.canvas.LoopFramingMode
import com.aniket.melodify.app.data.canvas.LoopSearchMode
import com.aniket.melodify.app.data.canvas.LoopVideoFallback
import com.aniket.melodify.app.data.canvas.LoopVideoSettings
import com.aniket.melodify.app.data.canvas.LoopVideoSource
import kotlin.math.roundToInt

internal fun LoopFramingMode.label(): String = when (this) {
    LoopFramingMode.SMART -> "Smart fit"
    LoopFramingMode.FILL -> "Fill screen"
    LoopFramingMode.ORIGINAL -> "Original (no crop)"
    LoopFramingMode.MANUAL -> "Manual framing"
}

@Composable
internal fun LoopVideoSettingsDialog(
    current: LoopVideoSettings,
    onSave: (LoopVideoSettings) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember(current) { mutableStateOf(current.normalized()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Background loop video") },
        text = {
            Column(
                Modifier.heightIn(max = 500.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                LoopChoices("Video quality", LoopVideoSettings.QUALITIES, draft.quality,
                    { if (it == 720) "720p • Default" else if (it == 2160) "2160p • 4K" else "${it}p" }) { draft = draft.copy(quality = it) }
                Text("Uses the highest available compatible quality up to your selection. Fixed-source loops may have only one rendition.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LoopSwitch("Source quality boost (uses more data)", draft.sourceQualityBoost) { draft = draft.copy(sourceQualityBoost = it) }
                LoopSwitch("Experimental hardware preview decoder", draft.experimentalHardwareAnalysis) { draft = draft.copy(experimentalHardwareAnalysis = it) }
                Text("Uses a hardware decoder for compatible previews, with a reference-frame parity check and automatic fallback. Final video validation is unchanged.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LoopChoices("Vision engine", LoopEngineMode.entries, draft.engine, {
                    when (it) {
                        LoopEngineMode.CLASSIC -> "Classic (non-AI)"
                        LoopEngineMode.HYBRID -> "Hybrid AI • Default"
                        LoopEngineMode.ADVANCED -> "Advanced AI (pose analysis)"
                    }
                }) { draft = draft.copy(engine = it) }
                Text("Visual AI runs on this device with a classic fallback. It does not change the playback resolution.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LoopChoices("Loop selection", LoopSearchMode.entries, draft.searchMode, {
                    when (it) {
                        LoopSearchMode.FAST -> "Fast • up to 2 previews"
                        LoopSearchMode.BALANCED -> "Balanced • up to 5 previews (default)"
                        LoopSearchMode.CINEMATIC -> "Cinematic • up to 10 previews"
                    }
                }) { draft = draft.copy(searchMode = it) }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Optimize loop boundaries", modifier = Modifier.weight(1f))
                    Switch(checked = draft.seamless, onCheckedChange = { draft = draft.copy(seamless = it) })
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Use local audio beat timing", modifier = Modifier.weight(1f))
                    Switch(checked = draft.beatAware, onCheckedChange = { draft = draft.copy(beatAware = it) })
                }
                Text("Generated music-video loops only. Beat timing requires accessible local audio. Motion-aware matching may trim up to 0.8 seconds. Classic mode requires no AI models.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LoopChoices("Framing", LoopFramingMode.entries, draft.framing, { it.label() }) { draft = draft.copy(framing = it) }
                if (draft.framing == LoopFramingMode.SMART) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Track main subjects and protect faces", modifier = Modifier.weight(1f))
                        Switch(checked = draft.trackSubject, onCheckedChange = { draft = draft.copy(trackSubject = it) })
                    }
                }
                if (draft.framing != LoopFramingMode.ORIGINAL) {
                    LoopSlider("Zoom", draft.zoom, 1f..2f, "${(draft.zoom * 100).roundToInt()}%") {
                        draft = draft.copy(zoom = it)
                    }
                    if (draft.framing == LoopFramingMode.MANUAL) {
                        Text("Increase zoom to move along an axis that has no crop overflow.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        LoopSlider("Horizontal (left / right)", draft.horizontal, -1f..1f, "${(draft.horizontal * 100).roundToInt()}%") {
                            draft = draft.copy(horizontal = it)
                        }
                        LoopSlider("Vertical (top / bottom)", draft.vertical, -1f..1f, "${(draft.vertical * 100).roundToInt()}%") {
                            draft = draft.copy(vertical = it)
                        }
                    }
                }
                LoopSlider("Background darkness", draft.darkness, 0f..0.8f, "${(draft.darkness * 100).roundToInt()}%") {
                    draft = draft.copy(darkness = it)
                }
                LoopChoices("Preferred source", LoopVideoSource.entries, draft.source, {
                    when (it) {
                        LoopVideoSource.AUTO -> "Automatic"
                        LoopVideoSource.CANVAS_FIRST -> "Official Canvas preferred"
                        LoopVideoSource.MUSIC_VIDEO_FIRST -> "Music video preferred"
                        LoopVideoSource.SAVED_ONLY -> "Saved videos only"
                    }
                }) { draft = draft.copy(source = it) }
                LoopChoices("Generated loop duration", LoopVideoSettings.DURATIONS, draft.durationSeconds, { "$it seconds" }) {
                    draft = draft.copy(durationSeconds = it)
                }
                LoopChoices("When a video is unsuitable", LoopVideoFallback.entries, draft.fallback, {
                    when (it) {
                        LoopVideoFallback.ARTWORK -> "Animated artwork"
                        LoopVideoFallback.COVER -> "Original cover"
                        LoopVideoFallback.FIT -> "Fit video without cropping"
                    }
                }) { draft = draft.copy(fallback = it) }
                LoopSwitch("Prepare upcoming songs in background", draft.prefetchEnabled) { draft = draft.copy(prefetchEnabled = it) }
                LoopSwitch("Prepare recommendations in background", draft.prefetchRecommendations) { draft = draft.copy(prefetchRecommendations = it) }
                if (draft.prefetchEnabled) {
                    LoopChoices("Upcoming songs to prepare", LoopVideoSettings.PREFETCH_COUNTS, draft.prefetchCount, { "$it songs" }) {
                        draft = draft.copy(prefetchCount = it)
                    }
                }
                if (draft.prefetchEnabled || draft.prefetchRecommendations) {
                    LoopSwitch("Allow background preparation on mobile data", draft.prefetchOverCellular) { draft = draft.copy(prefetchOverCellular = it) }
                    Text("Mobile preparation also requires the main canvas cellular-data preference. Preparation pauses during audio buffering or low memory.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                LoopChoices("Generated loop cache limit", LoopVideoSettings.CACHE_LIMITS_MB, draft.cacheLimitMb,
                    { if (it < 1024) "$it MB" else "${it / 1024} GB" }) { draft = draft.copy(cacheLimitMb = it) }
                LoopChoices("Generated loop storage", listOf(false, true), draft.preferRemovableCache,
                    { if (it) "Removable if available" else "Internal" }) { draft = draft.copy(preferRemovableCache = it) }
                Text("New generated loops can use a mounted removable drive. Existing loops stay readable; the same cache limit applies across available locations.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = { draft = LoopVideoSettings() }) { Text("Reset defaults") }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(draft.normalized()); onDismiss() }) { Text("Apply") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun <T> LoopChoices(title: String, values: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Column {
        Text(title, style = MaterialTheme.typography.titleSmall)
        values.forEach { value ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                    selected = selected == value, role = Role.RadioButton, onClick = { onSelect(value) },
                ), verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = selected == value, onClick = null)
                Text(label(value), modifier = Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun LoopSlider(title: String, value: Float, range: ClosedFloatingPointRange<Float>, display: String, onChange: (Float) -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(display, style = MaterialTheme.typography.bodySmall)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range, colors = lastWaveSliderColors())
    }
}

@Composable
private fun LoopSwitch(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        Text(title, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
