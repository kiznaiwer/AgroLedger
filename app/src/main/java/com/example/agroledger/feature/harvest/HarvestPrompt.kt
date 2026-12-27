package com.example.agroledger.feature.harvest

import androidx.annotation.StringRes
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource as str
import com.example.agroledger.R
import com.example.agroledger.domain.repository.*
import com.example.agroledger.domain.validation.HarvestFieldError
import com.example.agroledger.feature.operation.OperationConfirm
import com.example.agroledger.feature.productioncycle.status
import com.example.agroledger.feature.season.displayText

internal fun HarvestConfirmations.accept(request: HarvestResult<*>) = when (request) {
    is HarvestResult.SeasonRequired -> copy(season = request.required)
    is HarvestResult.ReopenRequired -> copy(reopen = request.required)
    is HarvestResult.ZeroHarvestRequired -> copy(zero = request.required)
    else -> error("Expected confirmation")
}

@StringRes
internal fun harvestError(result: HarvestResult<*>): Int = when (result) {
    is HarvestResult.Failure -> when (result.reason) {
        HarvestFailure.NOT_FOUND -> R.string.missing
        HarvestFailure.UUID_CONFLICT -> R.string.harvest_duplicate
        HarvestFailure.CYCLE_NOT_FOUND -> R.string.missing_position
        HarvestFailure.SEASON_NOT_FOUND -> R.string.season_error_not_found
        HarvestFailure.CROSS_SEASON_MOVE -> R.string.harvest_same_season
        HarvestFailure.AFTER_COMPLETION -> R.string.harvest_after
        HarvestFailure.WHOLE_KG_REQUIRED -> R.string.harvest_whole_kg
        HarvestFailure.STOCK_SHORTAGE -> R.string.harvest_stock_shortage
    }
    is HarvestResult.Invalid -> when (result.error) {
        HarvestFieldError.NON_POSITIVE_WEIGHT -> R.string.harvest_positive
        HarvestFieldError.FUTURE_DATE -> R.string.harvest_future
        HarvestFieldError.BEFORE_LAST_HARVEST -> R.string.harvest_before
    }
    else -> R.string.season_error_unexpected
}

@Composable
internal fun HarvestPrompt(request: HarvestResult<*>, seasonName: String, confirm: () -> Unit, cancel: () -> Unit) {
    when (request) {
        is HarvestResult.SeasonRequired ->
            OperationConfirm(R.string.harvest_closed, R.string.accept, confirm, cancel) {
                Text(status(seasonName, request.required.status))
            }
        is HarvestResult.ReopenRequired ->
            OperationConfirm(R.string.details_reopen_title, R.string.harvest_resume_save, confirm, cancel) {
                Text(str(R.string.harvest_reopen_message, requireNotNull(request.required.cycle.harvestCompletedOn).displayText(),
                    request.required.input.date.displayText()))
            }
        is HarvestResult.ZeroHarvestRequired ->
            OperationConfirm(R.string.harvest_zero, R.string.accept, confirm, cancel) {
                when (val reason = request.required) {
                    is ZeroHarvestConfirmation.Complete -> Text(str(R.string.harvest_complete_zero, reason.date.displayText()))
                    is ZeroHarvestConfirmation.RemoveLast -> Text(str(if (reason.moveTo == null)
                        R.string.harvest_delete_zero else R.string.harvest_move_zero))
                }
                Text(str(R.string.harvest_loss))
            }
        else -> error("Expected confirmation")
    }
}
