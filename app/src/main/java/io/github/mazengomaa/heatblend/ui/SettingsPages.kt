package io.github.mazengomaa.heatblend.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.core.fixed
import io.github.mazengomaa.heatblend.live.FOCUS_EDGES_FROM
import io.github.mazengomaa.heatblend.live.FOCUS_LIMITS_HIGH
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.live.LiveViewModel
import io.github.mazengomaa.heatblend.live.Panel
import io.github.mazengomaa.heatblend.live.SMOOTHING_FACTORS
import io.github.mazengomaa.heatblend.live.ambientText
import io.github.mazengomaa.heatblend.live.calibrationLine
import kotlin.math.roundToInt

// The pages behind the Settings menu, one function each.

/**
 * What the camera measures with (each value goes to it at once while streaming, and after every connect), the unit of every
 * shown and typed temperature (stored values stay in C), and the two panels on the live picture that find a value.
 */
@Composable
internal fun MeasuringPage(
    vm: LiveViewModel, s: LiveSettings, openKeypad: (KeypadRequest) -> Unit, openEmissivity: () -> Unit, openPanel: (Panel) -> Unit,
) {
    val update = vm::updateSettings
    val saved by vm.calibrations.collectAsState()
    SettingsGroup {
        OpenRow("Emissivity", emsText(s.emissivity), s.materialName, onClick = openEmissivity)
        OpenRow("Distance", "${fixed(s.distanceM, 2)} m") {
            openKeypad(distanceRequest(s.distanceM) { m -> update { it.copy(distanceM = m) } })
        }
        OpenRow("Ambient", ambientText(s)) {
            openKeypad(KeypadRequest("Ambient temperature", fieldText(s.ambientC, s.unit), s.unit, AMBIENT_MIN_C..AMBIENT_MAX_C) { c ->
                update { it.copy(ambientC = c) }
            })
        }
        ChoiceRow("Unit", TempUnit.entries, { if (it == TempUnit.F) "°F" else "°C" }, s.unit) { u -> update { it.copy(unit = u) } }
        OpenRow("Calibrate", caption = calibrationLine(saved)) { openPanel(Panel.Calibrate) }
        OpenRow("Find emissivity", caption = "Measure it with a contact thermometer") { openPanel(Panel.Emissivity) }
    }
}

/** The keypad for the distance, in metres. */
internal fun distanceRequest(distanceM: Double, onDone: (Double) -> Unit) = KeypadRequest(
    "Distance", fixed(distanceM, 2), "m", 0.0..MAX_DISTANCE_M, "0 to 200 m", decimals = 2, signed = false,
    parse = { it.toDoubleOrNull() }, onDone = onDone,
)

/** The camera's TU range is 230..500 K. */
private const val AMBIENT_MIN_C = -43.0
private const val AMBIENT_MAX_C = 226.0
private const val MAX_DISTANCE_M = 200.0 // 25600 / 128

/** How the picture looks and which way up it is; no reading changes. */
@Composable
internal fun PicturePage(vm: LiveViewModel, s: LiveSettings) {
    val update = vm::updateSettings
    SettingsGroup("Look") {
        ChoiceRow("Smooth picture", SMOOTHING_FACTORS, { if (it == 1) "Off" else "${it}x" }, s.smoothing) { k -> update { it.copy(smoothing = k) } }
        SwitchRow("Noise filter", "Removes the grain", s.noiseFilter) { on -> update { it.copy(noiseFilter = on) } }
        SwitchRow("Detail boost", "Fine detail stands out more", s.detailBoost) { on -> update { it.copy(detailBoost = on) } }
    }
    SettingsGroup("Turn and flip") {
        ChoiceRow("Rotation", (0..3).toList(), { "${it * 90}°" }, s.orientation.quarterTurnsCw) { turns ->
            update { it.copy(orientation = it.orientation.copy(quarterTurnsCw = turns)) }
        }
        SwitchRow("Flip left-right", null, s.orientation.flipX) { on -> update { it.copy(orientation = it.orientation.copy(flipX = on)) } }
        SwitchRow("Turn 180° in the camera", "From the next connect", s.mirrorCamera) { on -> update { it.copy(mirrorCamera = on) } }
    }
}

/** The focus aid (Extras > Focus): from which share of the best focus its green edges show, and its limit in the High range. */
@Composable
internal fun FocusPage(vm: LiveViewModel, s: LiveSettings) {
    val update = vm::updateSettings
    // Every step shows at once; the save comes once, when the drag ends.
    var from by remember(s.focusEdgesFrom) { mutableStateOf(s.focusEdgesFrom) }
    SettingsGroup {
        SettingRow("Green edges from $from %", "Higher is stricter", widest = "Green edges from 100 %") {
            SlimSlider(
                from.toFloat(), FOCUS_EDGES_FROM.first.toFloat()..FOCUS_EDGES_FROM.last.toFloat(), steps = 9, enabled = true,
                Modifier.controlWidth(SLIDER_WIDTH).semantics { contentDescription = "Green edges from, percent" },
                onDone = { update { it.copy(focusEdgesFrom = from) } }, touchHeight = 48.dp,
            ) { from = (it / 5).roundToInt() * 5 }
        }
        ChoiceRow("Least detail", FOCUS_LIMITS_HIGH, { it.toString() }, s.focusLimitHigh, "High camera range") { v ->
            update { it.copy(focusLimitHigh = v) }
        }
    }
}

private val SLIDER_WIDTH = 140.dp

/**
 * The video switches, as on the live screen's Raw and Mic chips (the strip leaves the chips out when it is tight). Mic
 * asks for the microphone first; Raw is hidden while raw recording is not allowed (Mix / Photo blend).
 */
@Composable
internal fun VideoPage(vm: LiveViewModel, s: LiveSettings) {
    val context = LocalContext.current
    var denied by remember { mutableStateOf(false) }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        denied = !granted
        vm.onMicPermission(granted, !granted && deniedForGood(context, Manifest.permission.RECORD_AUDIO), message = false)
    }
    SettingsGroup {
        if (vm.rawAllowed) SwitchRow("Raw data", "The video can be measured again later", s.recordRaw) { vm.setRecordRaw(it) }
        SwitchRow("Microphone", null, s.recordAudio) { on ->
            if (on && !vm.micAllowed) mic.launch(Manifest.permission.RECORD_AUDIO) else vm.setRecordAudio(on)
        }
    }
    val blocked = Manifest.permission.RECORD_AUDIO in vm.blockedPermissions
    if (blocked || denied && !vm.micAllowed) {
        Text(if (blocked) MIC_BLOCKED else MIC_DENIED, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        if (blocked) OutlinedButton(onClick = { openAppSettings(context) }) { Text(OPEN_SETTINGS) }
    }
}

/** The camera's own data, the log and the debug console. */
@Composable
internal fun AppPage(vm: LiveViewModel, onOpenDeviceInfo: () -> Unit, onOpenConsole: () -> Unit) {
    val context = LocalContext.current
    SettingsGroup {
        OpenRow("Device info", onClick = onOpenDeviceInfo)
        OpenRow("Save log", caption = "To Download/HeatBlend", arrow = false) { vm.saveLog() }
        OpenRow("Share log", arrow = false) { vm.shareLog { intent -> context.startActivity(intent) } }
        OpenRow("USB console", caption = "For fault finding", onClick = onOpenConsole)
    }
    if (vm.logMessage.isNotEmpty()) Text(vm.logMessage, style = MaterialTheme.typography.bodySmall)
}

/** A positive number typed on the phone keyboard (no minus needed); [parse] returns null for a value out of range. */
@Composable
internal fun NumberDialog(
    title: String, start: String, rangeText: String, parse: (String) -> Double?, onDismiss: () -> Unit, onDone: (Double) -> Unit,
) {
    var text by remember { mutableStateOf(start) }
    val value = parse(text.trim().replace(',', '.'))
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                text, { text = it.take(8) }, singleLine = true, isError = value == null,
                supportingText = { Text(rangeText) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
        },
        confirmButton = { TextButton(onClick = { if (value != null) onDone(value) }, enabled = value != null) { Text("Set") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
