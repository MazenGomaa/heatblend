package io.github.mazengomaa.heatblend.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.RowScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.mazengomaa.heatblend.core.FitResult
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.SMALL_TARGET_STATUS
import io.github.mazengomaa.heatblend.core.TempScale
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.core.Correction
import io.github.mazengomaa.heatblend.core.describe
import io.github.mazengomaa.heatblend.core.reasonText
import io.github.mazengomaa.heatblend.core.fitOnePoint
import io.github.mazengomaa.heatblend.core.fitTwoPoints
import io.github.mazengomaa.heatblend.live.CalSample
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.live.LiveViewModel
import io.github.mazengomaa.heatblend.live.Panel

const val CALIBRATE_HINT = "Use a known-ε target such as black tape; centre spot on the thermocouple"

/** The centre of [s] through [correction] (identity: the camera's own reading) in [unit]; ">185 C" when saturated. */
internal fun centreText(s: CalSample, gain: Gain, unit: TempUnit, correction: Correction = Correction()): String =
    TempScale(gain, unit, correction).text((s.cameraC + 273.15) * 64.0, s.overRange)

/** The fit of the taken points (camera C, true C), or null before point 1. */
internal fun previewFit(points: List<Pair<Double, Double>>): FitResult? = when (points.size) {
    0 -> null
    1 -> fitOnePoint(points[0].first, points[0].second)
    else -> fitTwoPoints(points[0].first, points[0].second, points[1].first, points[1].second)
}

/**
 * Calibrate, in place of the readings panel: the range, how to aim, the centre's camera reading and
 * whether it is steady, the true value typed on the app's keypad (current unit), Take point 1 and an optional point 2
 * (only while steady), the resulting correction or why it is refused, Save, and Reset to camera values. Points are
 * fitted against the camera's readings before any user calibration.
 */
@Composable
fun CalibratePanel(vm: LiveViewModel, s: LiveSettings, openKeypad: (KeypadRequest) -> Unit) {
    val cals by vm.calibrations.collectAsState()
    val saved = cals[vm.currentGain]
    val w = vm.work.calibrate // kept in the view model: a rotation does not lose typed values or taken points
    val points = w.points
    val fit = previewFit(points)
    val take: () -> Unit = { w.take(vm.calSample, vm.frozen) }
    val content: @Composable (Boolean) -> Unit = { compact ->
        Column(verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp)) {
            PanelHeader("Calibrate: ${vm.rangeLabel} range") { vm.closePanel() }
            Text(CALIBRATE_HINT, style = MaterialTheme.typography.bodySmall)
            CentreLine(vm, s.unit, calibrated = null)
            TakeRow(vm, s.unit, w.trueC, points.size, fit is FitResult.Ok, openKeypad, onTrue = { w.trueC = it }, onTake = take,
                onSave = {
                    val ok = fit as? FitResult.Ok
                    if (ok != null) {
                        vm.saveCalibration(ok.correction, points, w.gain)
                        w.message = "Saved: ${ok.correction.describe(s.unit)}"
                        w.points = emptyList()
                    }
                },
            )
            ResultRow(points, s.unit, fit, saved?.correction?.describe(s.unit), w.message, canReset = saved != null) {
                if (points.isNotEmpty()) { w.points = emptyList(); w.message = null }
                else { vm.resetCalibration(); w.message = "Back to the camera's values" }
            }
        }
    }
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        FitOrScroll(variants = listOf({ content(false) }, { content(true) }))
    }
}

/** A panel's title with a Close button at the end. */
@Composable
internal fun PanelHeader(title: String, onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        FitText(title, Modifier.weight(1f), MaterialTheme.typography.titleSmall)
        TextButton(onClick = onClose, contentPadding = PaddingValues(horizontal = 12.dp)) { Text("Close") }
    }
}

/**
 * Leaf: the centre reading and Steady / Not steady, plus the small-target warning, or Unfreeze while frozen (recomposes at panel rate).
 * [calibrated] null: the camera's own value, labelled "Camera" (Calibrate fits against it, so it may differ from the
 * picture's centre marker); otherwise "Centre" through the correction of the reading's gain, as the marker shows it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CentreLine(vm: LiveViewModel, unit: TempUnit, calibrated: ((Gain) -> Correction)?) {
    val sm = vm.calSample
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            (if (calibrated == null) "Camera " else "Centre ") +
                (sm?.let { centreText(it, it.gain, unit, calibrated?.invoke(it.gain) ?: Correction()) } ?: "--"),
            style = MaterialTheme.typography.titleMedium, modifier = Modifier.align(Alignment.CenterVertically),
        )
        val (label, color) = when {
            vm.frozen -> "Frozen" to MaterialTheme.colorScheme.error
            sm == null -> NO_PICTURE_YET to MaterialTheme.colorScheme.error
            sm.steady -> "Steady" to STEADY_GREEN
            else -> "Not steady" to MaterialTheme.colorScheme.error
        }
        Text(label, style = MaterialTheme.typography.labelLarge, color = color, modifier = Modifier.align(Alignment.CenterVertically))
        if (vm.frozen) { // these panels cover the Freeze button; no point can be taken, so the warning can wait
            TextButton(
                onClick = { vm.frozen = false }, Modifier.align(Alignment.CenterVertically).heightIn(min = 32.dp),
                contentPadding = PaddingValues(horizontal = 12.dp),
            ) { Text("Unfreeze") }
        } else if (sm?.smallTarget == true) {
            Text(
                SMALL_TARGET_STATUS, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
        }
    }
}

private val STEADY_GREEN = Color(0xFF7CD992)

/** True value (keypad), Take point 1 / 2 (only while the centre is steady and live) and Save. */
@Composable
private fun TakeRow(
    vm: LiveViewModel, unit: TempUnit, trueC: Double?, taken: Int, canSave: Boolean, openKeypad: (KeypadRequest) -> Unit,
    onTrue: (Double) -> Unit, onTake: () -> Unit, onSave: () -> Unit,
) {
    val sm = vm.calSample
    val canTake = sm != null && sm.steady && !vm.frozen && trueC != null
    val pad = PaddingValues(horizontal = 8.dp)
    val gap = Arrangement.spacedBy(6.dp)
    val value: @Composable RowScope.() -> Unit = {
        FitText("True", style = MaterialTheme.typography.bodyMedium)
        TrueButton(trueC, unit, Modifier.weight(1f)) {
            openKeypad(KeypadRequest("True temperature (thermocouple)", trueC?.let { fieldText(it, unit) } ?: "", unit, onDone = onTrue))
        }
    }
    val buttons: @Composable RowScope.() -> Unit = {
        Button(onClick = onTake, enabled = canTake, contentPadding = pad, modifier = Modifier.weight(1.2f)) {
            ButtonLabel(if (taken == 0) "Take point 1" else "Take point 2")
        }
        Button(onClick = onSave, enabled = canSave, contentPadding = pad, modifier = Modifier.weight(0.7f)) { FitText("Save") }
    }
    // One row when it fits this font size, else the value over the buttons (a narrow landscape column).
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= WIDE_ROW_DP.dp * LocalDensity.current.fontScale) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = gap) { value(); buttons() }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = gap) { value() }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = gap) { buttons() }
            }
        }
    }
}

/** Width (dp at font 1.0) under which a row of the Calibrate panel splits in two. */
private const val WIDE_ROW_DP = 300

/** The typed true value as a button ("37.0 C", or "Type" before one is typed). */
@Composable
internal fun TrueButton(c: Double?, unit: TempUnit, modifier: Modifier, onClick: () -> Unit) {
    if (c != null) ValueButton(c, unit, modifier, onClick)
    else OutlinedButton(onClick = onClick, modifier = modifier, contentPadding = PaddingValues(horizontal = 12.dp)) {
        ButtonLabel("Type " + unit.suffix())
    }
}

/** A button's label that wraps onto a second line (centred) when the button is too narrow for it at this font size. */
@Composable
internal fun ButtonLabel(text: String) = Text(text, textAlign = TextAlign.Center)

/**
 * The taken points and the correction they give (or why it is refused), else the saved one; then "Clear points"
 * while points are taken, otherwise "Reset to camera values".
 */
@Composable
private fun ResultRow(
    points: List<Pair<Double, Double>>, unit: TempUnit, fit: FitResult?, savedText: String?, message: String?,
    canReset: Boolean, onReset: () -> Unit,
) {
    val pts = points.withIndex().joinToString(", ") { (i, p) ->
        "P${i + 1} ${fieldText(p.first, unit)} → ${fieldText(p.second, unit)}"
    }
    val (text, error) = when {
        fit is FitResult.Ok -> "$pts: ${fit.correction.describe(unit)}" to false
        fit is FitResult.Rejected -> "$pts: ${fit.reasonText(unit)}" to true
        message != null -> message to false
        savedText != null -> "Saved correction: $savedText" to false
        else -> "No calibration: camera values" to false
    }
    val label: @Composable (Modifier) -> Unit = { m ->
        Text(
            text.replace('-', '−'), m, style = MaterialTheme.typography.bodyMedium,
            color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
        )
    }
    val button: @Composable (Modifier) -> Unit = { m ->
        OutlinedButton(
            onClick = onReset, enabled = points.isNotEmpty() || canReset, modifier = m,
            contentPadding = PaddingValues(horizontal = 8.dp),
        ) { ButtonLabel(if (points.isNotEmpty()) "Clear points" else "Reset to camera values") }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= WIDE_ROW_DP.dp * LocalDensity.current.fontScale) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                label(Modifier.weight(1.4f)); button(Modifier.weight(1f))
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { label(Modifier); button(Modifier.fillMaxWidth()) }
        }
    }
}
