package com.example.agroledger.feature.operation

import com.example.agroledger.domain.model.ExpenseType
import com.example.agroledger.domain.repository.ExpenseInput
import com.example.agroledger.domain.repository.HarvestInput
import com.example.agroledger.feature.sale.SaleOutcome
import java.io.Serializable
import java.time.LocalDate
import java.security.MessageDigest
import java.util.UUID

// Deliberately excludes comments, permissions and editable text. Only a successful
// write supplies a Saved result. A legacy completion marker alone just exits.
sealed interface OperationOutcome : Serializable {
    data object Exit : OperationOutcome
    data object Deleted : OperationOutcome
    sealed interface Recorded : OperationOutcome
    data class SaleSaved(val sale: SaleOutcome.Completed) : Recorded
    data class Saved(
        val id: UUID,
        val season: UUID,
        val cycle: UUID,
        val date: LocalDate,
        val kind: Kind,
        val category: UUID? = null,
        val type: ExpenseType? = null,
        private val quantity: Long? = null,
        private val commentDigest: String? = null,
    ) : Recorded {
        constructor(season: UUID, input: ExpenseInput) :
            this(input.id, season, input.cycleId, input.date, Kind.Expense, input.categoryId, input.type,
                input.amountKopecks, digest(input.comment))
        constructor(season: UUID, input: HarvestInput) :
            this(input.id, season, input.cycleId, input.date, Kind.Harvest,
                quantity = input.weightGrams, commentDigest = digest(input.comment))

        internal fun confirms(value: Long, comment: String?) =
            quantity == value && commentDigest == digest(comment)

        private companion object {
            // Both mappers store blank comments as null. Never put the text itself in saved state.
            fun digest(comment: String?): String? = comment?.takeUnless { it.isBlank() }?.let {
                MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).toString(Charsets.ISO_8859_1)
            }
        }
    }
    enum class Kind { Expense, Harvest }
}
