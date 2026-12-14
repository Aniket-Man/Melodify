package com.aniket.melodify.app.ui.audiobook

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
    var source by rememberSaveable { mutableStateOf("en") }
    var target by rememberSaveable { mutableStateOf("bn") }
    var wifi by rememberSaveable { mutableStateOf(true) }
    val voices = rememberVoices(defaults.language, vm.library::voices)
    LaunchedEffect(busy) { if (!busy) usage = vm.library.diskUsage() }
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
            Text("Narration language")
            LanguageChoices(defaults.language, includeOriginal = true) {
                vm.library.updateReaderSettings(defaults.copy(language = it, voice = null))
            }
            if (defaults.language.isNotBlank()) {
                VoicePicker(voices, defaults.voice, { vm.library.updateReaderSettings(defaults.copy(voice = it)) },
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
            Text("Highlights follow your lyrics style: Halo glows; other styles use a plain highlight.",
                style = MaterialTheme.typography.bodySmall)
            Text("Offline packs and storage", style = MaterialTheme.typography.titleMedium)
            Text("PDF scan pack")
            LanguageChoices(scanLanguage) { scanLanguage = it }
            if (scanReady == true) {
                TextButton(enabled = !busy, onClick = { confirmRemove = scanLanguage }) { Text("Remove installed scan pack") }
            } else {
                TextButton(enabled = !busy && scanReady == false, onClick = { vm.installScanPack(scanLanguage) }) { Text("Install scan pack") }
            }
            Text("Translation from")
            LanguageChoices(source) { source = it }
            Text("Translation to")
            LanguageChoices(target) { target = it }
            ToggleLine("Download translation packs on Wi-Fi only", wifi) { wifi = it }
            TextButton(enabled = source != target && !busy, onClick = { vm.installTranslationPacks(source, target, wifi) }) {
                Text("Install translation packs")
            }
            if (busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                TextButton(onClick = vm::cancel) { Text("Cancel download") }
            }
            usage?.let { (cache, offline) ->
                Text("Prepared cache: ${android.text.format.Formatter.formatShortFileSize(androidx.compose.ui.platform.LocalContext.current, cache)}")
                Text("Offline books: ${android.text.format.Formatter.formatShortFileSize(androidx.compose.ui.platform.LocalContext.current, offline)}")
            }
            TextButton(onClick = onManageBooks) { Text("Manage downloaded books") }
        }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LanguageChoices(value: String, includeOriginal: Boolean = false, change: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val languages = if (includeOriginal) listOf("", "en", "hi", "bn") else listOf("en", "hi", "bn")
        languages.forEach {
            FilterChip(value == it, { change(it) }, label = { Text(languageName(it)) })
        }
    }
}
