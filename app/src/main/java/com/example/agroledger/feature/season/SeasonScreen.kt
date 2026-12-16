package com.example.agroledger.feature.season

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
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

@Composable
fun SeasonScreen(
    state: SeasonUiState,
    onAction: (SeasonAction) -> Unit,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    current: () -> SeasonUiState = { state },
    active: () -> Boolean = { true },
) {
    var alive by remember { mutableStateOf(true) }
    DisposableEffect(Unit) { onDispose { alive = false } }
    fun ready() = alive && active() && !current().isWriting
    val form = state.form
    if (form != null) {
        key(state.formSession) {
            fun ownsForm() = ready() && current().formSession === state.formSession && current().form != null
            SeasonFormDialog(form, state.isWriting, state.mutationError,
                { if (ownsForm()) onAction(it) }, { current().dirty }) { ownsForm() }
        }
        return
    }

    val created = state.createdId
    var pending by rememberSaveable { mutableStateOf<PendingSeasonChange?>(null) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf<SeasonMenu?>(null) }
    LaunchedEffect(state.list) { menu?.let { if (it.season !in state.rows) menu = null } }
    fun ownsList() = ready() && current().form == null && current().createdId == created
    // Invalidate even a round trip A → B → A without replacing the Visit or scrolling the list.
    val choice = remember(state.selectedSeasonId, state.selectionLoad, created, state.retrySelectionId, state.pendingSelectionId) { Any() }
    var choiceActive by remember(choice) { mutableStateOf(true) }
    DisposableEffect(choice) { onDispose { choiceActive = false } }
    fun send(action: SeasonAction) {
        if (!choiceActive || current().pendingSelectionId != state.pendingSelectionId ||
            current().retrySelectionId != state.retrySelectionId) return
        if (action is SeasonAction.SelectSeason && (
                current().selectedSeasonId != state.selectedSeasonId ||
                current().selectionLoad != state.selectionLoad)) return
        if (ownsList() && pending == null && menu == null) onAction(action)
    }
    fun leave() {
        if (!ownsList() || pending != null || menu != null) return
        if (created != null) onAction(SeasonAction.Later) else onBack?.invoke()
    }
    BackHandler(enabled = onBack != null) { leave() }
    Surface(modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().padding(horizontal = 16.dp)) {
            FlowRow {
                if (onBack != null) TextButton({ leave() }, seasonTarget, enabled = !state.isWriting) {
                    Text(stringResource(R.string.back))
                }
                Text(stringResource(if (created == null) R.string.season_title else R.string.season_created),
                    Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.titleLarge)
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 12.dp)) {
                item { key(choice) { SeasonMessages(state) { send(it) } } }
                if (created != null) {
                    item {
                        val row = state.rows.find { it.id == created }
                        if (row != null) Text(row.name, style = MaterialTheme.typography.titleMedium)
                        else if (state.list != SeasonListState.Error) Text(stringResource(R.string.season_wait))
                        if (state.retrySelectionId == null && state.pendingSelectionId == null) key(choice) {
                            Button({ send(SeasonAction.SelectSeason(created)) }, seasonTarget.fillMaxWidth(),
                                enabled = row != null && !state.isWriting) { Text(stringResource(R.string.season_begin)) }
                        }
                        TextButton({ leave() }, seasonTarget, enabled = !state.isWriting) { Text(stringResource(R.string.season_later)) }
                    }
                } else {
                    if (state.list == SeasonListState.Empty) item { Text(stringResource(R.string.season_empty)) }
                    seasonGroups(state, expanded, { expanded = !expanded }) { season ->
                        fun valid() = ownsList() && !current().writesBlocked && pending == null && current().rows.contains(season)
                        SeasonListItem(season, state.selectedSeasonId == season.id, !state.writesBlocked,
                            { if (valid()) send(SeasonAction.SelectSeason(season.id)) }, choiceKey = choice) {
                            Box {
                                TextButton({ if (valid() && menu == null) menu = SeasonMenu(season) }, seasonTarget, enabled = !state.writesBlocked) {
                                    Text(stringResource(R.string.season_actions, season.name))
                                }
                                val opening = menu
                                DropdownMenu(opening?.season == season, { if (menu === opening) menu = null }) {
                                    fun choose(block: () -> Unit) {
                                        if (valid() && opening != null && menu === opening) {
                                            menu = null
                                            block()
                                        }
                                    }
                                    DropdownMenuItem({ Text(stringResource(R.string.season_edit)) },
                                        { choose { send(SeasonAction.OpenEdit(season.id)) } })
                                    val kind = when (season.status) {
                                        SeasonStatus.ACTIVE -> SeasonChange.COMPLETE
                                        SeasonStatus.COMPLETED -> SeasonChange.ARCHIVE
                                        SeasonStatus.ARCHIVED -> null
                                    }
                                    if (kind != null) DropdownMenuItem({ Text(stringResource(kind.buttonRes)) },
                                        { choose { pending = PendingSeasonChange(season.id, kind) } })
                                }
                            }
                        }
                    }
                }
            }
            if (created == null) Button({ send(SeasonAction.OpenCreate) },
                Modifier.fillMaxWidth().padding(vertical = 8.dp).then(seasonTarget), enabled = !state.writesBlocked) {
                Text(stringResource(R.string.season_create))
            }
        }
    }
    pending?.let { change ->
        val season = state.rows.find { it.id == change.id }
        val required = if (change.kind == SeasonChange.COMPLETE) SeasonStatus.ACTIVE else SeasonStatus.COMPLETED
        if (season?.status != required) {
            if (state.list != SeasonListState.Loading) {
                LaunchedEffect(change) { if (pending === change) pending = null }
            }
            return@let
        }
        fun cancel() { if (pending === change) pending = null }
        key(change, season.name) {
            AlertDialog(onDismissRequest = { cancel() },
                title = { Text(stringResource(change.kind.titleRes)) },
                text = { Text(stringResource(change.kind.messageRes, season.name) + " " +
                    stringResource(R.string.season_independent)) },
                confirmButton = {
                    Button({
                        if (pending === change && ownsList() && current().rows.contains(season)) {
                            pending = null
                            onAction(if (change.kind == SeasonChange.COMPLETE) SeasonAction.Complete(change.id)
                                else SeasonAction.Archive(change.id))
                        }
                    }, seasonTarget, enabled = !state.isWriting) { Text(stringResource(change.kind.buttonRes)) }
                },
                dismissButton = { TextButton({ cancel() }, seasonTarget) { Text(stringResource(R.string.season_cancel)) } })
        }
    }
}

@Composable
internal fun SeasonMessages(state: SeasonUiState, send: (SeasonAction) -> Unit) {
    if (state.isWriting || state.list == SeasonListState.Loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    val awaiting = state.pendingSelectionId != null
    if (awaiting) Text(stringResource(R.string.season_pending_choice))
    if (state.list == SeasonListState.Error) {
        SeasonErrorText(R.string.season_load_error)
        TextButton({ send(SeasonAction.RetryLoad) }, seasonTarget) { Text(stringResource(R.string.season_retry)) }
    }
    if (state.selectionLoad == SelectionLoad.ERROR) {
        SeasonErrorText(R.string.season_selection_load_error)
        TextButton({ send(SeasonAction.RetrySelection) }, seasonTarget) {
            Text(stringResource(if (awaiting) R.string.season_retry_read else R.string.season_retry))
        }
    }
    val failed = state.retrySelectionId
    if (failed != null) {
        SeasonErrorText(R.string.season_choice_failed)
        TextButton({ send(SeasonAction.SelectSeason(failed)) }, seasonTarget, enabled = state.rows.any { it.id == failed }) {
            Text(stringResource(R.string.retry_choice))
        }
    } else state.mutationError?.let { SeasonErrorText(it.messageRes()) }
}

private class SeasonMenu(val season: Season)

private class PendingSeasonChange(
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
