package io.github.mazengomaa.heatblend.ui

import android.Manifest
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mazengomaa.heatblend.blend.BlendMode
import io.github.mazengomaa.heatblend.core.FlattenResult
import io.github.mazengomaa.heatblend.core.PaletteId
import io.github.mazengomaa.heatblend.core.MeasureTool
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.core.fixed
import io.github.mazengomaa.heatblend.core.signed
import io.github.mazengomaa.heatblend.live.DrawKind
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.live.LiveViewModel
import io.github.mazengomaa.heatblend.live.MeasureTab
import io.github.mazengomaa.heatblend.live.Panel
import io.github.mazengomaa.heatblend.live.PanelWork
import io.github.mazengomaa.heatblend.live.Readings
import io.github.mazengomaa.heatblend.live.Screen
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** A stored shown-C value as field text in [unit] ("60.0"; "140.0" in F). */
fun fieldText(c: Double, unit: TempUnit): String =
    fixed(if (unit == TempUnit.F) c * 9.0 / 5.0 + 32.0 else c, 1)

/** The unit's suffix for fields ("C" / "F", as in the readings). */
internal fun TempUnit.suffix() = if (this == TempUnit.F) "F" else "C"

const val NO_PICTURE_YET = "No picture yet"


/**
 * The open tool panel (replaces the readings panel). [readings] are the throttled panel readings. Temperatures are
 * typed on the app's keypad ([openKeypad]), which takes the panel's place. [askCamera] asks for the camera permission. [wide]: portrait's full-width panel.
 */
@Composable
fun ToolPanel(
    vm: LiveViewModel, panel: Panel, settings: LiveSettings, readings: () -> Readings?, openKeypad: (KeypadRequest) -> Unit,
    askCamera: () -> Unit, wide: Boolean,
) {
    when (panel) {
        Panel.None -> Unit
        Panel.Palette -> FitOrScroll(variants = listOf { PalettePanel(settings.palette, enabled = vm.diffRef == null, wide) { id -> vm.updateSettings { it.copy(palette = id) } } })
        Panel.Measure -> MeasurePanel(vm, settings, readings, openKeypad, wide)
        Panel.Range -> RangePanel(vm, settings, readings, openKeypad, wide)
        Panel.Calibrate -> CalibratePanel(vm, settings, openKeypad)
        Panel.Emissivity -> EmissivityPanel(vm, settings, readings, openKeypad)
        Panel.Blend -> BlendPanelHost(vm, settings, askCamera, wide)
        Panel.Extras -> ExtrasPanel(vm, settings, wide)
    }
}

/**
 * The Blend panel with its camera permission: a blend mode is set at once when the phone camera may be used, else
 * after the permission is granted ([LiveViewModel.onCameraAnswer]; denied: stays in the mode it was, with a third line saying
 * why, and the way to the phone's settings when it was denied for good).
 */
@Composable
private fun BlendPanelHost(vm: LiveViewModel, settings: LiveSettings, askCamera: () -> Unit, wide: Boolean) {
    val context = LocalContext.current
    val blocked = Manifest.permission.CAMERA in vm.blockedPermissions
    val onMode: (BlendMode) -> Unit = { m ->
        vm.work.blendDenied = false
        if (m == BlendMode.Thermal || vm.cameraAllowed) vm.setBlend { it.copy(mode = m) } else { vm.work.blendAsked = m; askCamera() }
    }
    val onAlign = { vm.screen = Screen.Align }
    val notice: (@Composable (Boolean) -> Unit)? = if (!blocked && !vm.work.blendDenied) null else { stacked ->
        BlendLine(stacked, { Text(BLEND_DENIED, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }) {
            if (blocked) PillButton(OPEN_SETTINGS) { openAppSettings(context) }
        }
    }
    FitOrScroll(variants = listOf({ BlendPanel(vm, settings.blend, wide, notice, onMode, onAlign) }))
}

/** Why the palette and the colour range are off in difference mode. */
internal const val DIFF_OWN_COLOURS = "Off while Extras > Difference has a reference"

/** Five equal samples of the palettes, hottest on top, names under them; not [enabled] in difference mode, with the reason. */
@Composable
internal fun PalettePanel(current: PaletteId, enabled: Boolean, wide: Boolean, onPick: (PaletteId) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!enabled) Text(DIFF_OWN_COLOURS, style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.38f), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            for (id in PaletteId.entries) {
                val selected = id == current
                Column(
                    Modifier.weight(1f).selectable(selected, enabled = enabled, role = Role.RadioButton) { onPick(id) },
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    // The ring stands 2 dp off the sample; every sample keeps its room, so picking one moves nothing.
                    Box(
                        Modifier.widthIn(max = 64.dp).fillMaxWidth().aspectRatio(1f)
                            .then(if (selected) Modifier.border(2.dp, colors.primary, RoundedCornerShape(14.dp)) else Modifier)
                            .padding(4.dp).clip(RoundedCornerShape(10.dp)).background(paletteSampleBrush(id))
                            .border(1.dp, Color(0x55FFFFFF), RoundedCornerShape(10.dp)),
                    )
                    // In the narrow landscape column a name of two words takes two lines instead of shrinking.
                    FixedLines(
                        id.label, if (!wide && ' ' in id.label) 2 else 1, MaterialTheme.typography.labelMedium.copy(textAlign = TextAlign.Center, letterSpacing = 0.sp),
                        color = if (selected) colors.primary else colors.onSurface,
                    )
                }
            }
        }
    }
}

/**
 * Sub-tabs Tools | Δ, line | Markers | Alarms. [wide] (portrait): the tabs are in the bottom bar ([MeasureTabsBar]),
 * so the panel gets its full width; landscape has height to spare and puts them in a row on top. Each tab fits the
 * space it gets on the phone (any screen, display size, font size): roomy first, then compact (two-column tool grid,
 * shorter graph), and only if nothing fits does it scroll ([FitOrScroll]). Touch-target padding is off inside, so
 * chips and switches take their drawn size.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MeasurePanel(
    vm: LiveViewModel, s: LiveSettings, readings: () -> Readings?, openKeypad: (KeypadRequest) -> Unit, wide: Boolean,
) {
    // Ids and labels only: a drag changes shapes, not these, so it does not recompose the panel.
    val labelsFlow = remember(vm) { vm.tools.map { l -> l.map { it.id to it.label } }.distinctUntilChanged() }
    val tools by labelsFlow.collectAsState(initial = remember(vm) { vm.tools.value.map { it.id to it.label } })
    val pair by vm.deltaPairFlow.collectAsState()
    val lineFlow = remember(vm) { vm.tools.map(::firstLineLabel).distinctUntilChanged() }
    val lineLabel by lineFlow.collectAsState(initial = remember(vm) { firstLineLabel(vm.tools.value) })
    // [deltaOnTop]: the Δ line beside Draw instead of under the grid, one line less for a short landscape column.
    val toolsTab: @Composable (Int, Boolean) -> Unit = { columns, deltaOnTop ->
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // Draw (on / off), the four kinds and Clear: one row in portrait; in the narrow landscape column Draw and Clear
            // have a line of their own. The kinds are dim while Draw is off; picking one turns it on.
            val kinds: @Composable (Modifier) -> Unit = { m ->
                JoinedBar(
                    DrawKind.entries, { it.name }, { vm.drawTools && vm.drawKind == it }, m.alpha(if (vm.drawTools) 1f else 0.6f),
                ) { vm.drawKind = it; vm.drawTools = true }
            }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                if (!wide) Text("Draw", style = MaterialTheme.typography.bodyMedium)
                Switch(vm.drawTools, { vm.drawTools = it }, Modifier.semantics { contentDescription = "Draw" })
                when {
                    wide -> kinds(Modifier.weight(1f))
                    deltaOnTop && readings()?.deltaText != null -> DeltaLine(readings, Modifier.weight(1f))
                    else -> Spacer(Modifier.weight(1f))
                }
                ClearButton(enabled = tools.isNotEmpty()) { vm.clearTools() }
            }
            if (!wide) kinds(Modifier.fillMaxWidth())
            if (tools.isEmpty()) {
                Text(
                    if (!vm.drawTools) "Draw is off: touching the picture changes nothing. Turn it on to add, move or remove tools."
                    else (if (vm.drawKind == DrawKind.Spot) "Tap or drag on the picture: place a spot."
                    else "Tap: add a spot. Drag: draw a ${vm.drawKind.name.lowercase()}.") +
                        " Drag a tool to move it, long-press to remove it.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            ToolGrid(readings, s.unit, columns = columns, withDelta = !deltaOnTop)
        }
    }
    val deltaTab: @Composable (Int) -> Unit = { graphDp ->
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // The value at the right of the pickers, under them only when the row is too narrow.
            FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Arrangement.spacedBy(4.dp)) {
                DeltaPicker(vm.work, tools, pair) { vm.deltaPair = it }
                DeltaValue(readings, Modifier.align(Alignment.CenterVertically))
            }
            if (readings()?.profile == null) {
                Text("Draw a line (Tools > Draw) to see its temperatures along it here.", style = MaterialTheme.typography.bodySmall)
            }
            ProfileGraph(readings, lineLabel, Modifier.fillMaxWidth(), graphDp.dp)
        }
    }
    val markersTab: @Composable (Dp) -> Unit = { rowHeight ->
        Column {
            MarkerRow("Hottest", { readings()?.hotText }, HOT_TEXT, s.showHot, rowHeight) { on -> vm.updateSettings { it.copy(showHot = on) } }
            MarkerRow("Coldest", { readings()?.coldText }, COLD_TEXT, s.showCold, rowHeight) { on -> vm.updateSettings { it.copy(showCold = on) } }
            MarkerRow("Centre", { readings()?.centreText }, Color.Unspecified, s.showCentre, rowHeight) { on -> vm.updateSettings { it.copy(showCentre = on) } }
        }
    }
    val alarmsTab: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            AlarmRow("High", "buzz above", s.alarmHighC, vm.work.alarmHighC ?: DEFAULT_HIGH_C, { vm.work.alarmHighC = it }, s.unit, openKeypad) { c -> vm.updateSettings { it.copy(alarmHighC = c) } }
            AlarmRow("Low", "buzz below", s.alarmLowC, vm.work.alarmLowC ?: DEFAULT_LOW_C, { vm.work.alarmLowC = it }, s.unit, openKeypad) { c -> vm.updateSettings { it.copy(alarmLowC = c) } }
        }
    }
    val flattenTab: @Composable () -> Unit = { FlattenTab(vm, s.unit, panelStacked(wide)) }
    val content: @Composable (Modifier) -> Unit = { m ->
        when (vm.measureTab) {
            MeasureTab.Tools -> FitOrScroll(
                // Above 1.2x a long Δ line has no room beside Draw: there the tab scrolls (the last variant).
                m, if (wide || LocalDensity.current.fontScale > 1.2f) listOf({ toolsTab(1, false) }, { toolsTab(2, false) })
                else listOf({ toolsTab(1, false) }, { toolsTab(1, true) }, { toolsTab(2, false) }),
            )
            MeasureTab.Delta -> FitOrScroll(m, listOf({ deltaTab(72) }, { deltaTab(40) }))
            MeasureTab.Markers -> FitOrScroll(m, listOf({ markersTab(LINE_HEIGHT) }, { markersTab(CONTROL_HEIGHT) }))
            MeasureTab.Alarms -> FitOrScroll(m, listOf(alarmsTab))
            MeasureTab.Flatten -> FitOrScroll(m, listOf(flattenTab))
        }
    }
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        if (wide) {
            content(Modifier.fillMaxSize())
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MenuTabs(measureTabs(vm.measureTab) { vm.measureTab = it })
                content(Modifier.fillMaxWidth().weight(1f))
            }
        }
    }
}

private const val FLATTEN_CLEARED = "Cleared on every connect."
const val FLATTEN_HINT = "Point at a plain surface (wall, sky, lens cap), then tap Flatten. $FLATTEN_CLEARED"
const val FLATTEN_FROZEN = "Frozen: unfreeze first (Flatten fits the live picture)"
const val FLATTEN_REFUSED = "Not uniform enough: point at a uniform surface (wall, sky, lens cap) and try again"

/** "+1.2 C" / "+2.2 F": the edge ring at the corners, a difference (no +32 in F). */
internal fun ringText(b: Double, unit: TempUnit): String =
    signed(if (unit == TempUnit.F) b * 9.0 / 5.0 else b, 1).replace('-', '−') + " " + unit.suffix()

/**
 * Flatten (edge-ring correction): fits the ring on the current frame of a uniform surface. The ring found stands under
 * the name; the text below says how to use it, or in red why it was refused. The state comes from [LiveViewModel.flatFlow] (collected, not read once).
 */
@Composable
private fun FlattenTab(vm: LiveViewModel, unit: TempUnit, stacked: Boolean) {
    val flat by vm.flatFlow.collectAsState()
    val b = flat[vm.currentGain]
    val note = vm.work.flattenNote
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val frozen = vm.frozen // Flatten fits the live frame, not the frozen one on screen
    val problem = if (frozen) FLATTEN_FROZEN else note
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        PanelRow(
            "Flatten", stacked, sub = if (b != null) "on, edge ring ${ringText(b, unit)} removed" else "off",
            subColor = if (b != null) MaterialTheme.colorScheme.primary else Color.Unspecified,
        ) {
            PillButton(if (b != null) "Redo" else "Flatten", primary = true, enabled = !busy && !frozen) {
                busy = true
                scope.launch {
                    vm.work.flattenNote = when (vm.flatten()) {
                        null -> NO_PICTURE_YET
                        is FlattenResult.Ok -> null
                        is FlattenResult.NotUniform -> FLATTEN_REFUSED
                    }
                    busy = false
                }
            }
            PillButton("Clear", enabled = b != null) { vm.clearFlatten(); vm.work.flattenNote = null }
        }
        Text(
            problem ?: if (b != null) FLATTEN_CLEARED else FLATTEN_HINT, style = MaterialTheme.typography.bodySmall,
            color = if (problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * A compact 32 dp chip (the kind picker, the marker toggles): filled while selected, outlined otherwise. Narrower
 * than FilterChip, so the four kinds and Clear fit one row of the portrait panel. [single]: one of a group (announced
 * as a radio button); else an on/off choice of its own (a checkbox).
 */
@Composable
internal fun SmallChip(
    label: String, selected: Boolean, modifier: Modifier = Modifier, single: Boolean = true, enabled: Boolean = true, onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    val c = MaterialTheme.colorScheme
    Box(
        modifier.alpha(if (enabled) 1f else 0.38f).height(32.dp).clip(shape)
            .then(if (selected) Modifier.background(c.secondaryContainer) else Modifier.border(1.dp, c.outline, shape))
            .then(
                if (single) Modifier.selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
                else Modifier.toggleable(selected, enabled = enabled, role = Role.Checkbox) { onClick() },
            ).padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        FitText(label, style = MaterialTheme.typography.labelLarge, color = if (selected) c.onSecondaryContainer else c.onSurface)
    }
}

/** Clear all tools: a round bin button. */
@Composable
internal fun ClearButton(enabled: Boolean, onClick: () -> Unit) {
    val color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.38f)
    OutlinedIconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(32.dp).semantics { contentDescription = "Clear tools" }) {
        Canvas(Modifier.size(16.dp)) {
            val u = size.width / 16f
            val stroke = Stroke(width = 1.6f * u)
            drawPath(Path().apply {
                moveTo(3 * u, 4 * u); lineTo(13 * u, 4 * u)
                moveTo(6 * u, 4 * u); lineTo(6 * u, 2.5f * u); lineTo(10 * u, 2.5f * u); lineTo(10 * u, 4 * u)
                moveTo(4.5f * u, 4 * u); lineTo(5.2f * u, 13.5f * u); lineTo(10.8f * u, 13.5f * u); lineTo(11.5f * u, 4 * u)
            }, color, style = stroke)
        }
    }
}

/** The label of the line whose profile is drawn: the first one, as in the readings. */
private fun firstLineLabel(tools: List<MeasureTool>): String? = tools.firstOrNull { it.shape is Shape.Line }?.label

/** Leaf: the Δ value at the right of the picker ("= 36.5 C"), or nothing until two tools are picked. */
@Composable
private fun DeltaValue(readings: () -> Readings?, modifier: Modifier = Modifier) {
    val t = readings()?.deltaText ?: return
    FitText("= " + t.substringAfter("= "), modifier, MaterialTheme.typography.titleMedium, MaterialTheme.colorScheme.primary)
}

private const val DEFAULT_HIGH_C = 60.0
private const val DEFAULT_LOW_C = 5.0

/** "[tool] − [tool]": either set to Off removes the Δ row; it appears once two different tools are picked. */
@Composable
private fun DeltaPicker(work: PanelWork, tools: List<Pair<Int, String>>, pair: Pair<Int, Int>?, onSet: (Pair<Int, Int>?) -> Unit) {
    val ids = remember(tools) { tools.mapTo(HashSet()) { it.first } }
    val picks = work.deltaPicks.synced(pair, ids) // what is shown now, even before the effect below stores it
    LaunchedEffect(picks) { work.deltaPicks = picks }
    fun pick(first: Boolean, id: Int?) {
        val next = picks.pick(first, id, ids)
        work.deltaPicks = next
        onSet(next.commit())
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ToolMenu("First tool", tools, picks.a) { pick(true, it) }
        Text("−", style = MaterialTheme.typography.titleMedium)
        ToolMenu("Second tool", tools, picks.b) { pick(false, it) }
    }
}

@Composable
private fun ToolMenu(name: String, tools: List<Pair<Int, String>>, selected: Int?, onPick: (Int?) -> Unit) {
    val label = tools.firstOrNull { it.first == selected }?.second ?: "Off"
    PillMenu("$name: $label", face = {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }) { close ->
        DropdownMenuItem(text = { Text("Off") }, onClick = { close(); onPick(null) })
        for ((id, tool) in tools) DropdownMenuItem(text = { Text(tool) }, onClick = { close(); onPick(id) })
    }
}

/** A marker: its name, live [value] (also while off) and switch. The whole row is the switch, so it is announced once. */
@Composable
private fun MarkerRow(name: String, value: () -> String?, color: Color, on: Boolean, height: Dp, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).heightIn(min = height),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        FitText(name, Modifier.weight(1f), MaterialTheme.typography.bodyMedium)
        FitText(value() ?: "--", style = MaterialTheme.typography.bodyLarge, color = color)
        Switch(on, onCheckedChange = null)
    }
}

/**
 * An alarm: its threshold in the current unit and an on/off switch. The value button opens the keypad, also while the
 * alarm is off (then it is dim); a typed value is kept ([keptC], [onKeep]) and applies at once while the alarm is on, or when the switch turns on.
 */
@Composable
private fun AlarmRow(
    label: String, sub: String, valueC: Double?, keptC: Double, onKeep: (Double) -> Unit, unit: TempUnit, openKeypad: (KeypadRequest) -> Unit,
    onSet: (Double?) -> Unit,
) {
    val shownC = valueC ?: keptC
    // Beside the label sideways too: this control is narrow.
    PanelRow(label, panelStacked(wide = true), sub) {
        // The button shrinks its text, not the switch, when a long value ("1022.0 F" at a big font) has no room.
        PillButton(
            fieldText(shownC, unit).replace('-', '−') + " " + unit.suffix(),
            Modifier.weight(1f, fill = false).widthIn(min = 80.dp).alpha(if (valueC != null) 1f else DISABLED_ALPHA),
        ) {
            openKeypad(KeypadRequest("$label alarm", fieldText(shownC, unit), unit) { c ->
                onKeep(c)
                if (valueC != null) onSet(c)
            })
        }
        Switch(checked = valueC != null, onCheckedChange = { on ->
            if (on) onSet(shownC) else { onKeep(shownC); onSet(null) }
        }, modifier = Modifier.semantics { contentDescription = "$label alarm" })
    }
}

/** A temperature as a button ("60.0 C"); a tap opens the keypad. */
@Composable
internal fun ValueButton(c: Double, unit: TempUnit, modifier: Modifier = Modifier, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = modifier, contentPadding = PaddingValues(horizontal = 12.dp)) {
        FitText(fieldText(c, unit).replace('-', '−') + " " + unit.suffix(), style = MaterialTheme.typography.titleMedium)
    }
}
