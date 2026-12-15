package com.aniket.melodify.app.ui.audiobook

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.aniket.melodify.app.data.audiobook.AudiobookLibrary
import com.aniket.melodify.app.data.audiobook.BookException
import com.aniket.melodify.app.data.audiobook.CatalogEdition
import com.aniket.melodify.app.data.audiobook.CatalogField
import com.aniket.melodify.app.data.audiobook.CatalogPage
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class CatalogResults(
    val editions: List<CatalogEdition> = emptyList(),
    val loading: Boolean = false,
    val hasMore: Boolean = false,
    val offline: Boolean = false,
    val error: String? = null,
)

internal class CatalogPager(
    private val scope: CoroutineScope,
    private val load: suspend (CatalogField, String, Int) -> CatalogPage,
) {
    private val _results = MutableStateFlow(CatalogResults())
    val results = _results.asStateFlow()
    private var job: Job? = null
    private var query = ""
    private var offsets: Map<CatalogField, Int> = emptyMap()

    fun reset(value: String, fields: List<CatalogField>, debounce: Boolean = false) {
        job?.cancel()
        query = value.trim().take(160)
        offsets = fields.associateWith { 0 }
        _results.value = CatalogResults()
        if (offsets.isNotEmpty()) next(debounce)
    }

    fun showPrivateQuery() {
        _results.value = CatalogResults(error = "This search matches a private PDF and stayed on this device.")
    }

    fun next(debounce: Boolean = false) {
        if (_results.value.loading || offsets.isEmpty()) return
        val term = query
        val pending = offsets
        _results.update { it.copy(loading = true, error = null) }
        job = scope.launch {
            if (debounce) delay(350)
            var error: String? = null
            var cached = false
            for ((field, offset) in pending) {
                try {
                    val page = load(field, term, offset)
                    ensureActive()
                    offsets = offsets.toMutableMap().apply {
                        if (page.next == null) remove(field) else put(field, page.next)
                    }
                    cached = cached || page.cached
                    _results.update { it.copy(editions = (it.editions + page.editions).distinctBy(CatalogEdition::id)) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    error = (failure as? BookException)?.message ?: "Couldn’t load LibriVox. Check your connection."
                }
            }
            ensureActive()
            _results.update { it.copy(loading = false, hasMore = offsets.isNotEmpty(), error = error, offline = cached) }
        }
    }
}

@HiltViewModel
internal class CatalogBrowseViewModel @Inject constructor(private val library: AudiobookLibrary) : ViewModel() {
    val pager = CatalogPager(viewModelScope, library::catalogPage)
    var query by mutableStateOf("")
        private set
    var field by mutableStateOf(CatalogField.TITLE)
        private set
    var opening by mutableStateOf<CatalogEdition?>(null)
        private set
    var failed by mutableStateOf<CatalogEdition?>(null)
        private set

    private var refreshJob: Job? = null
    init { refresh(false) }

    fun updateQuery(value: String) { query = value; refresh(true) }
    fun updateField(value: CatalogField) { field = value; refresh(false) }
    private fun refresh(debounce: Boolean) {
        refreshJob?.cancel()
        pager.reset("", emptyList())
        refreshJob = viewModelScope.launch {
            if (debounce) delay(350)
            val term = query.trim()
            if (term.isNotEmpty() && library.privateSearch(term).isNotEmpty()) {
                pager.showPrivateQuery()
            } else pager.reset(term, listOf(if (term.isEmpty()) CatalogField.BROWSE else field))
        }
    }

    fun open(edition: CatalogEdition, onBook: (String) -> Unit) {
        if (opening != null) return
        opening = edition
        viewModelScope.launch {
            try {
                onBook(library.openCatalogEdition(edition).id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = edition
            } finally {
                opening = null
            }
        }
    }

    fun dismissError() { failed = null }
}

@Composable
internal fun CatalogBrowseScreen(onBack: () -> Unit, onBook: (String) -> Unit, vm: CatalogBrowseViewModel = hiltViewModel()) {
    val state by vm.pager.results.collectAsStateWithLifecycle()
    val scroll = rememberLazyListState()
    val links = LocalUriHandler.current
    var language by rememberSaveable { mutableStateOf("") }
    var chooseLanguage by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
        TextButton(onClick = onBack) { Text("Back") }
        Text("Browse LibriVox", style = MaterialTheme.typography.headlineSmall)
        OutlinedTextField(
            vm.query, vm::updateQuery, Modifier.fillMaxWidth(),
            label = { Text(if (vm.field == CatalogField.TITLE) "Title starts with" else "Author surname") }, singleLine = true,
        )
        Row {
            TextButton(onClick = { vm.updateField(if (vm.field == CatalogField.TITLE) CatalogField.AUTHOR else CatalogField.TITLE) }) {
                Text(if (vm.field == CatalogField.TITLE) "Search by author" else "Search by title")
            }
            DropdownMenuBox(language, chooseLanguage, state.editions.map { it.language }.filter(String::isNotBlank).distinct().sorted(),
                { chooseLanguage = it }, { language = it })
        }
        if (vm.opening != null) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(state = scroll, contentPadding = PaddingValues(bottom = 96.dp)) {
            catalogRows(state.copy(editions = state.editions.filter { language.isEmpty() || it.language == language }),
                onEdition = { vm.open(it, onBook) }, onMore = { vm.pager.next() },
                empty = if (language.isEmpty()) "No catalog matches" else "No matches in loaded pages")
        }
    }
    vm.failed?.let { edition ->
        AlertDialog(onDismissRequest = vm::dismissError, title = { Text("Recording unavailable in Melodify") },
            text = { Text("Open the official LibriVox project for this edition.") },
            confirmButton = { TextButton(onClick = { vm.dismissError(); links.openUri(edition.url) }) { Text("Open LibriVox") } },
            dismissButton = { TextButton(onClick = vm::dismissError) { Text("Close") } })
    }
}

@Composable
private fun DropdownMenuBox(language: String, open: Boolean, names: List<String>, onOpen: (Boolean) -> Unit, select: (String) -> Unit) {
    androidx.compose.foundation.layout.Box {
        TextButton(onClick = { onOpen(true) }, enabled = names.isNotEmpty() || language.isNotEmpty()) {
            Text(language.ifBlank { "Languages in loaded pages" })
        }
        DropdownMenu(expanded = open, onDismissRequest = { onOpen(false) }) {
            DropdownMenuItem(text = { Text("All languages") }, onClick = { select(""); onOpen(false) })
            names.forEach { name ->
                DropdownMenuItem(text = { Text(name) }, onClick = { select(name); onOpen(false) })
            }
        }
    }
}

internal fun LazyListScope.catalogRows(
    state: CatalogResults,
    onEdition: (CatalogEdition) -> Unit,
    onMore: () -> Unit,
    empty: String = "No catalog matches",
) {
    items(state.editions, key = { "librivox-${it.id}" }) { edition ->
        ListItem(
            headlineContent = { Text(edition.title) },
            supportingContent = {
                val availability = if (edition.playableInApp) "" else "On LibriVox"
                Text(listOf(edition.author, edition.language, availability).filter(String::isNotBlank).joinToString(" • "))
            },
            modifier = Modifier.clickable { onEdition(edition) },
        )
    }
    if (state.offline) item { Text("Showing saved catalog results", Modifier.padding(16.dp)) }
    if (state.loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
    if (state.error != null) item { Text(state.error, Modifier.padding(16.dp)) }
    if (!state.loading && state.error == null && state.editions.isEmpty()) item { Text(empty, Modifier.padding(16.dp)) }
    if (!state.loading && state.hasMore) item {
        TextButton(onClick = onMore) { Text(if (state.error != null) "Retry" else "Load more") }
    }
}
