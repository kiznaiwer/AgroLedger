package com.example.agroledger.feature.season

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.agroledger.R
import com.example.agroledger.domain.model.Season
import com.example.agroledger.domain.model.SeasonStatus
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SeasonListItem(
    season: Season,
    selected: Boolean,
    actionsEnabled: Boolean,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
    onComplete: () -> Unit,
    onArchive: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = if (selected) {
        CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
    } else {
        CardDefaults.cardColors()
    }
    Card(modifier = modifier.fillMaxWidth(), colors = colors) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(season.name, style = MaterialTheme.typography.titleMedium)
            val dateText = season.endDate?.let { endDate ->
                stringResource(R.string.season_date_range, season.startDate.displayText(), endDate.displayText())
            } ?: stringResource(R.string.season_date_from, season.startDate.displayText())
            Text(dateText, style = MaterialTheme.typography.bodyMedium)
            val statusRes = when (season.status) {
                SeasonStatus.ACTIVE -> R.string.season_status_active
                SeasonStatus.COMPLETED -> R.string.season_status_completed
                SeasonStatus.ARCHIVED -> R.string.season_status_archived
            }
            Text(
                text = stringResource(statusRes),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (selected) {
                Text(
                    text = stringResource(R.string.season_selected),
                    style = MaterialTheme.typography.labelLarge,
                )
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!selected) {
                    TextButton(onClick = onSelect, enabled = actionsEnabled) {
                        Text(stringResource(R.string.season_select))
                    }
                }
                TextButton(onClick = onEdit, enabled = actionsEnabled) {
                    Text(stringResource(R.string.season_edit))
                }
                when (season.status) {
                    SeasonStatus.ACTIVE -> TextButton(onClick = onComplete, enabled = actionsEnabled) {
                        Text(stringResource(R.string.season_complete))
                    }
                    SeasonStatus.COMPLETED -> TextButton(onClick = onArchive, enabled = actionsEnabled) {
                        Text(stringResource(R.string.season_archive))
                    }
                    SeasonStatus.ARCHIVED -> Unit
                }
            }
        }
    }
}

private val seasonDateFormatter = DateTimeFormatter.ofPattern("dd.MM.uuuu", Locale.ROOT)

internal fun LocalDate.displayText(): String = format(seasonDateFormatter)
