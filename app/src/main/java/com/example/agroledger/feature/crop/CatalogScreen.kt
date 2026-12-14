package com.example.agroledger.feature.crop

import androidx.activity.compose.BackHandler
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
    val s by editor.state.collectAsStateWithLifecycle()
    val d = s.draft ?: return
    if (s.discard) {
        Confirm(R.string.discard, R.string.leave, { editor.close(true) }, editor::keep)
        return
    }
    AlertDialog(onDismissRequest = { editor.close() },
        title = { Text(str(when {
            d.editing -> R.string.rename
            d.parent == null -> R.string.add_crop
            else -> R.string.add_variety
        })) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(d.name, editor::change, enabled = !s.writing,
                    label = { Text(str(R.string.season_name)) }, singleLine = true)
                s.error?.let { ErrorLabel(it) }
                if (d.name.length > 32768) ErrorLabel(R.string.large)
            }
        },
        confirmButton = { TextButton(editor::save, enabled = !s.writing) { Text(str(R.string.season_save)) } },
        dismissButton = { TextButton({ editor.close() }, enabled = !s.writing) { Text(str(R.string.season_cancel)) } })
}

@Composable
internal fun Search(query: String, change: (String) -> Unit) {
    OutlinedTextField(query, change, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(str(R.string.search)) })
}

internal fun List<Pair<UUID, String>>.matching(query: String): List<Pair<UUID, String>> {
    val key = CatalogName.parse(query)?.key ?: return this
    return filter { CatalogName.parse(it.second)?.key?.contains(key) == true }
}

@Composable
fun CatalogScreen(vm: CatalogViewModel, parent: UUID?, back: () -> Unit, varieties: (UUID) -> Unit) {
    LaunchedEffect(parent) { vm.load(parent) }
    val s by vm.state.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    val data = s.data
    Page(data?.parent?.let { str(R.string.varieties, it.name) } ?: str(R.string.directories), back) {
        when {
            s.loading -> CircularProgressIndicator()
            s.failed -> Retry({ vm.load(parent) })
            data == null || (parent != null && data.parent == null) -> ErrorLabel(R.string.missing_crop)
            else -> {
                val rows = remember(data, query) { data.rows.matching(query) }
                Search(query) { query = it }
                LazyColumn(contentPadding = PaddingValues(bottom = 12.dp)) {
                    item {
                        Button({ vm.editor.open(NameDraft(parent)) }) {
                            Text(str(if (parent == null) R.string.add_crop else R.string.add_variety))
                        }
                        if (rows.isEmpty()) Text(str(if (data.rows.isEmpty()) R.string.empty_catalog else R.string.no_matches))
                    }
                    items(rows, key = { it.first.toString() }) { (id, name) ->
                        HorizontalDivider()
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            if (parent == null) TextButton({ varieties(id) }, Modifier.weight(1f)) {
                                Text(str(R.string.varieties, name), Modifier.fillMaxWidth())
                            } else Text(name, Modifier.weight(1f))
                            TextButton({ vm.editor.open(NameDraft(parent, id, true, name)) }, Modifier.weight(0.9f)) {
                                Text(str(R.string.rename))
                            }
                        }
                    }
                }
            }
        }
    }
    NameDialog(vm.editor)
}
