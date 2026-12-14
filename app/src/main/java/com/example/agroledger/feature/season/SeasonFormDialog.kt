package com.example.agroledger.feature.season

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
) {
    var dateField by rememberSaveable(form.id.toString()) { mutableStateOf<SeasonDateField?>(null) }
    val dialogProperties = DialogProperties(
        dismissOnBackPress = !isWriting,
        dismissOnClickOutside = !isWriting,
    )
    val title = when (form.mode) {
        SeasonFormMode.CREATE -> R.string.season_create
        SeasonFormMode.EDIT -> R.string.season_edit_title
    }

    AlertDialog(
        onDismissRequest = { if (!isWriting) onAction(SeasonAction.CancelForm) },
        properties = dialogProperties,
        title = {
            Column {
                Text(stringResource(title))
                if (!form.canRestoreDraft) {
                    SeasonErrorText(
                        messageRes = R.string.season_draft_too_large,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        },
        text = {
            SeasonFormFields(
                form = form,
                isWriting = isWriting,
                mutationError = mutationError,
                onAction = onAction,
                onPickDate = { dateField = it },
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = {
            Button(onClick = { onAction(SeasonAction.SaveForm) }, enabled = !isWriting) {
                val label = if (isWriting) R.string.season_saving else R.string.season_save
                Text(stringResource(label))
            }
        },
        dismissButton = {
            TextButton(onClick = { onAction(SeasonAction.CancelForm) }, enabled = !isWriting) {
                Text(stringResource(R.string.season_cancel))
            }
        },
    )

    dateField?.let { field ->
        val selected = when (field) {
            SeasonDateField.START -> form.startDate
            SeasonDateField.END -> form.endDate
        }
        SeasonDatePickerDialog(
            field = field,
            selected = selected,
            displayed = selected ?: form.startDate,
            isWriting = isWriting,
            properties = dialogProperties,
            onDismiss = { if (!isWriting) dateField = null },
            onSelect = { date ->
                dateField = null
                onAction(
                    when (field) {
                        SeasonDateField.START -> SeasonAction.ChangeStartDate(date)
                        SeasonDateField.END -> SeasonAction.ChangeEndDate(date)
                    },
                )
            },
        )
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
        mutationError?.let { SeasonErrorText(it.messageRes()) }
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
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        val label = stringResource(labelRes)
        val dateText = date?.displayText() ?: stringResource(R.string.season_date_unset)
        Text(stringResource(R.string.season_date_field_value, label, dateText))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SeasonDatePickerDialog(
    field: SeasonDateField,
    selected: LocalDate?,
    displayed: LocalDate,
    isWriting: Boolean,
    properties: DialogProperties,
    onDismiss: () -> Unit,
    onSelect: (LocalDate) -> Unit,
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
            TextButton(onClick = onDismiss, enabled = !isWriting) {
                Text(stringResource(R.string.season_cancel))
            }
        },
    ) {
        DatePicker(
            state = state,
            showModeToggle = false,
            title = {
                Text(
                    text = stringResource(field.titleRes),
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
