package com.aniket.melodify.app.ui.audiobook

import android.content.Intent
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aniket.melodify.app.data.audiobook.audiobookLanguageTags
import com.aniket.melodify.app.data.audiobook.narrationLanguageCode
import kotlinx.coroutines.CancellationException

@Composable
internal fun BookLanguagePicker(
    label: String,
    selected: String,
    tags: List<String> = audiobookLanguageTags,
    subtitle: ((String) -> String?)? = null,
    onSelect: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    Column(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Box {
            OutlinedButton(onClick = { open = true; query = "" }) { Text(languageName(selected)) }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                if (tags.size > 8) OutlinedTextField(
                    value = query,
                    onValueChange = { query = it.take(40) },
                    label = { Text("Find a language") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                )
                val filtered = tags.filter {
                    query.isBlank() || languageName(it).contains(query.trim(), ignoreCase = true) ||
                        it.equals(query.trim(), ignoreCase = true)
                }
                if (filtered.isEmpty()) DropdownMenuItem(text = { Text("No languages match") }, onClick = {}, enabled = false)
                filtered.forEach { tag ->
                    DropdownMenuItem(text = { Column {
                        Text(languageName(tag))
                        subtitle?.invoke(tag)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    } }, onClick = { open = false; onSelect(tag) })
                }
            }
        }
    }
}

internal enum class PackReadiness { ORIGINAL, UNSUPPORTED, CHECKING, MISSING, INSTALLED, ERROR }

@Composable
internal fun TranslationPackSetup(
    vm: AudiobooksViewModel, source: String, target: String, showOriginalNote: Boolean = false, showWifiToggle: Boolean = true, showDownload: Boolean = true,
): PackReadiness {
    val translated = narrationLanguageCode(source) != narrationLanguageCode(target)
    val supported = vm.library.supportsTranslation(source, target)
    val reader by vm.library.readerSettings.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    var refresh by remember(source, target) { mutableIntStateOf(0) }
    var confirmed by remember(source, target) { mutableStateOf(false) }
    var readiness by remember(source, target) { mutableStateOf(when {
        !supported -> PackReadiness.UNSUPPORTED
        !translated -> PackReadiness.ORIGINAL
        else -> PackReadiness.CHECKING
    }) }
    LaunchedEffect(source, target, supported, translated, refresh, busy) {
        if (supported && translated && !busy) {
            if (confirmed) return@LaunchedEffect
            readiness = PackReadiness.CHECKING
            readiness = try {
                if (vm.library.modelsReady(source, target)) PackReadiness.INSTALLED else PackReadiness.MISSING
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                PackReadiness.ERROR
            }
        }
    }
    when (readiness) {
        PackReadiness.ORIGINAL -> if (showOriginalNote) Text("No translation pack needed for the original language.")
        PackReadiness.UNSUPPORTED -> Text(
            "ML Kit doesn’t provide a translation pack for ${languageName(source)} → ${languageName(target)}. " +
                "Reading a PDF in its original language only needs a matching voice.",
            style = MaterialTheme.typography.bodySmall,
        )
        PackReadiness.CHECKING -> Text("Checking translation packs…")
        PackReadiness.INSTALLED -> Text("Translation packs installed · works offline")
        PackReadiness.ERROR, PackReadiness.MISSING -> {
            Text(
                if (readiness == PackReadiness.ERROR) "Couldn’t read the pack list. You can still download the translation."
                else "Download the translation separately from the Android reading voice.",
                style = MaterialTheme.typography.bodySmall,
            )
            if (showWifiToggle) ToggleLine("Download packs on Wi-Fi only", reader.wifiOnlyTranslation, vm.library::setTranslationWifiOnly)
            if (showDownload) BookOptionButton("Download translation packs",
                "${languageName(source)} → ${languageName(target)}", enabled = !busy) {
                vm.installTranslationPacks(source, target, reader.wifiOnlyTranslation) {
                    confirmed = true
                    readiness = PackReadiness.INSTALLED
                }
            }
            if (readiness == PackReadiness.ERROR) TextButton(enabled = !busy, onClick = { refresh++ }) {
                Text("Check packs again")
            }
        }
    }
    return readiness
}

@Composable
internal fun ScanAccessStatus(vm: AudiobooksViewModel, language: String) {
    val busy by vm.busy.collectAsStateWithLifecycle()
    val pack = com.aniket.melodify.app.data.audiobook.scanPack(language)
    var installed by remember(language) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(language, busy) {
        if (pack != null && !busy) installed = vm.library.hasScanPack(language)
    }
    val context = LocalContext.current
    val detail = when {
        pack == null -> "No scan pack"
        installed == true -> "Installed"
        installed == null -> "Checking"
        else -> "${android.text.format.Formatter.formatShortFileSize(context, pack.bytes)} download"
    }
    Text("PDF scanning · $detail", style = MaterialTheme.typography.bodySmall)
}

internal data class VoiceCheck(val voices: List<Voice> = emptyList(), val checking: Boolean = true, val failed: Boolean = false)

@Composable
private fun rememberVoiceCheck(
    language: String,
    refresh: Int,
    list: suspend (String) -> List<Voice>,
): VoiceCheck {
    var resumed by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) resumed++ }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    var result by remember(language) { mutableStateOf(VoiceCheck()) }
    LaunchedEffect(language, refresh, resumed) {
        result = if (language.isBlank()) VoiceCheck(checking = false) else {
            result = VoiceCheck()
            try { VoiceCheck(voices = list(language), checking = false) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { VoiceCheck(checking = false, failed = true) }
        }
    }
    return result
}

@Composable
internal fun VoiceAvailability(language: String, list: suspend (String) -> List<Voice>) {
    if (language.isBlank()) return
    val status = rememberVoiceCheck(language, 0, list)
    val detail = when {
        status.checking -> "Checking"
        status.failed -> "Android voice engine unavailable"
        status.voices.isEmpty() -> "No offline voice installed"
        else -> "${status.voices.size} offline voices installed"
    }
    Text("${languageName(language)} voice · $detail", style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun NarrationVoiceSetup(
    language: String,
    choice: String?,
    list: suspend (String) -> List<Voice>,
    onSelect: (String?) -> Unit,
    onPreview: (Voice?) -> Unit,
): String? {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    val result = rememberVoiceCheck(language, refresh, list)
    val selected = result.voices.firstOrNull { it.name == choice } ?: result.voices.firstOrNull()
    when {
        result.checking -> Text("Checking Android’s offline voices…")
        result.failed -> Text("Couldn’t talk to Android’s reading voice engine. Check its settings and try again.")
        selected == null -> Text("No installed offline ${languageName(language)} voice was found. Android’s voice engine supplies voices; availability varies by phone.")
        else -> VoicePicker(result.voices, selected.name, onSelect, onPreview)
    }
    if (!result.checking) {
        BookOptionButton(if (selected == null) "Open Android voice downloads" else "Manage Android voices") {
            val installed = runCatching { context.startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)) }.isSuccess
            if (!installed) {
                val settings = runCatching { context.startActivity(Intent("com.android.settings.TTS_SETTINGS")) }.isSuccess
                if (!settings) runCatching { context.startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)) }
            }
        }
        if (selected == null) BookOptionButton("Check voices again") { refresh++ }
    }
    return selected?.name
}
