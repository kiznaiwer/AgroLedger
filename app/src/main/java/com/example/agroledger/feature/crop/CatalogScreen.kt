package com.example.agroledger.feature.crop

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.agroledger.ui.theme.Spacing
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.agroledger.R
import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.validation.*
import com.example.agroledger.feature.crop.*
import com.example.agroledger.feature.productioncycle.*
import java.util.UUID

@Composable
internal fun NameDialog(editor: NameEditor) {
    val s = editor.state.collectAsStateWithLifecycle().value
    val d = s.draft ?: return
    val token = editor.session ?: return
    DirectoryNameDialog(token, d.name, when {
        d.editing -> R.string.rename
        d.parent == null -> R.string.add_crop
        else -> R.string.add_variety
    }, s.writing, s.discard, s.error,
        { editor.session === token && !editor.state.value.writing && editor.state.value.discard == s.discard },
        editor::change, editor::save, editor::close, editor::keep)
}

@Composable
internal fun DirectoryNameDialog(
    token: Any, name: String, title: Int, writing: Boolean, discard: Boolean, error: Int?,
    active: () -> Boolean, change: (String) -> Unit, save: () -> Unit, close: (Boolean) -> Unit, keep: () -> Unit,
) = key(token, discard) {
    var live by remember { mutableStateOf(true) }
    DisposableEffect(Unit) { onDispose { live = false } }
    fun ready() = live && active()
    if (discard) {
        Confirm(R.string.discard, R.string.leave, { if (ready()) close(true) }, { if (ready()) keep() })
    } else {
        AlertDialog(onDismissRequest = { if (ready()) close(false) },
            properties = DialogProperties(dismissOnBackPress = !writing, dismissOnClickOutside = !writing),
            title = { Text(str(title)) },
            text = {
                val focus = remember { FocusRequester() }
                val window = LocalWindowInfo.current
                LaunchedEffect(focus) {
                    snapshotFlow { window.isWindowFocused }.first { it }
                    if (ready()) focus.requestFocus()
                }
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(name, { if (ready()) change(it) }, Modifier.focusRequester(focus),
                        enabled = !writing, label = { Text(str(R.string.season_name)) }, singleLine = true)
                    error?.let { ErrorLabel(it) }
                    if (name.length > 32768) ErrorLabel(R.string.large)
                    Text(str(R.string.directory_scope), style = MaterialTheme.typography.bodyMedium)
                }
            },
            confirmButton = {
                TextButton({ if (ready()) save() }, enabled = !writing) { Text(str(R.string.season_save)) }
            },
            dismissButton = {
                TextButton({ if (ready()) close(false) }, enabled = !writing) { Text(str(R.string.season_cancel)) }
            })
    }
}

@Composable
internal fun Search(query: String, modifier: Modifier = Modifier, label: Int = R.string.search, change: (String) -> Unit) {
    OutlinedTextField(query, change, modifier.fillMaxWidth(), singleLine = true,
        label = { Text(str(label)) })
}

// The text belongs to the screen. Permission to edit it belongs only to this mounted field.
@Composable
internal fun ListSearch(
    query: String,
    change: (String) -> Unit,
    label: Int = R.string.search,
    count: Int? = null,
    active: () -> Boolean,
) {
    var generation by remember { mutableStateOf(Any()) }
    var revision by remember { mutableStateOf(Any()) }
    var restore by remember { mutableStateOf<Any?>(null) }
    val session = generation
    val current by rememberUpdatedState(active)
    key(session) {
        val focus = remember { FocusRequester() }
        var focused by remember { mutableStateOf(false) }
        var attached by remember { mutableStateOf(true) }
        DisposableEffect(Unit) { onDispose { attached = false } }
        fun live() = attached && session === generation && current()

        Search(query, Modifier.focusRequester(focus).onFocusChanged { focused = it.isFocused }, label) {
            if (live()) {
                // Invalidate only the old clear action, keeping the input connection across keystrokes.
                revision = Any()
                change(it)
            }
        }
        @Composable fun clearButton() {
            val edit = revision
            if (query.isNotEmpty()) key(edit) {
                TextButton({
                    if (live() && revision === edit) {
                        generation = Any()
                        restore = generation.takeIf { focused }
                        change("")
                    }
                }) { Text(str(R.string.clear_query)) }
            }
        }
        if (count == null) clearButton() else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s2)) {
                Text(str(R.string.cultures_count, count))
                clearButton()
            }
        }
        val window = LocalWindowInfo.current
        if (restore === session) LaunchedEffect(session) {
            restore = null
            if (live() && window.isWindowFocused) focus.requestFocus()
        }
    }
}

internal fun List<Pair<UUID, String>>.matching(query: String): List<Pair<UUID, String>> {
    val key = CatalogName.parse(query)?.key ?: return this
    return filter { CatalogName.parse(it.second)?.key?.contains(key) == true }
}

@Composable
internal fun DirectoryList(
    title: String, addLabel: Int, data: List<Pair<UUID, String>>, back: () -> Unit,
    add: () -> Unit, rename: (UUID, String) -> Unit, varieties: ((UUID) -> Unit)? = null,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var page by remember(back, addLabel, lifecycle) { mutableStateOf(Any()) }
    val visit = page
    val rows = remember(data, query) { data.matching(query) }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 16.dp)) {
            TextButton({ page = Any(); back() }) { Text(str(R.string.back)) }
            LazyColumn(contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(title, style = MaterialTheme.typography.titleLarge)
                        Text(str(R.string.directory_scope), style = MaterialTheme.typography.bodyMedium)
                        key(visit) {
                            ListSearch(query, { query = it }) {
                                page === visit && lifecycle.currentState == Lifecycle.State.RESUMED
                            }
                        }
                        Button(add) { Text(str(addLabel)) }
                        if (rows.isEmpty()) Text(str(if (data.isEmpty()) R.string.empty_catalog else R.string.no_matches))
                    }
                }
                items(rows, key = { it.first.toString() }) { (id, name) ->
                    HorizontalDivider()
                    if (varieties == null) {
                        TextButton({ rename(id, name) }, Modifier.fillMaxWidth()) {
                            Text(name, Modifier.weight(1f))
                            Text(str(R.string.rename), Modifier.weight(0.9f))
                        }
                    } else {
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            TextButton({ page = Any(); varieties(id) }, Modifier.weight(1f)) {
                                Text(str(R.string.varieties, name), Modifier.fillMaxWidth())
                            }
                            TextButton({ rename(id, name) }, Modifier.weight(0.9f)) { Text(str(R.string.rename)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CatalogScreen(vm: CatalogViewModel, parent: UUID?, back: () -> Unit, varieties: (UUID) -> Unit) {
    LaunchedEffect(parent) { if (vm.state.value.loading) vm.load(parent) }
    val s by vm.state.collectAsStateWithLifecycle()
    val data = s.data
    if (data == null || (parent != null && data.parent == null)) {
        Page(str(R.string.directories), back) {
            when {
                s.loading -> CircularProgressIndicator()
                s.failed -> Retry({ vm.load(parent) })
                else -> ErrorLabel(R.string.missing_crop)
            }
        }
    } else {
        DirectoryList(data.parent?.let { str(R.string.varieties, it.name) } ?: str(R.string.directories),
            if (parent == null) R.string.add_crop else R.string.add_variety, data.rows, back,
            { vm.editor.open(NameDraft(parent)) },
            { id, name -> vm.editor.open(NameDraft(parent, id, true, name)) },
            if (parent == null) varieties else null)
    }
    NameDialog(vm.editor)
}
