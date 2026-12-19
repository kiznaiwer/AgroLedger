package com.example.agroledger.feature.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.agroledger.R
import com.example.agroledger.ui.theme.AgroIconSize
import com.example.agroledger.ui.theme.Spacing

internal val Section.title get() = when (this) {
    Section.Overview -> R.string.nav_overview
    Section.Crops -> R.string.home
    Section.Journal -> R.string.nav_journal
    Section.Analytics -> R.string.nav_analytics
}

private val Section.icon get() = when (this) {
    Section.Overview -> R.drawable.nav_overview
    Section.Crops -> R.drawable.nav_crops
    Section.Journal -> R.drawable.nav_journal
    Section.Analytics -> R.drawable.nav_analytics
}

@Composable
internal fun RootBar(current: Section, select: (Section) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.labelLarge
    val measurer = rememberTextMeasurer()
    val labels = Section.entries.map { stringResource(it.title) }
    val widest = labels.maxOf { measurer.measure(it, style).size.width }
    val cell = with(LocalDensity.current) { widest.toDp() } + Spacing.s2
    Surface(color = colors.surfaceContainer) {
        BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup()) {
            val columns = if (cell * Section.entries.size <= maxWidth) Section.entries.size else 2
            val compact = columns < Section.entries.size
            Column {
                Section.entries.chunked(columns).forEach { row ->
                    Row {
                        row.forEach { section ->
                            val active = section == current
                            Column(
                                Modifier.weight(1f)
                                    .heightIn(min = if (compact) Spacing.touchTarget else Spacing.navigationBarMinHeight)
                                    .selectable(active, role = Role.Tab) { select(section) }
                                    .padding(Spacing.s1),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Box(
                                    Modifier.size(64.dp, 32.dp).then(
                                        if (active) Modifier.background(colors.secondaryContainer, CircleShape)
                                        else Modifier
                                    ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(painterResource(section.icon), null, Modifier.size(AgroIconSize.default),
                                        tint = if (active) colors.onSecondaryContainer else colors.onSurfaceVariant)
                                }
                                Text(labels[section.ordinal], Modifier.fillMaxWidth(),
                                    style = style, textAlign = TextAlign.Center,
                                    color = if (active) colors.onSurface else colors.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}
