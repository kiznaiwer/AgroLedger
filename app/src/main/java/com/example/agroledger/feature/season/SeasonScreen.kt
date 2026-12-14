package com.example.agroledger.feature.season

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.agroledger.R
import com.example.agroledger.domain.model.Season
import com.example.agroledger.domain.model.SeasonStatus
import com.example.agroledger.domain.repository.SeasonMutationFailure
import com.example.agroledger.ui.theme.AgroLedgerTheme
import java.io.Serializable
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SeasonScreen(
    state: SeasonUiState,
    onAction: (SeasonAction) -> Unit,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
) {
    // Consume Back before NavDisplay can preview the previous entry during a write.
    BackHandler(enabled = onBack != null && state.isWriting) {}
    var pendingChange by rememberSaveable { mutableStateOf<PendingSeasonChange?>(null) }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.season_title)) },
                navigationIcon = {
                    if (onBack != null) TextButton(onBack, enabled = !state.isWriting) {
                        Text(stringResource(R.string.back))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            val canCreate = state.list is SeasonListState.Content || state.list == SeasonListState.Empty
            if (canCreate) {
                Button(
                    onClick = { onAction(SeasonAction.OpenCreate) },
                    enabled = !state.isWriting,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text(stringResource(R.string.season_create))
                }
            }

            if (canCreate && state.selectedSeasonId == null) {
                when (state.selectionLoad) {
                    SelectionLoad.LOADING -> Unit
                    SelectionLoad.READY -> Text(
                        text = stringResource(R.string.season_no_selection),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                    SelectionLoad.ERROR -> {
                        SeasonErrorText(
                            messageRes = R.string.season_selection_load_error,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        TextButton(
                            onClick = { onAction(SeasonAction.RetrySelection) },
                            enabled = !state.isWriting,
                            modifier = Modifier.padding(horizontal = 8.dp),
                        ) {
                            Text(stringResource(R.string.season_retry))
                        }
                    }
                }
            }

            if (state.form == null) {
                state.mutationError?.let {
                    SeasonErrorText(
                        messageRes = it.messageRes(),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
                if (state.isWriting) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }

            when (val list = state.list) {
                SeasonListState.Loading -> SeasonListMessage(R.string.season_loading) {
                    CircularProgressIndicator()
                }
                SeasonListState.Empty -> SeasonListMessage(R.string.season_empty)
                SeasonListState.Error -> SeasonListMessage(R.string.season_load_error) {
                    TextButton(onClick = { onAction(SeasonAction.RetryLoad) }) {
                        Text(stringResource(R.string.season_retry))
                    }
                }
                is SeasonListState.Content -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(list.seasons, key = { it.id.toString() }) { season ->
                        SeasonListItem(
                            season = season,
                            selected = state.selectedSeasonId == season.id,
                            actionsEnabled = !state.isWriting,
                            onSelect = { onAction(SeasonAction.SelectSeason(season.id)) },
                            onEdit = { onAction(SeasonAction.OpenEdit(season.id)) },
                            onComplete = {
                                pendingChange = PendingSeasonChange(season.id, SeasonChange.COMPLETE)
                            },
                            onArchive = {
                                pendingChange = PendingSeasonChange(season.id, SeasonChange.ARCHIVE)
                            },
                        )
                    }
                }
            }
        }
    }

    state.form?.let { form ->
        SeasonFormDialog(
            form = form,
            isWriting = state.isWriting,
            mutationError = state.mutationError,
            onAction = onAction,
        )
    }

    pendingChange?.let { change ->
        val list = state.list as? SeasonListState.Content
        val season = list?.seasons?.firstOrNull { it.id == change.id } ?: return@let
        AlertDialog(
            onDismissRequest = { pendingChange = null },
            title = { Text(stringResource(change.kind.titleRes)) },
            text = { Text(stringResource(change.kind.messageRes, season.name)) },
            confirmButton = {
                Button(
                    enabled = !state.isWriting,
                    onClick = {
                        pendingChange = null
                        onAction(
                            when (change.kind) {
                                SeasonChange.COMPLETE -> SeasonAction.Complete(change.id)
                                SeasonChange.ARCHIVE -> SeasonAction.Archive(change.id)
                            },
                        )
                    },
                ) {
                    Text(stringResource(change.kind.buttonRes))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingChange = null }) {
                    Text(stringResource(R.string.season_cancel))
                }
            },
        )
    }
}

private data class PendingSeasonChange(
    val id: UUID,
    val kind: SeasonChange,
) : Serializable

private enum class SeasonChange(
    @StringRes val titleRes: Int,
    @StringRes val messageRes: Int,
    @StringRes val buttonRes: Int,
) {
    COMPLETE(R.string.season_complete_title, R.string.season_complete_confirm, R.string.season_complete),
    ARCHIVE(R.string.season_archive_title, R.string.season_archive_confirm, R.string.season_archive),
}

@Composable
private fun SeasonListMessage(
    @StringRes messageRes: Int,
    action: @Composable () -> Unit = {},
) {
    Box(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(stringResource(messageRes))
            action()
        }
    }
}

@Composable
internal fun SeasonErrorText(@StringRes messageRes: Int, modifier: Modifier = Modifier) {
    Text(
        text = stringResource(messageRes),
        color = MaterialTheme.colorScheme.error,
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@StringRes
internal fun SeasonMutationError.messageRes(): Int = when (this) {
    SeasonMutationError.InvalidData -> R.string.season_error_invalid_data
    SeasonMutationError.Unexpected -> R.string.season_error_unexpected
    is SeasonMutationError.Rejected -> when (reason) {
        SeasonMutationFailure.NOT_FOUND -> R.string.season_error_not_found
        SeasonMutationFailure.UUID_CONFLICT -> R.string.season_error_uuid_conflict
        SeasonMutationFailure.ONLY_ACTIVE_SEASON_CAN_BE_COMPLETED -> R.string.season_error_complete
        SeasonMutationFailure.ONLY_COMPLETED_SEASON_CAN_BE_ARCHIVED -> R.string.season_error_archive
    }
}

@Preview(showBackground = true, locale = "ru")
@Composable
private fun SeasonListPreview() {
    val startDate = LocalDate.of(2026, 4, 1)
    val seasons = listOf(
        Season(
            UUID(0, 1), stringResource(R.string.season_preview_current), startDate, null,
            SeasonStatus.ACTIVE, null, Instant.EPOCH, Instant.EPOCH,
        ),
        Season(
            UUID(0, 2), stringResource(R.string.season_preview_previous), startDate.minusYears(1),
            startDate.minusYears(1).plusMonths(6), SeasonStatus.COMPLETED, null,
            Instant.EPOCH, Instant.EPOCH,
        ),
    )
    AgroLedgerTheme(dynamicColor = false) {
        SeasonScreen(
            state = SeasonUiState(list = SeasonListState.Content(seasons), selectedSeasonId = seasons.first().id),
            onAction = {},
        )
    }
}

@Preview(showBackground = true, locale = "ru")
@Composable
private fun SeasonEmptyPreview() {
    AgroLedgerTheme(dynamicColor = false) {
        SeasonScreen(state = SeasonUiState(list = SeasonListState.Empty), onAction = {})
    }
}
