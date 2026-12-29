package com.example.agroledger.feature.sale

import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.repository.*
import com.example.agroledger.domain.validation.*
import java.io.Serializable
import java.math.BigInteger
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

enum class SaleMode { SEASON, CYCLE, EDIT }
enum class SaleLoad { LOADING, READY, MISSING, READ_ERROR, STOCK_ERROR, CHECK_CREATE, UUID_CONFLICT }
enum class SaleOperation { CREATED, UPDATED, DELETED }

data class SaleSource(val season: UUID, val cycle: UUID, val crop: UUID, val variety: UUID?) : Serializable {
    constructor(c: ProductionCycle) : this(c.seasonId, c.id, c.cropId, c.varietyId)
}

sealed interface SaleOutcome : Serializable {
    data object Exit : SaleOutcome
    data class Completed(
        val operation: SaleOperation,
        val id: UUID,
        val source: SaleSource,
        val seasonName: String,
        val base: SaleBase? = null,
    ) : SaleOutcome
}

data class SaleBase(val source: SaleSource, val revision: Long, val fingerprint: String) : Serializable

data class SaleDraft(
    val id: UUID,
    val season: UUID,
    val target: SaleSource?,
    val date: LocalDate,
    val base: SaleBase? = null,
    val unit: MassUnit = MassUnit.KILOGRAM,
    val mass: String = "",
    val all: Boolean = false,
    val price: String = "",
    val comment: String = "",
    val changed: Boolean = false,
    val omitted: Boolean = false,
) : Serializable {
    val large get() = mass.length + price.length + comment.length > 32768
}

sealed interface SaleProblem {
    data class Failure(val reason: SaleFailure) : SaleProblem
    data class Invalid(val reason: SaleDecision.Rejected) : SaleProblem
    data object Unexpected : SaleProblem
    data object ContextChanged : SaleProblem
}

// Reference identity is the lifetime of a particular button, even for equal data.
sealed class SalePrompt {
    class Delete(val deletion: SaleDeletion, val saved: SaleRecord) : SalePrompt()
    class Season(val consent: SaleConsent, val deletion: SaleDeletion?) : SalePrompt()
    class Reload : SalePrompt()
    class Discard : SalePrompt()
}

class QuoteChange(val previous: SaleQuote, val current: SaleQuote)

data class SalePreview(
    val mass: SaleMass?,
    val massError: MassError?,
    val price: SalePrice,
    val futureDate: Boolean,
    val availableGrams: BigInteger?,
    val decision: SaleDecision?,
) {
    val quote get() = when (decision) {
        is SaleDecision.Ready -> decision.quote
        is SaleDecision.Reconfirm -> decision.quote
        else -> null
    }
    val forecast get() = (decision as? SaleDecision.Ready)?.balances
}

data class SaleFormState(
    val draft: SaleDraft? = null,
    val original: SaleRecord? = null,
    val seasons: List<Season> = emptyList(),
    val positions: List<ProductionCycleDetails> = emptyList(),
    val stock: Map<UUID, BigInteger>? = null,
    val load: SaleLoad = SaleLoad.LOADING,
    val conflict: Boolean = false,
    val preview: SalePreview? = null,
    val comparison: QuoteChange? = null,
    val prompt: SalePrompt? = null,
    val problem: SaleProblem? = null,
    val showErrors: Boolean = false,
    val writing: Boolean = false,
    val outcome: SaleOutcome? = null,
    val session: Any = Any(),
    val massSession: Any = Any(),
) {
    val idle get() = !writing && outcome == null
    val editable get() = idle && prompt == null && draft != null &&
        load != SaleLoad.CHECK_CREATE && load != SaleLoad.UUID_CONFLICT && load != SaleLoad.READ_ERROR
    val options get() = positions.filter { row ->
        val source = SaleSource(row.cycle)
        val q = stock?.get(source.cycle)
        q != null && (q.signum() > 0 || (q.signum() == 0 && !conflict && source == draft?.base?.source))
    }
    val canDelete get() = editable && !conflict && original != null && load != SaleLoad.MISSING &&
        seasons.any { it.id == draft?.base?.source?.season }
    val canSave get() = editable && !conflict && load == SaleLoad.READY && draft?.omitted == false &&
        preview?.quote != null && comparison == null

    internal fun originalSale(): Sale? = if (conflict || load == SaleLoad.MISSING) null else original?.entry?.sale

    internal fun calculate(clock: Clock, serverGrams: Long?): SalePreview? {
        val d = draft ?: return null
        if (outcome != null || d.omitted) return null
        val old = originalSale()
        val manual = ManualMass.parse(d.mass, d.unit)
        val mass = when {
            d.all -> AllAvailable()
            old != null && d.mass == d.unit.format(old.weightGrams) -> KeepOriginal
            manual is MassInput.Valid -> Manual(manual.grams)
            else -> null
        }
        val error = (manual as? MassInput.Invalid)?.error.takeIf { mass == null }
        val price = SalePrice.parse(d.price)
        val future = d.date > LocalDate.now(clock)
        val target = d.target
        if (target == null || stock == null || load != SaleLoad.READY || conflict ||
            target.season != d.season || seasons.none { it.id == d.season } ||
            positions.none { SaleSource(it.cycle) == target } ||
            (d.base != null && (old == null || seasons.none { it.id == d.base.source.season }))) {
            return SalePreview(mass, error, price, future, null, null)
        }
        val current = stock.getValue(target.cycle)
        val available = when {
            d.all && serverGrams != null -> serverGrams.toBigInteger()
            old?.cycleId == target.cycle -> current + old.weightGrams.toBigInteger()
            else -> current
        }
        if (price !is SalePrice.Valid || mass == null) return SalePreview(mass, error, price, future, available, null)
        // The transaction saw a newer weight. Reprice it without using the lagging stock forecast.
        if (d.all && serverGrams != null && !future) {
            val rate = price.kopecksPerKg
            val revised = when (val amount = SaleCalculator.calculate(serverGrams, rate)) {
                is SaleAmount.Valid -> SaleDecision.Reconfirm(SaleQuote(target.cycle, serverGrams, rate, amount.kopecks))
                is SaleAmount.Error -> SaleDecision.InvalidAmount(amount)
            }
            return SalePreview(mass, error, price, future, available, revised)
        }
        fun check(request: SaleMass) = SaleRules.check(stock, old, target.cycle, request,
            price.kopecksPerKg, d.date, clock)
        val first = check(mass)
        // Obtain the forecast without granting permission to write.
        val decision = if (first is SaleDecision.Reconfirm) check(AllAvailable(first.quote)) else first
        return SalePreview(mass, error, price, future, available, decision)
    }
}
