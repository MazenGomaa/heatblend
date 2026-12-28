package io.github.mazengomaa.heatblend.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mazengomaa.heatblend.core.RangeMode
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.gallery.CalChoice
import io.github.mazengomaa.heatblend.gallery.CaptureInfo
import io.github.mazengomaa.heatblend.gallery.ViewerModel
import io.github.mazengomaa.heatblend.gallery.ViewerOptions
import io.github.mazengomaa.heatblend.live.DrawKind
import io.github.mazengomaa.heatblend.live.Readings

// The tabs of an open capture, made of the live view's own controls.

internal enum class ViewerTab(val label: String) { Info("Info"), Colours("Colours"), Measure("Measure"), Readings("Readings") }

private fun ViewerTab.icon() = when (this) {
    ViewerTab.Info -> ToolIcons.Info
    ViewerTab.Colours -> ToolIcons.Palette
    ViewerTab.Measure -> ToolIcons.Tools
    ViewerTab.Readings -> ToolIcons.Thermometer
}

@Composable
internal fun ViewerTabs(open: ViewerTab, modifier: Modifier = Modifier, onPick: (ViewerTab) -> Unit) =
    MenuTabs(ViewerTab.entries.map { t -> Tool(t.label, true, selected = t == open, icon = t.icon()) { onPick(t) } }, modifier)

/** What [tab] shows. [info]: null until its files are read. [wide]: room for a label beside its control. */
@Composable
internal fun ViewerTabPanel(tab: ViewerTab, vm: ViewerModel, readings: () -> Readings?, info: CaptureInfo?, wide: Boolean) =
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        val o = vm.options
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when {
                tab == ViewerTab.Info -> InfoTab(vm, readings, info)
                o == null -> Unit // not loaded, or it cannot be opened: nothing to choose
                tab == ViewerTab.Colours -> ColoursTab(vm, o, wide)
                tab == ViewerTab.Measure -> MeasureTab(vm, readings, o.unit)
                else -> ReadingsTab(vm, o, panelStacked(wide))
            }
        }
    }

@Composable
private fun ColoursTab(vm: ViewerModel, o: ViewerOptions, wide: Boolean) {
    PalettePanel(o.palette, enabled = true, wide) { vm.options = o.copy(palette = it) }
    PanelRow("Colour range", panelStacked(wide)) {
        val locked = o.rangeMode is RangeMode.Manual
        JoinedBar(listOf(false, true), { if (it) "Locked" else "Auto" }, { it == locked }, Modifier.weight(1f)) { if (it != locked) vm.toggleRange() }
    }
}

@Composable
private fun MeasureTab(vm: ViewerModel, readings: () -> Readings?, unit: TempUnit) {
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        JoinedBar(DrawKind.entries, { it.name }, { vm.drawKind == it }, Modifier.weight(1f)) { vm.drawKind = it }
        ClearButton(enabled = vm.tools.tools.isNotEmpty()) { vm.clearTools() }
    }
    ToolGrid(readings, unit, columns = 2)
}

/** The choices that change the numbers. "Calibration" goes above its control where it would break beside it. */
@Composable
private fun ReadingsTab(vm: ViewerModel, o: ViewerOptions, narrow: Boolean) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    val stacked = narrow || maxWidth < 270.dp * LocalDensity.current.fontScale
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PanelRow("Calibration", stacked) {
            JoinedBar(CalChoice.entries, { it.label }, { it == o.cal }, Modifier.weight(1f)) { vm.options = o.copy(cal = it) }
        }
        if (vm.meta.hasFlatten) PanelRow("Flatten", stacked) {
            JoinedBar(listOf(true, false), { if (it) "On" else "Off" }, { it == o.flatten }, Modifier.weight(1f)) { vm.options = o.copy(flatten = it) }
        }
        PanelRow("Unit", stacked) {
            JoinedBar(TempUnit.entries, { if (it == TempUnit.C) "°C" else "°F" }, { it == o.unit }, Modifier.weight(1f)) { vm.options = o.copy(unit = it) }
        }
    }
}

private val BESIDE_FACTS = setOf("Length", "Camera range", "Emissivity", "Calibration", "Settings")

/** The longest value that still stands beside the temperatures. */
private const val BESIDE_MAX_CHARS = 20

/**
 * The facts beside the temperatures, and those with a line of their own. "Raw data" is in neither: only a capture with raw
 * data opens here.
 */
internal fun splitFacts(lines: List<Pair<String, String>>): Pair<List<Pair<String, String>>, List<Pair<String, String>>> =
    lines.filter { it.first != "Raw data" }.partition { (name, value) -> name in BESIDE_FACTS && value.length <= BESIDE_MAX_CHARS }

/** The temperatures of the frame shown at the left, the capture's short facts at the right, the long ones under them. */
@Composable
private fun InfoTab(vm: ViewerModel, readings: () -> Readings?, info: CaptureInfo?) {
    val rd = readings()
    val meta = vm.meta
    if (meta.recovered) {
        Text(
            "Recovered after the app stopped: " +
                if (meta.settingsUnknown) "no settings were saved with it" else "the settings are those at its start",
            style = MaterialTheme.typography.bodySmall,
        )
    }
    val temps = listOf(
        Fact("Hottest", rd?.hotText ?: "--", HOT_TEXT), Fact("Coldest", rd?.coldText ?: "--", COLD_TEXT), Fact("Centre", rd?.centreText ?: "--"),
    )
    val (short, long) = splitFacts(info?.lines.orEmpty())
    val besides = short.map { Fact(it.first, it.second) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val beside = maxWidth >= 270.dp * LocalDensity.current.fontScale
        val nameWidth = maxWidth * 0.17f
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            if (beside) {
                for (i in 0 until maxOf(temps.size, besides.size)) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
                    FactCell(temps.getOrNull(i), 0.5f, Modifier.weight(0.36f))
                    FactCell(besides.getOrNull(i), 0.42f, Modifier.weight(0.64f))
                }
            } else for (f in temps + besides) FactCell(f, 0.45f)
            for ((name, value) in long) {
                // Under the temperatures' names; "Emissivity" is wider than that on a small phone and must not break.
                if (beside) FactRow(Fact(name, value), { Modifier.widthIn(min = nameWidth) }, { Modifier.weight(1f) })
                else FactCell(Fact(name, value), 0.45f)
            }
        }
    }
}

private class Fact(val name: String, val value: String, val color: Color = Color.Unspecified)

/** [f] as its name ([share] of the width) and its value; an empty cell for null. */
@Composable
private fun FactCell(f: Fact?, share: Float, modifier: Modifier = Modifier) {
    if (f == null) Spacer(modifier) else FactRow(f, { Modifier.weight(share) }, { Modifier.weight(1f - share) }, modifier)
}

@Composable
private fun FactRow(f: Fact, name: RowScope.() -> Modifier, value: RowScope.() -> Modifier, modifier: Modifier = Modifier) {
    val style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 17.sp)
    Row(modifier.fillMaxWidth().semantics(mergeDescendants = true) { }, Arrangement.spacedBy(6.dp)) {
        Text(f.name, name(), style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(f.value, value(), style = style, color = f.color)
    }
}
