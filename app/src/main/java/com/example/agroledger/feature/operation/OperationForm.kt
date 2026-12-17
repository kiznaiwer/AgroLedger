package com.example.agroledger.feature.operation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.agroledger.R
import com.example.agroledger.feature.crop.Search
import com.example.agroledger.feature.crop.matching
import com.example.agroledger.feature.season.CalendarDialog
import com.example.agroledger.feature.season.displayText
import com.example.agroledger.ui.components.FieldMessage
import com.example.agroledger.ui.theme.Spacing
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.first

internal data class FormFocus(val session: Any, val version: String?, val conflict: Boolean)
internal class FormTriggers(val layer: FormLayer, val context: () -> FormFocus)

// One layer per Visit. A queued Back can reach the navigator before recomposition.
internal class FormLayer {
    var opening by mutableStateOf<Any?>(null)
        private set

    var latestOpening by mutableStateOf<Any?>(null)
        private set

    fun open(token: Any, inline: Boolean = false) {
        if (opening != null) return
        latestOpening = token
        if (!inline) opening = token
    }

    fun close(token: Any? = opening): Boolean {
        if (opening !== token || token == null) return false
        opening = null
        return true
    }
}

@Composable
internal fun OperationForm(
    title: Int, back: () -> Unit, active: () -> Boolean, blocked: Boolean,
    writing: Boolean, canSave: Boolean, save: (() -> Unit)?,
    content: @Composable ColumnScope.() -> Unit,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    fun leave() {
        if (!active()) return
        if (ime.getBottom(density) > 0) keyboard?.hide() else back()
    }
    BackHandler { leave() }
    Surface(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.safeDrawingPadding().imePadding().padding(horizontal = Spacing.screenHorizontal)) {
            val sticky = maxHeight >= 240.dp * density.fontScale
            val scroll = rememberScrollState()
            val button: @Composable () -> Unit = {
                if (save != null) {
                    Button({
                        if (active()) {
                            keyboard?.hide()
                            save()
                        }
                    }, Modifier.fillMaxWidth().padding(vertical = Spacing.s2).heightIn(min = Spacing.listItemMinHeight),
                        enabled = canSave && !blocked) {
                        Text(str(if (writing) R.string.season_saving else R.string.season_save))
                    }
                }
            }
            Column(Modifier.fillMaxSize()) {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(bottom = Spacing.s3),
                    verticalArrangement = Arrangement.spacedBy(Spacing.s2)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s2)) {
                        TextButton({ if (!blocked && active()) leave() }, enabled = !blocked) { Text(str(R.string.back)) }
                        Text(str(title), Modifier.padding(vertical = Spacing.s2).semantics { heading() },
                            style = MaterialTheme.typography.headlineSmall)
                    }
                    content()
                    if (!sticky) button()
                }
                if (sticky) button()
            }
        }
    }
}

@Composable
internal fun InputError(message: Int?, reveal: Boolean = true, action: @Composable () -> Unit = {}) {
    if (message == null) return
    val target = remember { BringIntoViewRequester() }
    Column(Modifier.bringIntoViewRequester(target)) {
        FieldMessage(str(message), true)
        action()
    }
    LaunchedEffect(message, reveal) {
        if (reveal) {
            withFrameNanos { }
            target.bringIntoView()
        }
    }
}

@Composable
internal fun QuantityInput(
    text: String, label: Int, suffix: String, enabled: Boolean, error: Int?, input: (String) -> Unit,
) {
    OutlinedTextField(text, input, Modifier.fillMaxWidth(), enabled = enabled, singleLine = true,
        textStyle = MaterialTheme.typography.headlineSmall,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        isError = error != null, label = { Text(str(label)) }, suffix = { Text(suffix) })
    InputError(error)
}

@Composable
internal fun CommentField(value: String, enabled: Boolean, current: () -> Boolean, change: (String) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(value.isNotEmpty()) }
    TextButton({ if (current()) expanded = !expanded }, enabled = enabled) {
        Text(str(when {
            expanded -> R.string.op_hide_comment
            value.isNotEmpty() -> R.string.op_show_comment
            else -> R.string.harvest_comment
        }))
    }
    if (expanded) {
        var attached by remember { mutableStateOf(true) }
        DisposableEffect(Unit) { onDispose { attached = false } }
        OutlinedTextField(value, { if (attached && expanded && current()) change(it) },
            Modifier.fillMaxWidth(), enabled = enabled, label = { Text(str(R.string.expense_comment)) }, maxLines = 5)
    }
}

// Each opening has its own identity, even when the same button is reused.
private class FocusReturn(var expected: FormFocus)

@Composable
internal fun FormTrigger(
    label: String, triggers: FormTriggers, enabled: Boolean, current: () -> Boolean,
    openInline: (() -> Unit)? = null, inlineOpen: Boolean = false,
    dialog: @Composable (current: () -> Boolean, close: ((() -> Unit)?) -> Unit) -> Unit = { _, _ -> },
) {
    val layer = triggers.layer
    val focus = remember(layer) { FocusRequester() }
    val window = LocalWindowInfo.current
    val keyboard = LocalSoftwareKeyboardController.current
    var pending by remember(layer) { mutableStateOf<FocusReturn?>(null) }
    var attached by remember(layer) { mutableStateOf(true) }
    DisposableEffect(layer) {
        onDispose {
            attached = false
            layer.close(pending)
        }
    }
    OutlinedButton({
        if (attached && current() && layer.opening == null) {
            keyboard?.hide()
            if (openInline != null) openInline() else {
                val request = FocusReturn(triggers.context())
                pending = request
                layer.open(request)
            }
        }
    }, Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget).focusRequester(focus), enabled = enabled) {
        Text(label, Modifier.fillMaxWidth())
    }
    // Arm once per actual editor, including a restored inline draft.
    if (inlineOpen) {
        val inline = remember(layer) { FocusReturn(triggers.context()) }
        SideEffect {
            if (pending !== inline) {
                pending = inline
                layer.open(inline, inline = true)
            }
        }
    }
    val request = pending ?: return
    if (layer.opening === request) key(request) {
        dialog({ attached && layer.opening === request && current() }) { applyChoice ->
            if (layer.close(request) && applyChoice != null) {
                applyChoice()
                // Only this choice can authorize a different target, before recomposition.
                request.expected = triggers.context()
            }
        }
    } else if (enabled && !inlineOpen && layer.latestOpening === request) {
        val latest by rememberUpdatedState(current)
        LaunchedEffect(request) {
            fun valid() = attached && pending === request && layer.latestOpening === request &&
                layer.opening == null && triggers.context() == request.expected && latest()
            try {
                snapshotFlow { window.isWindowFocused || !valid() }.first { it }
                if (window.isWindowFocused && valid()) focus.requestFocus()
            } finally {
                if (pending === request) pending = null
            }
        }
    }
}

@Composable
internal fun OperationChoice(
    label: Int, options: List<Pair<UUID, String>>, selected: UUID?, placeholder: Int,
    triggers: FormTriggers, enabled: Boolean, current: () -> Boolean, select: (UUID) -> Unit,
) {
    val name = options.find { it.first == selected }?.second
    val text = str(R.string.field, str(label), name ?: str(if (selected == null) placeholder else R.string.missing))
    FormTrigger(text, triggers, enabled, current) { valid, close ->
        var query by remember { mutableStateOf("") }
        val visible = options.matching(query)
        Dialog(onDismissRequest = { if (valid()) close(null) }) {
            Surface(shape = MaterialTheme.shapes.large) {
                LazyColumn(Modifier.fillMaxWidth().imePadding().heightIn(max = 520.dp),
                    contentPadding = PaddingValues(Spacing.s4)) {
                    item {
                        Text(str(label), style = MaterialTheme.typography.titleLarge)
                        Search(query) { if (valid()) query = it }
                        TextButton({ if (valid()) close(null) }, initialFocus()) { Text(str(R.string.season_cancel)) }
                    }
                    if (visible.isEmpty()) item { Text(str(R.string.no_matches)) }
                    items(visible, key = { it.first.toString() }) { row ->
                        TextButton({
                            if (valid() && row in options.matching(query)) {
                                close { select(row.first) }
                            }
                        }, Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget)) {
                            Text(row.second, Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun OperationDate(
    label: Int, value: LocalDate, triggers: FormTriggers, enabled: Boolean,
    current: () -> Boolean, select: (LocalDate) -> Unit,
) {
    FormTrigger(str(R.string.field, str(label), value.displayText()), triggers, enabled, current) { valid, close ->
        CalendarDialog(label, value, value, false, DialogProperties(),
            { if (valid()) close(null) }, { date -> if (valid()) close { select(date) } }, cancelModifier = { initialFocus() })
    }
}

@Composable
private fun initialFocus(): Modifier {
    val focus = remember { FocusRequester() }
    val window = LocalWindowInfo.current
    LaunchedEffect(focus) {
        snapshotFlow { window.isWindowFocused }.first { it }
        focus.requestFocus()
    }
    return Modifier.focusRequester(focus)
}

@Composable
internal fun OperationConfirm(
    title: Int, positive: Int, accept: () -> Unit, cancel: () -> Unit,
    body: @Composable ColumnScope.() -> Unit = {},
) {
    Dialog(onDismissRequest = cancel) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(Spacing.s4),
                verticalArrangement = Arrangement.spacedBy(Spacing.s2)) {
                Text(str(title), style = MaterialTheme.typography.titleLarge)
                body()
                FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s2)) {
                    TextButton(cancel, initialFocus()) {
                        Text(str(if (title == R.string.discard) R.string.stay else R.string.season_cancel))
                    }
                    Button(accept) { Text(str(positive)) }
                }
            }
        }
    }
}
