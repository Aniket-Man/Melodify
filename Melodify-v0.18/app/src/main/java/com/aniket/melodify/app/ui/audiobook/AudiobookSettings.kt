package com.aniket.melodify.app.ui.audiobook

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle

internal val bookSpeeds = listOf(.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)

@Composable
internal fun BookOptionButton(
    label: String,
    value: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    FilledTonalButton(onClick = onClick, enabled = enabled,
        shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (icon != null) Icon(icon, contentDescription = null)
            Column {
                Text(label, style = MaterialTheme.typography.labelLarge)
                if (value != null) Text(value, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BookQuickSettings(
    pdf: Boolean, speed: Float, follow: Boolean, language: String, sleep: Boolean,
    dismiss: () -> Unit, chooseSpeed: () -> Unit, chooseSleep: () -> Unit,
    chooseLanguage: () -> Unit, onFollow: (Boolean) -> Unit,
) {
    ModalBottomSheet(onDismissRequest = dismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Audiobook quick settings", style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = chooseSpeed) { Text("Playback speed · ${speed}×") }
            TextButton(onClick = chooseSleep) { Text(if (sleep) "Sleep timer · End of section" else "Sleep timer") }
            if (pdf) {
                TextButton(onClick = chooseLanguage) { Text("Language and voice · ${languageName(language)}") }
                ToggleLine("Follow the audio in Read Along", follow, onFollow)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AudiobookSettingsScreen(
    onBack: () -> Unit,
    onManageBooks: () -> Unit,
    vm: AudiobooksViewModel = hiltViewModel(),
) {
    val defaults by vm.library.readerSettings.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    var usage by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    var scanLanguage by rememberSaveable { mutableStateOf("en") }
    var scanReady by remember(scanLanguage) { mutableStateOf<Boolean?>(null) }
    var confirmRemove by rememberSaveable { mutableStateOf<String?>(null) }
    var removeTranslation by rememberSaveable { mutableStateOf<String?>(null) }
    var models by remember { mutableStateOf<Set<String>?>(null) }
    var source by rememberSaveable { mutableStateOf("en") }
    var target by rememberSaveable { mutableStateOf("bn") }
    LaunchedEffect(busy) {
        if (!busy) {
            usage = vm.library.diskUsage()
            try { models = vm.library.installedModels() }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { models = null }
        }
    }
    LaunchedEffect(scanLanguage, busy) {
        if (!busy) scanReady = vm.library.hasScanPack(scanLanguage)
    }
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TextButton(onClick = onBack) { Text("Back to Settings") }
            Text("Audiobooks", style = MaterialTheme.typography.headlineMedium)
            Text("Playback defaults", style = MaterialTheme.typography.titleMedium)
            Text("New books use these defaults. Changes in the player only affect the current book.",
                style = MaterialTheme.typography.bodySmall)
            BookLanguagePicker("Default narration language", defaults.language,
                listOf("") + com.aniket.melodify.app.data.audiobook.audiobookLanguageTags,
                subtitle = { tag -> if (tag.isNotBlank() && !vm.library.supportsTranslation("en", tag))
                    "Original text only with ML Kit" else null }) {
                vm.library.updateReaderSettings(defaults.copy(language = it, voice = null))
            }
            if (defaults.language.isNotBlank()) {
                NarrationVoiceSetup(defaults.language, defaults.voice, vm.library::voices,
                    { vm.library.updateReaderSettings(defaults.copy(voice = it)) },
                    { vm.preview(defaults.language, it) })
            }
            Text("Playback speed")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                bookSpeeds.forEach { speed ->
                    FilterChip(defaults.speed == speed, { vm.library.updateReaderSettings(defaults.copy(speed = speed)) },
                        label = { Text("${speed}×") })
                }
            }
            Text("Read Along", style = MaterialTheme.typography.titleMedium)
            ToggleLine("Follow the audio by default", defaults.follow) {
                vm.library.updateReaderSettings(defaults.copy(follow = it))
            }
            ToggleLine("Open Original PDF by default", defaults.originalPage) {
                vm.library.updateReaderSettings(defaults.copy(originalPage = it))
            }
            Text("Read Along uses your selected lyrics effect when matching text is available.",
                style = MaterialTheme.typography.bodySmall)
            Text("Offline packs and storage", style = MaterialTheme.typography.titleMedium)
            BookLanguagePicker("PDF scan pack", scanLanguage, com.aniket.melodify.app.data.audiobook.audiobookScanTags) {
                scanLanguage = it
            }
            ScanAccessStatus(vm, scanLanguage)
            if (scanReady == true) {
                BookOptionButton("Remove scan pack", "${languageName(scanLanguage)} · Installed", enabled = !busy) { confirmRemove = scanLanguage }
            } else {
                BookOptionButton("Install scan pack", if (scanReady == null) "Checking availability…" else "${languageName(scanLanguage)} · Download required",
                    enabled = !busy && scanReady == false) { vm.installScanPack(scanLanguage) }
            }
            Text("Translation packs", style = MaterialTheme.typography.titleMedium)
            ToggleLine("Use Wi-Fi for translation pack downloads", defaults.wifiOnlyTranslation,
                vm.library::setTranslationWifiOnly)
            BookLanguagePicker("Translate from", source) { source = it }
            BookLanguagePicker("Translate into", target, subtitle = {
                if (vm.library.supportsTranslation(source, it)) "Available with ML Kit" else "No ML Kit translation pack"
            }) { target = it }
            TranslationPackSetup(vm, source, target, showOriginalNote = true, showWifiToggle = false, showDownload = false)
            VoiceAvailability(target, vm.library::voices)
            if (target != "en" && vm.library.supportsTranslation("en", target)) {
                val installed = models
                if (installed != null) {
                    if (target in installed) {
                        BookOptionButton("Remove ${languageName(target)} translation pack", "Installed", enabled = !busy) {
                            removeTranslation = target
                        }
                    } else {
                        BookOptionButton("Download ${languageName(target)} translation pack", "Size varies by model", enabled = !busy) {
                            vm.installModel(target)
                        }
                    }
                }
            }
            if (busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                BookOptionButton("Cancel download", onClick = vm::cancel)
            }
            usage?.let { (cache, offline) ->
                Text("Prepared cache: ${android.text.format.Formatter.formatShortFileSize(androidx.compose.ui.platform.LocalContext.current, cache)}")
                Text("Offline books: ${android.text.format.Formatter.formatShortFileSize(androidx.compose.ui.platform.LocalContext.current, offline)}")
            }
            BookOptionButton("Manage downloaded books", "View and remove saved audio", onClick = onManageBooks)
        }
    }
    removeTranslation?.let { selected ->
        AlertDialog(onDismissRequest = { removeTranslation = null },
            title = { Text("Remove ${languageName(selected)} translation pack?") },
            text = { Text("Prepared speech stays available. Other translations using this language may need to download it again.") },
            dismissButton = { TextButton(onClick = { removeTranslation = null }) { Text("Cancel") } },
            confirmButton = {
                TextButton(onClick = { removeTranslation = null; vm.removeModel(selected) }) { Text("Remove pack") }
            })
    }
    confirmRemove?.let { selected ->
        AlertDialog(onDismissRequest = { confirmRemove = null }, title = { Text("Remove ${languageName(selected)} scan pack?") },
            text = { Text("Previously prepared audio stays. New scanned pages in this language will need the pack again.") },
            dismissButton = { TextButton(onClick = { confirmRemove = null }) { Text("Cancel") } },
            confirmButton = { TextButton(onClick = { confirmRemove = null; vm.removeScanPack(selected) }) { Text("Remove pack") } })
    }
    message?.let { status ->
        AlertDialog(onDismissRequest = vm::dismissMessage, title = { Text("Audiobooks") }, text = { Text(status) },
            confirmButton = { TextButton(onClick = vm::dismissMessage) { Text("OK") } })
    }
}
