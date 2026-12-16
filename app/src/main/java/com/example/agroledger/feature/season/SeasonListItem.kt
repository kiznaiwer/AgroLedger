package com.example.agroledger.feature.season

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.agroledger.R
import com.example.agroledger.ui.theme.Spacing
import com.example.agroledger.domain.model.Season
import com.example.agroledger.domain.model.SeasonStatus
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

internal val seasonTarget = Modifier.sizeIn(minWidth = Spacing.touchTarget, minHeight = Spacing.touchTarget)

internal fun LazyListScope.seasonGroups(
    state: SeasonUiState,
    expanded: Boolean,
    toggle: () -> Unit,
    row: @Composable (Season) -> Unit,
) {
    for ((status, heading) in listOf(
        SeasonStatus.ACTIVE to R.string.season_active_group,
        SeasonStatus.COMPLETED to R.string.season_done_group,
        SeasonStatus.ARCHIVED to R.string.season_archived_group,
    )) {
        val group = state.rows.filter { it.status == status }
        if (group.isEmpty()) continue
        val archive = status == SeasonStatus.ARCHIVED
        item(status.name) {
            if (archive) {
                TextButton(toggle, seasonTarget, enabled = !state.isWriting) {
                    Text(str(heading, group.size) + if (expanded) " ▴" else " ▾")
                }
            } else Text(str(heading), style = MaterialTheme.typography.titleMedium)
        }
        items(group.filter { !archive || expanded || it.id == state.selectedSeasonId },
            key = { it.id.toString() }) { row(it) }
    }
}

@Composable
internal fun SeasonListItem(
    season: Season,
    current: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
    choiceKey: Any? = null,
    actions: (@Composable () -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val target = if (actions == null) modifier.selectable(current, enabled = enabled,
        role = Role.RadioButton, onClick = onSelect) else modifier.semantics { selected = current }
    Surface(target.fillMaxWidth().heightIn(min = Spacing.touchTarget), shape = MaterialTheme.shapes.medium,
        color = if (current) colors.primaryContainer else colors.surfaceContainer) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(season.name, style = MaterialTheme.typography.titleMedium)
            Text(str(when (season.status) {
                SeasonStatus.ACTIVE -> R.string.season_status_active
                SeasonStatus.COMPLETED -> R.string.season_status_completed
                SeasonStatus.ARCHIVED -> R.string.season_status_archived
            }))
            if (current) Text(str(R.string.season_selected), style = MaterialTheme.typography.labelLarge)
            if (actions != null) {
                Text(season.endDate?.let { str(R.string.season_date_range, season.startDate.displayText(), it.displayText()) }
                    ?: str(R.string.season_date_from, season.startDate.displayText()))
                season.description?.let { Text(it) }
                FlowRow {
                    if (!current) key(choiceKey) {
                        TextButton(onSelect, seasonTarget, enabled = enabled) { Text(str(R.string.season_select)) }
                    }
                    actions()
                }
            }
        }
    }
}

private val seasonDateFormatter = DateTimeFormatter.ofPattern("dd.MM.uuuu", Locale.ROOT)

internal fun LocalDate.displayText(): String = format(seasonDateFormatter)
