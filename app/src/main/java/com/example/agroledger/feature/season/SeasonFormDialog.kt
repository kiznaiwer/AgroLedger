package com.example.agroledger.feature.season

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.remember
import com.example.agroledger.feature.productioncycle.Confirm
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.example.agroledger.R
import com.example.agroledger.domain.validation.SeasonFieldError
import com.example.agroledger.ui.theme.AgroLedgerTheme
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

@Composable
internal fun SeasonFormDialog(
    form: SeasonFormState,
    isWriting: Boolean,
    mutationError: SeasonMutationError?,
    onAction: (SeasonAction) -> Unit,
    dirty: () -> Boolean = { false },
    active: () -> Boolean = { !isWriting },
) {
    var dateField by remember { mutableStateOf<SeasonDateField?>(null) }
    var discard by remember { mutableStateOf<Any?>(null) }
    fun leave() {
        if (!active() || dateField != null || discard != null) return
        if (dirty()) discard = Any() else onAction(SeasonAction.CancelForm)
    }

    BackHandler { leave() }
    Surface(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 16.dp)) {
            // With the IME open in landscape keep the whole form reachable in one scroll.
            val compact = maxHeight < 240.dp
            Column(if (compact) Modifier.verticalScroll(rememberScrollState()) else Modifier.fillMaxSize()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton({ leave() }, seasonTarget, enabled = !isWriting) { Text(stringResource(R.string.back)) }
                    Text(stringResource(if (form.mode == SeasonFormMode.CREATE) R.string.season_create
                        else R.string.season_edit_title), Modifier.padding(vertical = 8.dp),
                        style = MaterialTheme.typography.titleLarge)
                }
                SeasonFormFields(form, isWriting, mutationError, {
                    if (active() && discard == null && dateField == null) onAction(it)
                }, {
                    if (active() && discard == null && dateField == null) dateField = it
                }, if (compact) Modifier else Modifier.weight(1f).verticalScroll(rememberScrollState()))
                Button({
                    if (active() && discard == null && dateField == null) onAction(SeasonAction.SaveForm)
                }, Modifier.fillMaxWidth().padding(vertical = 8.dp).then(seasonTarget), enabled = !isWriting) {
                    Text(stringResource(if (isWriting) R.string.season_saving else R.string.season_save))
                }
            }
        }
    }

    discard?.let { token ->
        Confirm(R.string.discard, R.string.leave, {
            if (active() && discard === token) {
                discard = null
                onAction(SeasonAction.CancelForm)
            }
        }, { if (discard === token) discard = null })
    }
    dateField?.let { field ->
        val selected = if (field == SeasonDateField.START) form.startDate else form.endDate
        var live by remember(field) { mutableStateOf(true) }
        androidx.compose.runtime.DisposableEffect(field) { onDispose { live = false } }
        CalendarDialog(field.titleRes, selected, selected ?: form.startDate, isWriting,
            DialogProperties(dismissOnBackPress = !isWriting, dismissOnClickOutside = !isWriting),
            { if (active() && live && dateField == field) dateField = null },
            { date ->
                if (active() && live && dateField == field) {
                    dateField = null
                    onAction(if (field == SeasonDateField.START) SeasonAction.ChangeStartDate(date)
                        else SeasonAction.ChangeEndDate(date))
                }
            })
    }
}

@Composable
private fun SeasonFormFields(
    form: SeasonFormState,
    isWriting: Boolean,
    mutationError: SeasonMutationError?,
    onAction: (SeasonAction) -> Unit,
    onPickDate: (SeasonDateField) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        var more by rememberSaveable { mutableStateOf(form.endDate != null || form.description != null) }
        if (!form.canRestoreDraft) SeasonErrorText(R.string.season_draft_too_large)
        mutationError?.let { SeasonErrorText(it.messageRes()) }
        val nameError = form.nameError
        OutlinedTextField(
            value = form.name,
            onValueChange = { onAction(SeasonAction.ChangeName(it)) },
            modifier = Modifier.fillMaxWidth(),
            enabled = !isWriting,
            singleLine = true,
            label = { Text(stringResource(R.string.season_name)) },
            isError = nameError != null,
            supportingText = if (nameError != null) {
                { SeasonErrorText(nameError.messageRes()) }
            } else {
                null
            },
        )

        SeasonDateButton(
            labelRes = R.string.season_start_date,
            date = form.startDate,
            enabled = !isWriting,
            onClick = { onPickDate(SeasonDateField.START) },
        )
        val expanded = more || form.endDateError != null
        TextButton({ more = !expanded }, seasonTarget, enabled = !isWriting && form.endDateError == null) {
            Text(stringResource(if (expanded) R.string.season_less else R.string.season_extra))
        }
        if (!expanded) return@Column
        Column {
            SeasonDateButton(
                labelRes = R.string.season_end_date,
                date = form.endDate,
                enabled = !isWriting,
                onClick = { onPickDate(SeasonDateField.END) },
            )
            form.endDateError?.let { SeasonErrorText(it.messageRes()) }
            if (form.endDate != null) {
                TextButton(
                    onClick = { onAction(SeasonAction.ChangeEndDate(null)) },
                    modifier = seasonTarget,
                    enabled = !isWriting,
                ) {
                    Text(stringResource(R.string.season_clear_end_date))
                }
            }
        }

        OutlinedTextField(
            value = form.description.orEmpty(),
            onValueChange = { onAction(SeasonAction.ChangeDescription(it.ifEmpty { null })) },
            modifier = Modifier.fillMaxWidth(),
            enabled = !isWriting,
            label = { Text(stringResource(R.string.season_description)) },
            maxLines = 4,
        )
    }
}

private enum class SeasonDateField(@StringRes val titleRes: Int) {
    START(R.string.season_start_date),
    END(R.string.season_end_date_picker),
}

@Composable
private fun SeasonDateButton(
    @StringRes labelRes: Int,
    date: LocalDate?,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = seasonTarget.fillMaxWidth()) {
        val label = stringResource(labelRes)
        val dateText = date?.displayText() ?: stringResource(R.string.season_date_unset)
        Text(stringResource(R.string.season_date_field_value, label, dateText))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CalendarDialog(
    @StringRes titleRes: Int,
    selected: LocalDate?,
    displayed: LocalDate,
    isWriting: Boolean,
    properties: DialogProperties,
    onDismiss: () -> Unit,
    onSelect: (LocalDate) -> Unit,
    cancelModifier: @Composable () -> Modifier = { Modifier },
) {
    val defaultYears = DatePickerDefaults.YearRange
    val state = rememberDatePickerState(
        initialSelectedDateMillis = selected?.toPickerMillis(),
        initialDisplayedMonthMillis = displayed.toPickerMillis(),
        yearRange = minOf(defaultYears.first, displayed.year)..maxOf(defaultYears.last, displayed.year),
    )

    DatePickerDialog(
        onDismissRequest = onDismiss,
        properties = properties,
        confirmButton = {
            TextButton(
                enabled = !isWriting && state.selectedDateMillis != null,
                onClick = { state.selectedDateMillis?.let { onSelect(it.toPickerDate()) } },
            ) {
                Text(stringResource(R.string.season_choose_date))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = cancelModifier(), enabled = !isWriting) {
                Text(stringResource(R.string.season_cancel))
            }
        },
    ) {
        DatePicker(
            state = state,
            showModeToggle = false,
            title = {
                Text(
                    text = stringResource(titleRes),
                    modifier = Modifier.padding(start = 24.dp, top = 16.dp, end = 24.dp),
                    style = MaterialTheme.typography.labelLarge,
                )
            },
            headline = {
                Text(
                    text = state.selectedDateMillis?.toPickerDate()?.displayText()
                        ?: stringResource(R.string.season_date_unset),
                    modifier = Modifier.padding(horizontal = 24.dp),
                    style = MaterialTheme.typography.headlineSmall,
                )
            },
        )
    }
}

private fun LocalDate.toPickerMillis(): Long =
    atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

private fun Long.toPickerDate(): LocalDate =
    Instant.ofEpochMilli(this).atOffset(ZoneOffset.UTC).toLocalDate()

@StringRes
private fun SeasonFieldError.messageRes(): Int = when (this) {
    SeasonFieldError.NAME_BLANK -> R.string.season_error_name_blank
    SeasonFieldError.END_DATE_BEFORE_START_DATE -> R.string.season_error_date_range
}

@Preview(showBackground = true, locale = "ru")
@Composable
private fun SeasonFormPreview() {
    AgroLedgerTheme(dynamicColor = false) {
        Surface {
            SeasonFormFields(
                form = SeasonFormState(
                    id = UUID(0, 1),
                    mode = SeasonFormMode.CREATE,
                    startDate = LocalDate.of(2026, 4, 1),
                    nameError = SeasonFieldError.NAME_BLANK,
                ),
                isWriting = false,
                mutationError = null,
                onAction = {},
                onPickDate = {},
                modifier = Modifier.padding(24.dp),
            )
        }
    }
}
