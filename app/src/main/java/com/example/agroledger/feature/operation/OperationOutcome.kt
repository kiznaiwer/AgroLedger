package com.example.agroledger.feature.operation

import com.example.agroledger.domain.model.ExpenseType
import com.example.agroledger.domain.repository.ExpenseInput
import com.example.agroledger.domain.repository.HarvestInput
import java.io.Serializable
import java.time.LocalDate
import java.util.UUID

// Deliberately excludes comments, permissions and editable text. Only a successful
// write supplies a Saved result. A legacy completion marker alone just exits.
sealed interface OperationOutcome : Serializable {
    data object Exit : OperationOutcome
    data object Deleted : OperationOutcome
    data class Saved(
        val id: UUID,
        val season: UUID,
        val cycle: UUID,
        val date: LocalDate,
        val kind: Kind,
        val category: UUID? = null,
        val type: ExpenseType? = null,
    ) : OperationOutcome {
        constructor(season: UUID, input: ExpenseInput) :
            this(input.id, season, input.cycleId, input.date, Kind.Expense, input.categoryId, input.type)
        constructor(season: UUID, input: HarvestInput) :
            this(input.id, season, input.cycleId, input.date, Kind.Harvest)
    }
    enum class Kind { Expense, Harvest }
}
