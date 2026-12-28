package io.github.mazengomaa.heatblend.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min

/** Test tag of each tool bar cell: this plus the tool's label. */
const val TOOL_TAG = "tool-"
const val TOOL_BAR_TAG = "tool-bar"

/** The one gap between any two neighbouring cells, also across a group boundary (the divider takes no space). */
private val TOOL_GAP = 4.dp
private val BAR_PAD = 4.dp // between the bar's edge and the first / last cell, across: the vertical padding
private val BAR_PAD_ACROSS = 2.dp
private val DIVIDER_INSET = 8.dp // from the bar's edges
private val DIVIDER = Color(0xFF2C2F36)
private val SCREEN_TILE = Color(0xFF22252B)

/**
 * The tools grouped by [ToolKind] (panels, menus, screens), every cell the same size and the same gap between any two,
 * so nothing overlaps and nothing looks crowded. Portrait: one row, equal shares of the width.
 * Landscape ([vertical]): the rail's column, cells as tall as their content, which is the same for every cell.
 * A thin divider sits in the middle of the gap where the kind changes.
 */
@Composable
internal fun ToolBar(tools: List<Tool>, vertical: Boolean, modifier: Modifier = Modifier) {
    val starts = tools.indices.filter { it > 0 && tools[it].kind != tools[it - 1].kind }.toSet()
    if (vertical) {
        Column(
            modifier.testTag(TOOL_BAR_TAG).padding(vertical = BAR_PAD),
            verticalArrangement = Arrangement.spacedBy(TOOL_GAP),
        ) {
            tools.forEachIndexed { i, t ->
                ToolCell(t, Modifier.fillMaxWidth().divider(i in starts, vertical = true), PaddingValues(horizontal = BAR_PAD), short = true)
            }
        }
    } else {
        Row(
            modifier.fillMaxWidth().testTag(TOOL_BAR_TAG).padding(horizontal = BAR_PAD),
            horizontalArrangement = Arrangement.spacedBy(TOOL_GAP),
        ) {
            // Equal shares: a big font shrinks the names (FitText) instead of pushing a cell off. The bar's padding
            // across sits inside each cell, so a cell takes taps over the bar's whole height.
            tools.forEachIndexed { i, t ->
                ToolCell(t, Modifier.weight(1f).divider(i in starts, vertical = false), PaddingValues(vertical = BAR_PAD_ACROSS), short = true)
            }
        }
    }
}

/**
 * The divider before a cell that starts a new group, drawn half a gap before it (outside the cell, so it takes no
 * space), [DIVIDER_INSET] in from the bar's edges.
 */
private fun Modifier.divider(on: Boolean, vertical: Boolean): Modifier = if (!on) this else drawBehind {
    val half = TOOL_GAP.toPx() / 2
    val w = 1.dp.toPx()
    if (vertical) {
        // Drawn before the cell's side padding, so this box is the rail's full width.
        val inset = DIVIDER_INSET.toPx()
        drawLine(DIVIDER, Offset(inset, -half), Offset(size.width - inset, -half), w)
    } else {
        val inset = DIVIDER_INSET.toPx() // the cell spans the bar's whole height
        drawLine(DIVIDER, Offset(-half, inset), Offset(-half, size.height - inset), w)
    }
}

/**
 * A pill with the icon, the name under it (shrinks, never wraps). The open panel or menu: an amber pill with a back
 * chevron before its icon, like the menu bar's back pill: tapping it again closes it and shows the readings. Menu: a small amber corner says it opens a second bar. Screen: a darker square-ish tile, never selected (it leaves the live view).
 * [short]: the landscape rail, where seven cells must fit a phone's height at a 1.2x font without scrolling.
 * [tab]: a menu's tab; the open one is a dark amber pill with an amber icon and word, without the chevron.
 */
@Composable
private fun ToolCell(
    t: Tool, modifier: Modifier, pad: PaddingValues, short: Boolean = false, tab: Boolean = false, tag: String = TOOL_TAG + t.label,
) {
    val colors = MaterialTheme.colorScheme
    val screen = t.kind == ToolKind.Screen
    val selected = t.selected && !screen
    val amber = colors.primary
    val pillColor = when {
        selected -> if (tab) colors.secondaryContainer else amber
        screen -> SCREEN_TILE
        else -> Color.Transparent
    }
    val iconColor = when {
        !selected -> colors.onSurface
        tab -> amber
        else -> colors.onPrimary
    }
    val description = t.description ?: if (selected && !tab) "Close ${t.label}, back to the readings" else null
    BoxWithConstraints(
        modifier.testTag(tag).clip(RoundedCornerShape(8.dp))
            .then(
                if (tab) Modifier.selectable(t.selected, enabled = t.enabled, role = Role.Tab, onClick = t.onClick)
                else Modifier.clickable(enabled = t.enabled, role = Role.Button, onClick = t.onClick),
            ).alpha(if (t.enabled) 1f else 0.45f)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
            .padding(pad), // inside the tap area: the bar's edge still takes the tap
        contentAlignment = Alignment.Center,
    ) {
        val pillWidth = min(if (screen) 44.dp else 52.dp, maxWidth - 4.dp)
        Column(Modifier.fillMaxWidth().padding(vertical = if (short) 0.dp else 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier.size(pillWidth, if (short) 26.dp else 30.dp).clip(RoundedCornerShape(if (screen) 9.dp else if (short) 13.dp else 15.dp)).background(pillColor)
                    .then(if (t.kind == ToolKind.Menu && !selected) Modifier.drawWithContent {
                        drawContent()
                        val leg = 7.dp.toPx()
                        val right = size.width - 9.dp.toPx()
                        val bottom = size.height - 3.dp.toPx()
                        drawPath(Path().apply {
                            moveTo(right, bottom - leg); lineTo(right, bottom); lineTo(right - leg, bottom); close()
                        }, amber)
                    } else Modifier),
                contentAlignment = Alignment.Center,
            ) {
                if (selected && !tab) Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(ToolIcons.Back, contentDescription = null, Modifier.size(16.dp), tint = iconColor)
                    if (t.icon != null) Icon(t.icon, contentDescription = null, Modifier.size(20.dp), tint = iconColor)
                } else if (t.icon != null) Icon(t.icon, contentDescription = null, Modifier.size(22.dp), tint = iconColor)
            }
            Spacer(Modifier.height(if (short) 0.dp else 2.dp))
            // As wide as the text (the Column centres it); FitText still shrinks it to the cell's width.
            FitText(t.label, style = MaterialTheme.typography.labelMedium, color = if (selected) amber else colors.onSurface)
        }
    }
}

/** Test tag of the menu bar's Back cell. */
const val MENU_BACK_TAG = "menu-back"
const val MENU_BAR_TAG = "menu-bar"

/**
 * The bar that replaces the tool bar (portrait) while a menu (Measure, Extras) is open: [tabs] pick the menu's page, the
 * menu's own button ([label], [icon]) closes it.
 */
internal class MenuBar(
    val label: String, val icon: ImageVector, val closeDescription: String, val onClose: () -> Unit, val tabs: List<Tool>,
)

/**
 * The tool bar's look and height (layout 3c): equal cells, the tabs, the divider, then Back at the right, under the thumb
 * like the phone's own Back key.
 */
@Composable
internal fun MenuBarView(bar: MenuBar, modifier: Modifier = Modifier) {
    val pad = PaddingValues(vertical = BAR_PAD_ACROSS)
    Row(
        modifier.fillMaxWidth().testTag(MENU_BAR_TAG).background(MaterialTheme.colorScheme.surface).padding(horizontal = BAR_PAD),
        horizontalArrangement = Arrangement.spacedBy(TOOL_GAP),
    ) {
        for (t in bar.tabs) ToolCell(t, Modifier.weight(1f), pad, short = true, tab = true)
        ToolCell(
            Tool(bar.label, true, selected = true, description = bar.closeDescription, icon = bar.icon, kind = ToolKind.Menu, onClick = bar.onClose),
            Modifier.weight(1f).divider(true, vertical = false), pad, short = true, tag = MENU_BACK_TAG,
        )
    }
}

/**
 * The same tabs on top of the landscape column, without Back (the left bar has it). Always one row: a big font shrinks the
 * names, as in the tool bar; a second row would push the panel below out of the column.
 */
@Composable
internal fun MenuTabs(tabs: List<Tool>, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(TOOL_GAP)) {
        for (t in tabs) ToolCell(t, Modifier.weight(1f), PaddingValues(vertical = BAR_PAD_ACROSS), short = true, tab = true)
    }
}
