package com.example.agroledger.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.agroledger.R
import com.example.agroledger.feature.productioncycle.Retry
import com.example.agroledger.ui.theme.ThemeMode

@Composable
internal fun SettingsScreen(vm: ThemeViewModel, back: () -> Unit, active: () -> Boolean) {
    val state by vm.state.collectAsStateWithLifecycle()
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(back, enabled = !state.writing) { Text(str(R.string.back)) }
            Text(str(R.string.settings_title), style = MaterialTheme.typography.titleLarge)
            Text(str(R.string.theme_label), style = MaterialTheme.typography.titleMedium)
            if (state.confirmed != null) {
                Column(Modifier.selectableGroup()) {
                    for ((mode, label) in listOf(
                        ThemeMode.System to R.string.theme_system,
                        ThemeMode.Light to R.string.theme_light,
                        ThemeMode.Dark to R.string.theme_dark,
                    )) {
                        val selected = state.confirmed == mode
                        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
                            .selectable(selected, enabled = !state.writing, role = Role.RadioButton) {
                                if (active() && !selected) vm.choose(mode)
                            }, verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected, null, Modifier.padding(12.dp), enabled = !state.writing)
                            Text(str(label))
                        }
                    }
                }
            }
            when {
                state.writing -> LinearProgressIndicator(Modifier.fillMaxWidth())
                state.readFailed -> Retry({ if (active()) vm.retry() }, R.string.theme_read_error)
                state.failedChoice != null -> Retry({ if (active()) vm.retry() }, R.string.theme_write_error)
                state.confirmed == null -> Text(str(R.string.theme_loading))
            }
        }
    }
}
