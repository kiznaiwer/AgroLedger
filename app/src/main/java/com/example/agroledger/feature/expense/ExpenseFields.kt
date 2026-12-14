package com.example.agroledger.feature.expense

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.unit.dp
import com.example.agroledger.R
import com.example.agroledger.domain.model.*
import com.example.agroledger.feature.crop.Search
import com.example.agroledger.feature.crop.matching
import com.example.agroledger.feature.productioncycle.*
import com.example.agroledger.feature.season.displayText
import java.util.UUID
import androidx.compose.ui.window.DialogProperties
import com.example.agroledger.feature.season.CalendarDialog
import java.time.LocalDate

@Composable
internal fun positionName(crop: String, variety: String?) =
    str(R.string.position_name, crop, variety ?: str(R.string.no_variety))

@Composable
internal fun List<ProductionCycleDetails>.options() =
    map { it.cycle.id to positionName(it.cropName, it.varietyName) }

@Composable
internal fun ExpenseType.label() = str(when (this) {
    ExpenseType.PRODUCTION -> R.string.production_cost
    ExpenseType.SELLING -> R.string.selling_cost
})

@Composable
internal fun TypeOptions(value: ExpenseType?, enabled: Boolean, change: (ExpenseType) -> Unit) {
    Text(str(R.string.cost_type), style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ExpenseType.entries.forEach { type ->
            FilterChip(value == type, { change(type) }, enabled = enabled, label = { Text(type.label()) })
        }
    }
}

@Composable
internal fun FilterField(active: Boolean, clearLabel: Int, clear: () -> Unit, field: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { field() }
        if (active) {
            val label = str(clearLabel)
            TextButton(clear, Modifier.semantics { contentDescription = label }) {
                Text(str(R.string.clear_filter))
            }
        }
    }
}

@Composable
internal fun ExpenseChoice(label: Int, options: List<Pair<UUID, String>>, selected: UUID?,
                           placeholder: Int, enabled: Boolean = true, change: (UUID) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val current = options.find { it.first == selected }?.second
    OutlinedButton({ open = true }, Modifier.fillMaxWidth(), enabled = enabled) {
        Text(str(R.string.field, str(label), current ?: str(if (selected == null) placeholder else R.string.missing)))
    }
    if (!open || !enabled) return
    var query by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = { open = false }, confirmButton = {
        TextButton({ open = false }) { Text(str(R.string.season_cancel)) }
    }, text = {
        Column {
            Search(query) { query = it }
            val rows = remember(options, query) { options.matching(query) }
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                if (rows.isEmpty()) item { Text(str(R.string.no_matches)) }
                items(rows, key = { it.first.toString() }) { (id, name) ->
                    TextButton({ change(id); open = false }, Modifier.fillMaxWidth()) {
                        Text(name, Modifier.fillMaxWidth())
                    }
                }
            }
        }
    })
}

@Composable
internal fun DateField(label: Int, value: LocalDate?, enabled: Boolean = true, change: (LocalDate) -> Unit) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton({ open = true }, Modifier.fillMaxWidth(), enabled = enabled) {
        Text(str(R.string.field, str(label), value?.displayText() ?: str(R.string.season_date_unset)))
    }
    if (open && enabled) CalendarDialog(label, value, value ?: LocalDate.now(), false, DialogProperties(),
        { open = false }, { change(it); open = false })
}
