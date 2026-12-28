package io.github.mazengomaa.heatblend.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import io.github.mazengomaa.heatblend.core.Correction
import io.github.mazengomaa.heatblend.core.EmissivityResult
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.Material
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.ambientToTu
import io.github.mazengomaa.heatblend.core.sentEmissivity
import io.github.mazengomaa.heatblend.core.solveEmissivity
import io.github.mazengomaa.heatblend.core.trueFromTape
import io.github.mazengomaa.heatblend.live.EmissivityWork
import io.github.mazengomaa.heatblend.live.EmsMethod
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.live.LiveViewModel
import io.github.mazengomaa.heatblend.live.Panel
import io.github.mazengomaa.heatblend.live.Readings
import java.util.Locale
import kotlin.math.roundToInt

const val CENTRE_OVER_RANGE = "Centre over range: aim at a cooler spot"

/** The ambient (C) the camera models with: whole kelvin, as sent. */
internal fun cameraAmbientC(s: LiveSettings): Double = ambientToTu(s.ambientC) - 273.15

/** An emissivity as the app stores it: 0.01 steps, 0.01 to 1.00. */
internal fun roundEmissivity(e: Double): Double = ((e * 100).roundToInt() / 100.0).coerceIn(0.01, 1.0)

internal fun emsText(e: Double): String = String.format(Locale.US, "%.2f", e)

/** "0.95 (sent 0.953)": the setting and the value the camera applies (1/128 steps). */
internal fun emsWithSent(e: Double): String = emsText(e) + String.format(Locale.US, " (sent %.3f)", sentEmissivity(e))

/**
 * Thermocouple: ε of the surface under the centre spot, read at the current ε and ambient ([shownC], calibrated),
 * whose true value is [trueC]. Null until there is a reading and a typed value.
 */
internal fun thermocoupleResult(shownC: Double?, trueC: Double?, s: LiveSettings): EmissivityResult? {
    if (shownC == null || trueC == null || !shownC.isFinite()) return null
    return solveEmissivity(shownC, sentEmissivity(s.emissivity), cameraAmbientC(s), trueC)
}

/**
 * Tape: the tape spot (ε 0.95) gives the true temperature, the surface spot's reading gives ε. Both in shown C at
 * the current ε and ambient; NaN (saturated) or an unusable tape value gives a reason, never a NaN number.
 */
internal fun tapeResult(tapeC: Double?, surfaceC: Double?, s: LiveSettings): EmissivityResult? {
    if (tapeC == null || surfaceC == null) return null
    if (!tapeC.isFinite() || !surfaceC.isFinite()) return EmissivityResult(null, "A spot is over range: pick spots below the limit")
    val trueC = trueFromTape(tapeC, sentEmissivity(s.emissivity), cameraAmbientC(s))
    if (!trueC.isFinite()) return EmissivityResult(null, "The tape reading cannot be used: check the tape spot")
    return solveEmissivity(surfaceC, sentEmissivity(s.emissivity), cameraAmbientC(s), trueC)
}

/**
 * Find emissivity, in place of the readings panel. Thermocouple: the centre spot on the surface and the
 * true value typed on the keypad. Tape: two existing spots, one on black tape (ε 0.95), one on the bare surface.
 * Shows ε or why it cannot be found, the near-ambient warning, Apply (sets the emissivity) and Save as material.
 */
@Composable
fun EmissivityPanel(vm: LiveViewModel, s: LiveSettings, readings: () -> Readings?, openKeypad: (KeypadRequest) -> Unit) {
    val w = vm.work.emissivity // kept in the view model: a rotation does not lose the method, picks or typed value
    val cals by vm.calibrations.collectAsState()
    val correction: (Gain) -> Correction = { g -> cals[g]?.correction ?: Correction() }
    val content: @Composable (Boolean) -> Unit = { compact ->
        Column(verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp)) {
            PanelHeader("Find emissivity") { vm.closePanel() }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (m in EmsMethod.entries) SmallChip(m.label, w.method == m, Modifier.weight(1f)) { w.method = m; w.applied = null }
            }
            when (w.method) {
                EmsMethod.Thermocouple -> {
                    if (!compact) Text("Centre spot on the surface, thermocouple on the same place.", style = MaterialTheme.typography.bodySmall)
                    CentreLine(vm, s.unit, calibrated = correction) // the value the solve uses, as the centre marker shows it
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FitText("True", style = MaterialTheme.typography.bodyMedium)
                        TrueButton(w.trueC, s.unit, Modifier.weight(1f)) {
                            openKeypad(KeypadRequest("True temperature (thermocouple)", w.trueC?.let { fieldText(it, s.unit) } ?: "", s.unit) {
                                w.trueC = it; w.applied = null
                            })
                        }
                    }
                }
                EmsMethod.Tape -> TapePickers(vm, w, compact)
            }
            ResultLeaf(vm, w, s, readings, correction,
                onApply = { e ->
                    vm.updateSettings { it.copy(emissivity = e, materialName = null) }
                    w.applied = "Applied: ε ${emsWithSent(e)}"
                },
                onSave = { w.name.value = ""; w.naming = it },
            )
        }
    }
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        FitOrScroll(variants = listOf({ content(false) }, { content(true) }))
    }
    w.naming?.let { e ->
        MaterialNameDialog(e, onDismiss = { w.naming = null }, typed = w.name) { name ->
            vm.saveMaterial(Material(name, e, user = true))
            w.naming = null
            w.applied = "Saved as \"$name\""
        }
    }
}

/** Tape spot and surface spot, picked from the existing Spot tools. */
@Composable
private fun TapePickers(vm: LiveViewModel, w: EmissivityWork, compact: Boolean) {
    val tools by vm.tools.collectAsState()
    val spots = tools.filter { it.shape is Shape.Spot }.map { it.id to it.label }
    val spotIds = spots.mapTo(HashSet()) { it.first }
    // A pick whose Spot left is dropped at once, so the panel asks for a new one.
    LaunchedEffect(spotIds) { w.syncSpots(spotIds) }
    val tapeId = w.tapeId?.takeIf { it in spotIds }
    val surfaceId = w.surfaceId?.takeIf { it in spotIds }
    if (!compact || spots.size < 2) {
        Text(
            if (spots.size < 2) "Place two spots: one on black tape (ε 0.95) stuck to the surface, one on the bare surface."
            else "Tape spot on black tape (ε 0.95), surface spot on the bare surface beside it.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
    val gap = Arrangement.spacedBy(6.dp)
    val tape: @Composable RowScope.() -> Unit = {
        FitText("Tape", style = MaterialTheme.typography.bodyMedium)
        SpotDropdown(spots, tapeId, Modifier.weight(1f)) { w.tapeId = it; w.applied = null }
    }
    val surface: @Composable RowScope.() -> Unit = {
        FitText("Surface", style = MaterialTheme.typography.bodyMedium)
        SpotDropdown(spots, surfaceId, Modifier.weight(1f)) { w.surfaceId = it; w.applied = null }
    }
    // One row when it fits this font size, else one under the other (landscape at a very large font).
    BoxWithConstraints {
        if (maxWidth >= 130.dp * LocalDensity.current.fontScale) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = gap) { tape(); surface() }
        } else Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = gap) { tape() }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = gap) { surface() }
        }
    }
}

@Composable
private fun SpotDropdown(spots: List<Pair<Int, String>>, selected: Int?, modifier: Modifier, onPick: (Int?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 8.dp)) {
            FitText(spots.firstOrNull { it.first == selected }?.second ?: "Pick")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for ((id, label) in spots) DropdownMenuItem(text = { Text(label) }, onClick = { open = false; onPick(id) })
        }
    }
}

/** Leaf (panel rate): the result or its reason, the warning, Apply and Save as material. */
@Composable
private fun ResultLeaf(
    vm: LiveViewModel, w: EmissivityWork, s: LiveSettings, readings: () -> Readings?, correction: (Gain) -> Correction,
    onApply: (Double) -> Unit, onSave: (Double) -> Unit,
) {
    val applied = w.applied
    val at = vm.measuredWith(s) // a frozen picture was measured with its own ε and ambient, not today's settings
    val r: EmissivityResult? = when (w.method) {
        EmsMethod.Thermocouple -> {
            val sm = vm.calSample
            if (sm?.overRange == true) EmissivityResult(null, CENTRE_OVER_RANGE)
            else thermocoupleResult(sm?.let { correction(it.gain).apply(it.cameraC) }, w.trueC, at)
        }
        EmsMethod.Tape -> {
            val tools by vm.tools.collectAsState()
            val spotIds = tools.filter { it.shape is Shape.Spot }.mapTo(HashSet()) { it.id }
            val tapeId = w.tapeId?.takeIf { it in spotIds }
            val surfaceId = w.surfaceId?.takeIf { it in spotIds }
            val rows = readings()?.toolRows.orEmpty()
            val tape = rows.firstOrNull { it.id == tapeId }
            val surface = rows.firstOrNull { it.id == surfaceId }
            if (tape != null && surface != null && tape.id == surface.id) EmissivityResult(null, "Pick two different spots")
            else tapeResult(tape?.valueC, surface?.valueC, at)
        }
    }
    val e = r?.emissivity?.let(::roundEmissivity)
    val main = when {
        r == null -> "Now ε ${emsWithSent(s.emissivity)}"
        e == null -> r.warning ?: "Cannot solve"
        else -> "ε " + emsWithSent(e)
    }
    Text(main, style = if (e != null) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium, color = if (r != null && e == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
    if (e != null && r.warning != null) Text(r.warning, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    if (applied != null) Text(applied, style = MaterialTheme.typography.bodySmall)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { if (e != null) onApply(e) }, enabled = e != null, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp)) {
            FitText("Apply")
        }
        OutlinedButton(onClick = { if (e != null) onSave(e) }, enabled = e != null, modifier = Modifier.weight(1.6f), contentPadding = PaddingValues(horizontal = 8.dp)) {
            ButtonLabel("Save as material")
        }
    }
}

/** Asks for a material name for [e]; Save is enabled once a name is typed ([typed] holds it). */
@Composable
fun MaterialNameDialog(
    e: Double, onDismiss: () -> Unit, typed: MutableState<String> = remember { mutableStateOf("") }, onSave: (String) -> Unit,
) {
    var name by typed
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Save as material") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("ε ${emsText(e)}", style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(name, { name = it.take(40) }, label = { Text("Name") }, singleLine = true)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(name.trim()) }, enabled = name.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
