package com.example.agroledger.feature.season

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.agroledger.R
import kotlinx.coroutines.flow.first
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SeasonPicker(
    vm: SeasonViewModel,
    active: () -> Boolean,
    manage: () -> Unit,
    dismiss: () -> Unit,
    started: (UUID) -> Unit,
) {
    val state = vm.uiState.collectAsStateWithLifecycle().value
    var expanded by remember { mutableStateOf(false) }
    // A selectable node can dispatch its latest lambda through an older semantics action.
    // Replace the nodes and retire their handlers when the observed choice changes.
    val context = remember(state.selectedSeasonId, state.selectionLoad, state.retrySelectionId, state.pendingSelectionId) { Any() }
    val latest = rememberUpdatedState(context)
    fun ready() = active() && !vm.uiState.value.isWriting
    fun send(action: SeasonAction) {
        if (latest.value !== context || !ready()) return
        if (action is SeasonAction.SelectSeason) {
            val current = vm.uiState.value
            if (current.writesBlocked || current.retrySelectionId != state.retrySelectionId ||
                current.rows.none { it.id == action.id } || current.selectedSeasonId != state.selectedSeasonId ||
                current.selectionLoad != state.selectionLoad) return
            if (current.selectedSeasonId == action.id) {
                dismiss()
                return
            }
            started(action.id)
        }
        vm.onAction(action)
    }

    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true,
        confirmValueChange = { it != SheetValue.Hidden || !vm.uiState.value.isWriting })
    ModalBottomSheet(onDismissRequest = { if (ready()) dismiss() }, sheetState = sheet,
        sheetGesturesEnabled = !state.isWriting,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = !state.isWriting)) {
        val first = remember { FocusRequester() }
        val last = remember { FocusRequester() }
        val window = LocalWindowInfo.current
        LaunchedEffect(sheet) {
            snapshotFlow { window.isWindowFocused && sheet.isVisible }.first { it }
            if (ready()) first.requestFocus()
        }
        Column(Modifier.padding(horizontal = 16.dp)) {
            TextButton({ if (ready() && !vm.uiState.value.writesBlocked) manage() },
                seasonTarget.focusProperties { previous = last }.focusRequester(first), enabled = !state.writesBlocked) {
                Text(str(R.string.manage_seasons))
            }
            key(context) {
                LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        Text(str(R.string.pick_season), style = MaterialTheme.typography.titleLarge)
                        SeasonMessages(state) { send(it) }
                        if (state.list == SeasonListState.Empty) Text(str(R.string.season_empty))
                    }
                    seasonGroups(state, expanded, { expanded = !expanded }) { season ->
                        SeasonListItem(season, state.selectedSeasonId == season.id, !state.writesBlocked,
                            { send(SeasonAction.SelectSeason(season.id)) })
                    }
                }
            }
            TextButton({ if (ready()) dismiss() },
                seasonTarget.focusProperties { next = first }.focusRequester(last), enabled = !state.isWriting) {
                Text(str(R.string.season_cancel))
            }
        }
    }
}
