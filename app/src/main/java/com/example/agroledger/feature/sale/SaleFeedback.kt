package com.example.agroledger.feature.sale

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource as str
import com.example.agroledger.R
import com.example.agroledger.domain.model.SaleAmount
import com.example.agroledger.domain.repository.SaleFailure
import com.example.agroledger.domain.validation.*
import com.example.agroledger.feature.expense.positionName
import com.example.agroledger.feature.operation.OperationConfirm
import com.example.agroledger.feature.productioncycle.money
import com.example.agroledger.feature.productioncycle.status
import com.example.agroledger.feature.season.displayText
import com.example.agroledger.ui.components.FieldMessage
import com.example.agroledger.ui.components.Metric
import com.example.agroledger.ui.formatting.formatMass

internal fun MassError.message(unit: MassUnit) = when (this) {
    MassError.EMPTY -> R.string.sale_required
    MassError.ZERO -> R.string.harvest_positive
    MassError.NEGATIVE -> R.string.harvest_negative
    MassError.OVERFLOW -> R.string.harvest_overflow
    MassError.FORMAT -> if (unit == MassUnit.KILOGRAM) R.string.harvest_format_kg else R.string.harvest_format_t
    MassError.PRECISION -> if (unit == MassUnit.KILOGRAM) R.string.harvest_whole_kg else R.string.harvest_precision_t
}

internal fun SalePrice.message(): Int? = when (this) {
    is SalePrice.Valid -> null
    SalePrice.Zero -> R.string.sale_price_positive
    is SalePrice.Invalid -> when (error) {
        MoneyError.EMPTY, MoneyError.NEGATIVE -> R.string.sale_price_positive
        MoneyError.PRECISION -> R.string.money_precision
        MoneyError.OVERFLOW -> R.string.sale_price_overflow
        MoneyError.FORMAT -> R.string.sale_price_format
    }
}

@Composable
private fun SaleDecision.Rejected.message(): String = when (this) {
    SaleDecision.FutureDate -> str(R.string.sale_future)
    SaleDecision.NonPositivePrice -> str(R.string.sale_price_positive)
    is SaleDecision.InsufficientStock -> str(R.string.sale_shortage, formatMass(missingGrams))
    is SaleDecision.NoStock -> str(R.string.sale_no_stock)
    is SaleDecision.WeightOverflow -> str(R.string.sale_weight_overflow)
    is SaleDecision.InvalidStock -> str(R.string.sale_invalid_stock)
    is SaleDecision.InvalidAmount -> str(when (reason) {
        SaleAmount.Error.ZeroAmount -> R.string.sale_zero
        SaleAmount.Error.AmountOverflow -> R.string.sale_amount_overflow
        SaleAmount.Error.NonPositivePrice -> R.string.sale_price_positive
        SaleAmount.Error.NonPositiveWeight -> R.string.harvest_positive
    })
}

@Composable
internal fun SaleFeedback(s: SaleFormState) {
    val message = when (val problem = s.problem) {
        is SaleProblem.Invalid -> problem.reason.message()
        is SaleProblem.Failure -> str(when (problem.reason) {
            SaleFailure.NOT_FOUND -> R.string.sale_missing
            SaleFailure.CYCLE_NOT_FOUND -> R.string.sale_changed
            SaleFailure.SEASON_NOT_FOUND -> R.string.sale_season_missing
            SaleFailure.UUID_CONFLICT -> R.string.sale_duplicate
            SaleFailure.STALE_REVISION -> R.string.sale_conflict
            SaleFailure.REVISION_LIMIT -> R.string.sale_revision_limit
        })
        SaleProblem.ContextChanged -> str(R.string.sale_context)
        SaleProblem.Unexpected -> str(R.string.season_error_unexpected)
        null -> if (s.preview?.futureDate == true) str(R.string.sale_future)
            else (s.preview?.decision as? SaleDecision.Rejected)?.message()
    }
    if (message != null) FieldMessage(message, isError = true)
}

@Composable
internal fun QuoteMetrics(quote: SaleQuote) {
    Metric(str(R.string.sale_mass), formatMass(quote.weightGrams))
    Metric(str(R.string.sale_amount), money(quote.amountKopecks.toBigInteger()))
}

@Composable
internal fun SaleDialog(s: SaleFormState, prompt: SalePrompt, accept: () -> Unit, cancel: () -> Unit) {
    when (prompt) {
        is SalePrompt.Discard -> OperationConfirm(R.string.discard, R.string.leave, accept, cancel)
        is SalePrompt.Reload -> OperationConfirm(R.string.reload_expense_question, R.string.reload_expense, accept, cancel) {
            Text(str(R.string.sale_reload))
        }
        is SalePrompt.Delete -> OperationConfirm(R.string.sale_delete_question, R.string.delete_action, accept, cancel) {
            val row = prompt.saved.source
            val sale = prompt.saved.entry.sale
            Text(status(row.seasonName, row.seasonStatus))
            Text(positionName(row.cropName, row.varietyName))
            Text(str(R.string.field, str(R.string.sale_date), sale.date.displayText()))
            QuoteMetrics(sale.quote())
        }
        is SalePrompt.Season -> OperationConfirm(R.string.confirm, R.string.sale_agree, accept, cancel) {
            Text(str(R.string.sale_consent))
            for (required in prompt.consent.required) {
                val name = s.seasons.firstOrNull { it.id == required.seasonId }?.name
                Text(status(name ?: required.seasonId.toString(), required.status))
            }
            QuoteMetrics(prompt.consent.quote)
        }
    }
}
