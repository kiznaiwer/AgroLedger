package com.example.agroledger.feature.expense

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.agroledger.R
import com.example.agroledger.domain.model.*
import com.example.agroledger.domain.validation.Byn
import com.example.agroledger.feature.productioncycle.*
import com.example.agroledger.feature.season.displayText
import com.example.agroledger.ui.components.Metric
import com.example.agroledger.ui.formatting.formatMass
import com.example.agroledger.ui.theme.Spacing

// Also used by the I05 confirmation. Its complete contents must remain available.
@Composable
internal fun ExpenseInfo(row: ExpenseDetails) {
    Text(str(R.string.dated_amount, row.expense.date.displayText(), Byn.format(row.expense.amountKopecks)),
        style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    Text(row.categoryName, style = MaterialTheme.typography.titleSmall)
    Text(positionName(row.cropName, row.varietyName))
    Text(row.expense.type.label())
    row.expense.comment?.let { Text(it) }
}

@Composable
internal fun journalLabels() = JournalLabels(str(R.string.journal_expense), str(R.string.journal_harvest),
    ExpenseType.PRODUCTION.label(), ExpenseType.SELLING.label(), str(R.string.journal_sale))

@Composable
internal fun JournalModes(s: JournalState, editor: FilterEditor) {
    val generation = editor.generation
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s1)) {
        JournalMode.entries.forEach { mode ->
            val label = when (mode) {
                JournalMode.ALL -> R.string.any_choice
                JournalMode.EXPENSES -> R.string.journal_expenses
                JournalMode.HARVEST -> R.string.journal_harvest
                JournalMode.SALES -> R.string.journal_sales
            }
            key(editor, generation, s.inputOwner) {
                val selected = s.mode == mode
                val colors = MaterialTheme.colorScheme
                Surface(selected = selected, onClick = {
                    if (generation === editor.generation && editor.current(s)) editor.vm.select(mode)
                }, shape = MaterialTheme.shapes.small,
                    color = if (selected) colors.secondaryContainer else colors.surfaceVariant) {
                    Row(Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).padding(horizontal = Spacing.s2),
                        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                        if (selected) Text(str(R.string.journal_selected), style = MaterialTheme.typography.labelLarge)
                        Text(str(label), style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
internal fun JournalTools(editor: FilterEditor, s: JournalState) {
    val keyboard = LocalSoftwareKeyboardController.current
    // Keep an input connection across keystrokes, never across journal contexts.
    val generation = editor.generation
    @Composable fun search(modifier: Modifier) {
        var refocus by remember(editor, s.inputOwner) { mutableStateOf<Any?>(null) }
        val connection = remember(editor, generation, s.inputOwner) { FocusRequester() }
        key(connection) {
            var attached by remember { mutableStateOf(true) }
            var focused by remember { mutableStateOf(false) }
            DisposableEffect(connection) { onDispose { attached = false } }
            fun live() = attached && generation === editor.generation && editor.current(s)
            OutlinedTextField(s.query, { if (live()) editor.vm.search(it) },
                modifier.focusRequester(connection).onFocusChanged { focused = it.isFocused },
                singleLine = true, label = { Text(str(R.string.journal_search)) },
                trailingIcon = if (s.query.isEmpty()) null else ({
                    val label = str(R.string.clear_query)
                    IconButton({
                        if (live() && editor.selection(s)) {
                            editor.clearSearch()
                            if (focused) refocus = editor.generation
                        }
                    }, Modifier.size(48.dp).semantics { contentDescription = label }) { Text("×") }
                }))
            val window = LocalWindowInfo.current
            if (refocus === generation) LaunchedEffect(connection) {
                refocus = null
                if (live() && window.isWindowFocused) connection.requestFocus()
            }
        }
    }
    @Composable fun filters() {
        OutlinedButton({
            if (generation === editor.generation && editor.selection(s)) {
                keyboard?.hide()
                editor.open()
            }
        }, Modifier.focusRequester(editor.trigger).heightIn(min = Spacing.touchTarget),
            contentPadding = PaddingValues(horizontal = Spacing.s3)) { Text(str(R.string.filters)) }
        RestoreFilterFocus(editor)
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 312.dp && LocalDensity.current.fontScale <= 1.15f) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s2)) {
                search(Modifier.weight(1f))
                filters()
            }
        } else Column {
            search(Modifier.fillMaxWidth())
            filters()
        }
    }
    if (s.oversized) ErrorLabel(R.string.journal_large)
    if (s.applied.active) key(editor, generation, s.selectionOwner) { ActiveConditions(s, editor, generation) }
}

@Composable
private fun ActiveConditions(s: JournalState, editor: FilterEditor, generation: Any) {
    val f = s.applied
    @Composable fun chip(name: String, removed: ExpenseFilter) {
        val label = str(R.string.journal_remove, name)
        OutlinedButton({
            if (editor.generation === generation && editor.selection(s)) editor.vm.remove(s, removed)
        }, Modifier.heightIn(min = 48.dp).semantics { contentDescription = label },
            shape = MaterialTheme.shapes.small, contentPadding = PaddingValues(Spacing.s2)) {
            Text(str(R.string.journal_chip, name))
        }
    }
    @Composable fun field(label: Int, value: String) = str(R.string.field, str(label), value)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s2)) {
        f.cycle?.let { id ->
            val row = s.positions.find { it.cycle.id == id }
            if (row != null) chip(field(R.string.details, positionName(row.cropName, row.varietyName)),
                f.copy(cycle = null))
        }
        f.category?.let { id ->
            val name = s.categories.find { it.id == id }?.name ?: str(R.string.missing)
            chip(field(R.string.category, name), f.copy(category = null))
        }
        f.type?.let { chip(field(R.string.journal_filter_type, it.label()), f.copy(type = null)) }
        f.from?.let { chip(str(R.string.journal_from, it.displayText()), f.copy(from = null)) }
        f.to?.let { chip(str(R.string.journal_to, it.displayText()), f.copy(to = null)) }
        TextButton({ if (editor.generation === generation && editor.selection(s)) editor.vm.reset() }) { Text(str(R.string.reset_filters)) }
    }
}

@Composable
private fun JournalTotals(s: JournalState, editor: FilterEditor, generation: Any) {
    val totals = s.expenses.data?.totals
    val mass = s.harvests.data?.totalGrams
    val sales = s.sales.data
    val action = str(if (s.expanded) R.string.journal_collapse else R.string.journal_expand)
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer) {
        Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClickLabel = action) {
            if (generation === editor.generation && editor.selection(s) &&
                editor.vm.state.value.expanded == s.expanded) editor.vm.expand()
        }.padding(horizontal = Spacing.s3, vertical = Spacing.s2)) {
            Row {
                Text(str(R.string.journal_count, s.rows.size), Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall)
                Text(if (s.expanded) "▴" else "▾", Modifier.clearAndSetSemantics {})
            }
            val style = if (s.expanded) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s3)) {
                if (totals != null) Text(str(R.string.journal_cost_sum, money(totals.totalKopecks)), style = style)
                if (sales != null) Text(str(R.string.journal_sold, formatMass(sales.totals.totalGrams)), style = style)
                if (mass != null) Text(str(R.string.journal_mass_sum, formatMass(mass)), style = style)
                if (sales != null) Text(str(R.string.journal_revenue, money(sales.totals.totalKopecks)), style = style)
            }
            if (s.expanded && s.mode == JournalMode.EXPENSES && totals != null) {
                Text(str(R.string.journal_production_sum, money(totals.productionKopecks)), style = style)
                Text(str(R.string.journal_selling_sum, money(totals.sellingKopecks)), style = style)
            }
            if (s.expanded && s.mode == JournalMode.ALL) {
                Text(str(R.string.journal_breakdown, s.expenses.data!!.items.size, s.harvests.data!!.items.size))
            }
            if (s.expanded && sales != null) Text(str(R.string.journal_sales_count, sales.items.size))
            if (s.expanded && s.mode == JournalMode.HARVEST && s.rows.isNotEmpty()) {
                Text(str(R.string.journal_span, s.rows.last().date.displayText(), s.rows.first().date.displayText()))
            }
        }
    }
    if (s.rows.isEmpty()) Text(str(if (!s.empty) R.string.no_matches else when (s.mode) {
        JournalMode.ALL -> R.string.journal_empty
        JournalMode.EXPENSES -> R.string.no_expenses
        JournalMode.HARVEST -> R.string.details_no_harvest
        JournalMode.SALES -> R.string.journal_no_sales
    }))
}

internal fun LazyListScope.journalRows(
    editor: FilterEditor, s: JournalState, edit: (JournalRow) -> Unit,
) {
    if (!s.ready || (s.positions.isEmpty() && !s.mode.sales)) return
    item("summary") {
        val generation = editor.generation
        key(editor, generation, s.selectionOwner) { Column { JournalTotals(s, editor, generation) } }
    }
    s.rows.forEachIndexed { index, entry ->
        if (s.rows.getOrNull(index - 1)?.date != entry.date) {
            item("day:${entry.date}") {
                Text(entry.date.displayText(), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
        }
        item(entry.key, contentType = "operation") {
            val generation = editor.generation
            key(editor, generation, s.selectionOwner) {
                OperationRow(entry) {
                    if (generation === editor.generation && editor.selection(s) && entry in editor.vm.state.value.rows) {
                        edit(entry)
                    }
                }
            }
        }
    }
}

@Composable
internal fun OperationRow(entry: JournalRow, showDate: Boolean = false, open: () -> Unit) {
    @Composable fun title(kind: String, value: String) {
        if (showDate && value.length > 14) Metric(kind, value) else RowTitle(kind, value)
    }
    val label = str(when (entry) {
        is JournalRow.Cost -> R.string.edit_expense
        is JournalRow.Collection -> R.string.journal_edit_harvest
        is JournalRow.Sold -> R.string.journal_edit_sale
    })
    Column(Modifier.testTag(entry.key).fillMaxWidth().heightIn(min = 56.dp)
        .clickable(onClickLabel = label, onClick = open)) {
        if (showDate) Text(entry.date.displayText(), style = MaterialTheme.typography.labelLarge)
        when (entry) {
            is JournalRow.Cost -> with(entry.row) {
                title(str(R.string.journal_expense), money(expense.amountKopecks.toBigInteger()))
                Text(positionName(cropName, varietyName), style = MaterialTheme.typography.bodyMedium)
                Text(str(R.string.journal_pair, categoryName, expense.type.label()),
                    style = MaterialTheme.typography.bodyMedium)
                Preview(expense.comment)
            }
            is JournalRow.Collection -> with(entry.row) {
                title(str(R.string.journal_harvest), formatMass(harvest.weightGrams))
                Text(positionName(cropName, varietyName), style = MaterialTheme.typography.bodyMedium)
                Preview(harvest.comment)
            }
            is JournalRow.Sold -> with(entry.row) {
                val sale = this.entry.sale
                title(str(R.string.journal_sale), money(sale.amountKopecks.toBigInteger()))
                Text(positionName(source.cropName, source.varietyName), style = MaterialTheme.typography.bodyMedium)
                val price = str(R.string.journal_sale_price, money(sale.priceKopecksPerKg.toBigInteger()))
                val mass = formatMass(sale.weightGrams)
                val style = MaterialTheme.typography.bodyMedium
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    if (maxWidth < 312.dp || LocalDensity.current.fontScale > 1.15f || price.length > 24) {
                        Column(Modifier.fillMaxWidth()) {
                            Text(mass, Modifier.fillMaxWidth(), style = style)
                            Text(price, Modifier.fillMaxWidth(), style = style)
                        }
                    } else {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s3)) {
                            Text(mass, style = style)
                            Text(price, style = style)
                        }
                    }
                }
                Preview(sale.comment)
            }
        }
        HorizontalDivider()
    }
}

@Composable
private fun RowTitle(kind: String, value: String) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(kind, style = MaterialTheme.typography.titleSmall)
        Text(value, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun Preview(comment: String?) {
    comment?.let {
        Text(it.take(160), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun HistoryScreen(
    s: JournalState, filters: FilterEditor, modifier: Modifier, back: () -> Unit,
    edit: (JournalRow) -> Unit,
) {
    val list = rememberLazyListState()
    TextButton(back) { Text(str(R.string.back)) }
    LazyColumn(modifier.fillMaxWidth(), state = if (s.ready) list else rememberLazyListState(),
        contentPadding = PaddingValues(bottom = Spacing.s4), verticalArrangement = Arrangement.spacedBy(Spacing.s1)) {
        item("context") {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.s1)) {
                Text(str(R.string.culture_history), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleLarge)
                s.fixed?.let { row ->
                    Text(positionName(row.cropName, row.varietyName), style = MaterialTheme.typography.titleMedium)
                    Text(status(row.seasonName, row.seasonStatus))
                    JournalModes(s, filters)
                }
                when {
                    s.failed || s.message != null -> Retry({
                        if (filters.selection(s)) filters.vm.retry()
                    }, s.message ?: R.string.load_failed)
                    s.loading -> CircularProgressIndicator()
                    s.ready -> JournalTools(filters, s)
                }
            }
        }
        journalRows(filters, s, edit)
    }
    FilterDialog(filters, s)
}
