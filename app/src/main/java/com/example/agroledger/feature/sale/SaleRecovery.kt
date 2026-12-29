package com.example.agroledger.feature.sale

import com.example.agroledger.domain.model.Sale
import com.example.agroledger.domain.model.SaleAmount
import com.example.agroledger.domain.model.SaleCalculator
import com.example.agroledger.domain.repository.SaleInput
import com.example.agroledger.domain.repository.SaleRecord
import com.example.agroledger.domain.repository.SaleVersion
import com.example.agroledger.domain.validation.SaleQuote
import java.io.Serializable
import java.security.MessageDigest
import java.time.LocalDate
import java.util.UUID

internal data class SaleRoute(val mode: SaleMode, val owner: UUID) : Serializable

internal data class SaleSnapshot(
    val route: SaleRoute,
    val id: UUID,
    val draft: SaleDraft?,
    val attempt: CreateAttempt? = null,
    val outcome: SaleOutcome? = null,
    val conflict: Boolean = false,
    val baseline: QuoteBaseline? = null,
) : Serializable

// Historical values for comparison only. Live stock and permissions must be read again.
internal data class QuoteBaseline(
    val draftId: UUID, val source: SaleSource, val grams: Long, val price: Long,
) : Serializable {
    fun restore(draft: SaleDraft?): SaleQuote? {
        if (draft == null || !draft.all || draft.id != draftId || draft.target != source ||
            draft.season != source.season) return null
        val amount = SaleCalculator.calculate(grams, price) as? SaleAmount.Valid ?: return null
        return SaleQuote(source.cycle, grams, price, amount.kopecks)
    }
}

private fun digest(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).toHexString()

internal fun SaleRecord.base() = entry.base(SaleSource(source.cycle))

internal fun SaleVersion.base(source: SaleSource): SaleBase {
    val s = sale
    val fingerprint = digest("${s.id}|${s.cycleId}|${s.weightGrams}|${s.priceKopecksPerKg}|" +
        "${s.date}|${s.createdAt}|${s.updatedAt}|${s.comment?.length}|${s.comment}")
    return SaleBase(source, revision, fingerprint)
}

internal fun Sale.quote() = SaleQuote(cycleId, weightGrams, priceKopecksPerKg, amountKopecks)

// Evidence for a read after an interrupted create. Contains neither consent nor a replayable command.
internal data class CreateAttempt(
    val id: UUID,
    val source: SaleSource,
    val grams: Long,
    val price: Long,
    val amount: Long,
    val date: LocalDate,
    val commentDigest: String?,
) : Serializable {
    constructor(input: SaleInput, source: SaleSource, quote: SaleQuote) : this(
        input.id, source, quote.weightGrams, quote.priceKopecksPerKg, quote.amountKopecks,
        input.date, input.comment?.takeUnless { it.isBlank() }?.let(::digest),
    )

    fun matches(record: SaleRecord): Boolean {
        val s = record.entry.sale
        return s.id == id && s.cycleId == source.cycle && SaleSource(record.source.cycle) == source &&
            s.date == date && s.weightGrams == grams && s.priceKopecksPerKg == price &&
            s.amountKopecks == amount && s.comment?.let(::digest) == commentDigest
    }
}
