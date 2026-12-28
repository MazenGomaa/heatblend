package io.github.mazengomaa.heatblend.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// What the Settings menu and its pages are built from: a header and rounded groups of rows, label left and control right.

/** The least height of a row (dp). */
private const val ROW_DP = 56

/** The width of one choice in a row's bar at font size 1.0 (dp). */
private const val CHOICE_DP = 52

/** The round back button and the page's title. */
@Composable
internal fun PageHeader(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        RoundButton(ToolIcons.Back, "Back", onBack)
        FitText(title, Modifier.weight(1f).semantics { heading() }, MaterialTheme.typography.titleLarge)
    }
}

/** Rows on one rounded card, a thin line between them (the card's colour showing through the gaps). */
@Composable
internal fun SettingsGroup(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        if (title != null) Text(
            title, Modifier.padding(horizontal = 4.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = colors.primary,
        )
        Surface(Modifier.fillMaxWidth(), RoundedCornerShape(16.dp), color = colors.outlineVariant, contentColor = colors.onSurface) {
            Column(verticalArrangement = Arrangement.spacedBy(1.dp), content = content)
        }
    }
}

@Composable
private fun SettingsLine(modifier: Modifier, content: @Composable RowScope.() -> Unit) = Row(
    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).then(modifier)
        .heightIn(min = ROW_DP.dp).padding(horizontal = 16.dp, vertical = 8.dp),
    Arrangement.spacedBy(14.dp), Alignment.CenterVertically, content,
)

@Composable
private fun RowTexts(label: String, caption: String?, modifier: Modifier = Modifier) = Column(modifier) {
    Text(label, style = MaterialTheme.typography.bodyLarge)
    if (caption != null) Text(caption, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/**
 * [texts] left and [control] right. The control goes under the texts when [stacked], or when [label] would not fit on one
 * line beside it; then it starts at the left, or ends at the right with [endWhenUnder].
 */
@Composable
private fun Beside(
    modifier: Modifier, label: String, stacked: Boolean, endWhenUnder: Boolean, texts: @Composable () -> Unit, control: @Composable () -> Unit,
) {
    val labelWidth = rememberTextMeasurer().measure(label, LocalTextStyle.current.merge(MaterialTheme.typography.bodyLarge), softWrap = false).size.width
    Layout(listOf(texts, control), modifier) { (t, c), limits ->
        val loose = limits.copy(minWidth = 0, minHeight = 0)
        val gap = 12.dp.roundToPx()
        val right = c.single().measure(loose)
        val left = limits.maxWidth - right.width - gap
        if (stacked || labelWidth > left) {
            val top = t.single().measure(loose)
            val space = 6.dp.roundToPx()
            layout(limits.maxWidth, top.height + space + right.height) {
                top.placeRelative(0, 0)
                right.placeRelative(if (endWhenUnder) limits.maxWidth - right.width else 0, top.height + space)
            }
        } else {
            val start = t.single().measure(loose.copy(maxWidth = left))
            val height = maxOf(start.height, right.height)
            layout(limits.maxWidth, height) {
                start.placeRelative(0, (height - start.height) / 2)
                right.placeRelative(limits.maxWidth - right.width, (height - right.height) / 2)
            }
        }
    }
}

/**
 * A setting with its control at the right end, or under it at a very large font or in a narrow window. [widest]: the longest a
 * changing [label] gets, so the control stays where it is while the label changes.
 */
@Composable
internal fun SettingRow(label: String, caption: String? = null, widest: String = label, control: @Composable RowScope.() -> Unit) = SettingsLine(Modifier) {
    Beside(Modifier.weight(1f), widest, panelStacked(wide = true), endWhenUnder = false, { RowTexts(label, caption) }) {
        Row(verticalAlignment = Alignment.CenterVertically, content = control)
    }
}

/** The width of a [SettingRow]'s control: [beside] its label, or the whole line when it is under it. */
@Composable
internal fun Modifier.controlWidth(beside: Dp): Modifier = if (panelStacked(wide = true)) fillMaxWidth() else width(beside)

/** One of a few values, as a joined bar. */
@Composable
internal fun <T> ChoiceRow(label: String, options: List<T>, text: (T) -> String, selected: T, caption: String? = null, onPick: (T) -> Unit) =
    SettingRow(label, caption) {
        val width = (CHOICE_DP * options.size).dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        JoinedBar(options, text, { it == selected }, Modifier.controlWidth(width), onClick = onPick)
    }

/**
 * A row that opens something ([arrow]) or acts at once. With a [value] that is at the right end and [caption] under it,
 * without one the caption is under the [label].
 */
@Composable
internal fun OpenRow(
    label: String, value: String? = null, caption: String? = null, icon: ImageVector? = null, arrow: Boolean = true, onClick: () -> Unit,
) = SettingsLine(Modifier.clickable(role = Role.Button, onClick = onClick)) {
    val colors = MaterialTheme.colorScheme
    if (icon != null) Icon(icon, contentDescription = null, Modifier.size(24.dp), tint = colors.primary)
    if (value == null) RowTexts(label, caption, Modifier.weight(1f))
    else Beside(Modifier.weight(1f), label, stacked = false, endWhenUnder = true, { RowTexts(label, null) }) {
        Column(horizontalAlignment = Alignment.End) {
            Text(value, style = MaterialTheme.typography.bodyLarge, color = colors.primary)
            if (caption != null) Text(caption, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, textAlign = TextAlign.End)
        }
    }
    if (arrow) Icon(ToolIcons.Next, contentDescription = null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
}

/** The whole row is the switch, so it is announced once, with its name. */
@Composable
internal fun SwitchRow(label: String, caption: String?, checked: Boolean, onChange: (Boolean) -> Unit) =
    SettingsLine(Modifier.toggleable(checked, role = Role.Switch, onValueChange = onChange)) {
        RowTexts(label, caption, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null, Modifier.minimumInteractiveComponentSize())
    }
