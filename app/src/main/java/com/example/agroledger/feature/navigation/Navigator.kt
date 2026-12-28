package com.example.agroledger.feature.navigation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import com.example.agroledger.feature.operation.OperationOutcome
import com.example.agroledger.feature.productioncycle.Overview
import kotlinx.coroutines.flow.StateFlow
import androidx.navigation3.runtime.NavKey
import com.example.agroledger.feature.expense.JournalMode
import com.example.agroledger.feature.sale.SaleOperation
import com.example.agroledger.feature.sale.SaleOutcome
import java.util.UUID

internal enum class Section { Overview, Crops, Journal, Analytics }

internal fun SaleOutcome.operation(): OperationOutcome = when (this) {
    SaleOutcome.Exit -> OperationOutcome.Exit
    is SaleOutcome.Completed -> when (operation) {
        SaleOperation.DELETED -> OperationOutcome.Deleted
        SaleOperation.CREATED, SaleOperation.UPDATED -> OperationOutcome.SaleSaved(this)
    }
}

// Identities, including a new identity for A -> B -> A, belong to this composition only.
internal class RootOwner(val section: Section) {
    var interaction by mutableStateOf(Any())
        private set
    fun renew() { interaction = Any() }
}
internal class Panel(val seasonId: UUID? = null, val mode: JournalMode? = null, val picker: Boolean = false)
internal class EntryOwner(val visit: Visit, val model: ViewModel?, onBack: (EntryOwner) -> Unit) {
    var interaction by mutableStateOf(Any())
        private set
    fun leave() { interaction = Any() }
    val back: () -> Unit = { onBack(this) }
}

internal class Navigator(
    private val stack: MutableList<NavKey>,
    initial: Section = Section.Overview,
) {
    var root by mutableStateOf(RootOwner(initial))
        private set
    var panel by mutableStateOf<Panel?>(null)
        private set

    var notice by mutableStateOf<SaveNotice?>(null)
        private set
    var overview: StateFlow<Overview>? = null

    fun dismissNotice(value: SaveNotice) {
        if (notice === value) notice = null
    }

    fun complete(owner: EntryOwner, model: ViewModel, outcome: OperationOutcome) {
        if (!active(owner) || owner.model !== model || stack.size <= 1) return
        pop(owner, model)
        if (outcome is OperationOutcome.Recorded) {
            notice = SaveNotice(if (stack.last() === Home) root else stack.last(), outcome)
        }
    }

    private val owners = mutableMapOf<String, EntryOwner>()
    private var disposed = false

    fun dispose() {
        disposed = true
        owners.clear()
    }

    fun active(owner: RootOwner) = !disposed && stack.last() === Home && root === owner

    fun select(owner: RootOwner, section: Section) {
        if (active(owner) && panel == null && section != owner.section) {
            notice = null
            root = RootOwner(section)
        }
    }

    fun show(owner: RootOwner, next: Panel) {
        if (active(owner) && panel == null) {
            notice = null
            owner.renew()
            panel = next
        }
    }

    fun dismiss(owner: RootOwner, current: Panel): Boolean {
        if (!active(owner) || panel !== current) return false
        owner.renew()
        panel = null
        return true
    }

    fun open(owner: RootOwner, route: NavKey, from: Panel? = null) {
        if (!active(owner) || panel !== from || (route is SaleFormRoute && route.owner.canonicalId() == null)) return
        panel = null
        notice = null
        root = RootOwner(owner.section)
        stack.add(Visit(route))
    }

    fun attach(owner: EntryOwner) {
        owners[owner.visit.id] = owner
    }

    fun detach(owner: EntryOwner) {
        if (owners[owner.visit.id] === owner) owners.remove(owner.visit.id)
    }

    fun activeVisit(visit: Visit) = !disposed && stack.last() === visit

    fun active(owner: EntryOwner) = activeVisit(owner.visit) &&
        owners[owner.visit.id] === owner

    fun open(owner: EntryOwner, route: NavKey) {
        if (route is SaleFormRoute && route.owner.canonicalId() == null) return
        if (active(owner) && route != owner.visit.route) {
            notice = null
            owner.leave()
            stack.add(Visit(route))
        }
    }

    // Only a completed culture form can replace itself. Back must never resurrect its draft.
    fun openDuplicate(owner: EntryOwner, completed: ViewModel, target: UUID) {
        if (!active(owner) || owner.model !== completed || stack.size <= 1) return
        val route = owner.visit.route
        if (route is Create || route is Edit) stack[stack.lastIndex] = Visit(Details(target.toString()))
    }

    fun back(visit: NavKey) {
        if (visit is Visit && stack.last() === visit) owners[visit.id]?.let { if (active(it)) it.back() }
    }

    fun pop(owner: EntryOwner, completed: ViewModel? = null) {
        if (!active(owner) || stack.size <= 1) return
        if (completed != null && completed !== owner.model) return
        notice = null
        stack.removeAt(stack.lastIndex)
        if (stack.last() === Home) root = RootOwner(root.section)
    }
}
