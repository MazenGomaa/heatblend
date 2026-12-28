package io.github.mazengomaa.heatblend.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.mazengomaa.heatblend.blend.BlendMode
import io.github.mazengomaa.heatblend.blend.BlendSettings
import io.github.mazengomaa.heatblend.blend.LatencyEstimator
import io.github.mazengomaa.heatblend.live.LiveViewModel
import io.github.mazengomaa.heatblend.live.SyncMeasure
import kotlin.math.roundToInt

/** Chip text of each blend mode. */
internal fun blendModeLabel(m: BlendMode): String = when (m) {
    BlendMode.Thermal -> "Thermal"
    BlendMode.Mix -> "Mix"
    BlendMode.Photo -> "Photo"
    BlendMode.PiP -> "PiP"
}

/** For tests: the slider of the second line. */
internal const val BLEND_SLIDER_TAG = "blendSlider"

/** The label's share of the slider line. */
private const val SLIDER_LABEL = 0.36f

/**
 * Blend, three lines that stand still in every mode: the mode (a blend mode asks for the camera permission first through
 * [onMode]); a slider (the thermal opacity, on only in Mix; in PiP the sync); how the photo is aligned and the sync in use with Align...
 * ([onAlign]), whose screen holds their controls. PiP is not aligned: its third line has Measure sync. [notice], when
 * there is one, takes the third line's place.
 */
@Composable
internal fun BlendPanel(
    vm: LiveViewModel, b: BlendSettings, wide: Boolean, notice: (@Composable (stacked: Boolean) -> Unit)?, onMode: (BlendMode) -> Unit,
    onAlign: () -> Unit,
) {
    val stacked = panelStacked(wide)
    // The slider's touch height is more than what is drawn, so this gap keeps the drawn lines evenly spaced.
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        JoinedBar(BlendMode.entries, ::blendModeLabel, { it == b.mode }, Modifier.fillMaxWidth(), onClick = onMode)
        // Sliders: every step shows at once; the save and the log line come once, when the drag ends.
        if (b.mode == BlendMode.PiP) {
            SyncSlider(vm, b, stacked)
        } else {
            OpacitySlider(vm, b, b.mode == BlendMode.Mix, stacked)
        }
        when {
            notice != null -> notice(stacked)
            vm.syncMeasure != SyncMeasure.Idle -> SyncMeasureLine(vm, stacked) // in every mode: changing it does not end the measurement
            b.mode != BlendMode.PiP -> AlignLine(b, stacked, onAlign)
            else -> BlendDetails("Whole photo in a corner", "nothing to align", stacked) {
                PillButton("Measure sync") { vm.measureSync() }
            }
        }
    }
}

/** How the photo is aligned and the sync in use, and Align...; off in Thermal. */
@Composable
private fun AlignLine(b: BlendSettings, stacked: Boolean, onAlign: () -> Unit) {
    val on = b.mode != BlendMode.Thermal
    BlendDetails(alignedText(b), "sync ${b.syncMs} ms", stacked, on) { PillButton("Align…", enabled = on, onClick = onAlign) }
}

/** Whether the photo was aligned by hand or stands as the camera optics say. */
internal fun alignedText(b: BlendSettings): String = if (b.alignment != null) "Aligned by hand" else "Default alignment"

/** The third line: two short texts, one line each (they shrink), so the button never moves. */
@Composable
private fun BlendDetails(text: String, sub: String, stacked: Boolean, enabled: Boolean = true, buttons: @Composable RowScope.() -> Unit) =
    BlendLine(stacked, {
        Column(Modifier.alpha(if (enabled) 1f else DISABLED_ALPHA)) {
            FitText(text, style = MaterialTheme.typography.bodyMedium)
            FitText(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }, buttons)

/** [text] at the left and [buttons] at the right end; [stacked]: the buttons under the text. */
@Composable
internal fun BlendLine(stacked: Boolean, text: @Composable () -> Unit, buttons: @Composable RowScope.() -> Unit) {
    val gap = Arrangement.spacedBy(8.dp)
    if (stacked) {
        Column(Modifier.fillMaxWidth(), gap) {
            text()
            Row(horizontalArrangement = gap, content = buttons)
        }
    } else {
        Row(Modifier.fillMaxWidth(), gap, Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { text() }
            buttons()
        }
    }
}

/** The panel's slider line, drawn like the other 3c controls: a slim track without step marks and a bar as handle. */
@Composable
internal fun PanelSlider(
    label: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int, enabled: Boolean, stacked: Boolean,
    onDone: () -> Unit, touchHeight: Dp = LINE_HEIGHT, onChange: (Float) -> Unit,
) {
    val slider: @Composable (Modifier) -> Unit = { m ->
        SlimSlider(value, range, steps, enabled, m.testTag(BLEND_SLIDER_TAG).semantics { contentDescription = label }, onDone, touchHeight, onChange)
    }
    val text: @Composable (Modifier) -> Unit = { m ->
        FitText(label, m.alpha(if (enabled) 1f else DISABLED_ALPHA), MaterialTheme.typography.bodyMedium)
    }
    if (stacked) {
        Column(Modifier.fillMaxWidth()) {
            text(Modifier)
            slider(Modifier.fillMaxWidth())
        }
    } else {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            text(Modifier.weight(SLIDER_LABEL))
            slider(Modifier.weight(1f - SLIDER_LABEL))
        }
    }
}

/** The slider itself: a slim track without step marks and a bar as handle, [touchHeight] to the touch. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SlimSlider(
    value: Float, range: ClosedFloatingPointRange<Float>, steps: Int, enabled: Boolean, modifier: Modifier,
    onDone: () -> Unit, touchHeight: Dp = LINE_HEIGHT, onChange: (Float) -> Unit,
) = CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) { // the line's height is its touch height
    Slider(
        value, onChange, modifier, enabled, valueRange = range, steps = steps, onValueChangeFinished = onDone,
        thumb = { SliderHandle(enabled, Modifier.alpha(if (enabled) 1f else DISABLED_ALPHA), touchHeight) },
        track = { st ->
            SliderDefaults.Track(st, Modifier.height(SLIDER_TRACK), enabled, drawStopIndicator = null, drawTick = { _, _ -> }, thumbTrackGapSize = 0.dp)
        },
    )
}

private val SYNC_RANGE = BlendSettings.MIN_SYNC_MS.toFloat()..BlendSettings.MAX_SYNC_MS.toFloat()
private const val SYNC_STEPS = 59 // 10 ms each

private fun LiveViewModel.previewSync(v: Float) = previewBlend { it.copy(syncMs = (v / 10).roundToInt() * 10) }

/** The thermal picture's opacity over the photo: one setting, on the Blend panel and the Align screen. */
@Composable
internal fun OpacitySlider(vm: LiveViewModel, b: BlendSettings, enabled: Boolean, stacked: Boolean, touchHeight: Dp = LINE_HEIGHT) = PanelSlider(
    "Thermal ${(b.opacity * 100).roundToInt()} %", b.opacity.toFloat(), 0f..1f, 19, enabled, stacked, vm::commitSettings, touchHeight,
) { v -> vm.previewBlend { it.copy(opacity = (v * 20).roundToInt() / 20.0) } }

/** How much later the thermal picture is than the phone's (-300 to +300 ms). */
@Composable
internal fun SyncSlider(vm: LiveViewModel, b: BlendSettings, stacked: Boolean, touchHeight: Dp = LINE_HEIGHT) = PanelSlider(
    "Sync ${b.syncMs} ms", b.syncMs.toFloat(), SYNC_RANGE, SYNC_STEPS, true, stacked, vm::commitSettings, touchHeight,
) { vm.previewSync(it) }

/** What a refused sync measurement means, and what to do. */
internal fun syncFailText(reason: String): String = when (reason) {
    LatencyEstimator.TOO_LITTLE_MOTION -> "Nothing moved enough. Wave a hand in front of both cameras and try again."
    SyncMeasure.FROZEN -> "The picture is frozen. Unfreeze it, then measure."
    SyncMeasure.NO_CAMERA -> "No thermal camera. Connect it, then measure."
    SyncMeasure.TIMEOUT -> "No pictures came in. Try again."
    else -> "No clear match. Try again with a few quick movements."
}

private const val SYNC_RECORDING = "Measuring for 5 s: wave your hand or a warm object in front of both cameras…"
private fun syncMeasuredText(m: SyncMeasure.Measured) = "Measured: thermal ${m.lagMs} ms later"

/** A running or finished sync measurement: the Blend panel's third line, and the Align screen's Sync menu. */
@Composable
private fun SyncMeasureLine(vm: LiveViewModel, stacked: Boolean) {
    val m = vm.syncMeasure
    val text = when (m) {
        SyncMeasure.Idle -> return
        is SyncMeasure.Recording -> SYNC_RECORDING
        is SyncMeasure.Measured -> syncMeasuredText(m)
        is SyncMeasure.Failed -> syncFailText(m.reason)
    }
    val color = if (m is SyncMeasure.Failed) MaterialTheme.colorScheme.error else Color.Unspecified
    BlendLine(stacked, { Text(text, style = MaterialTheme.typography.bodySmall, color = color) }) {
        if (m is SyncMeasure.Measured) PillButton("Apply", primary = true) { vm.finishSync(true) }
        PillButton(if (m is SyncMeasure.Failed) "OK" else "Cancel") { vm.finishSync(false) }
    }
}

/** Measure sync in the Align screen's Sync menu: the button; while recording and after it, the text over its buttons. */
@Composable
internal fun SyncMeasureRow(vm: LiveViewModel) {
    if (vm.syncMeasure == SyncMeasure.Idle) PillButton("Measure sync") { vm.measureSync() } else SyncMeasureLine(vm, stacked = true)
}
