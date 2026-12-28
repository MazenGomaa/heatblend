package io.github.mazengomaa.heatblend.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.mazengomaa.heatblend.core.PaletteId
import io.github.mazengomaa.heatblend.core.RangeLock
import io.github.mazengomaa.heatblend.core.RangeMode
import io.github.mazengomaa.heatblend.core.SWITCHING_STATUS
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.core.manualRangeShown
import io.github.mazengomaa.heatblend.core.rangeLabelOf
import io.github.mazengomaa.heatblend.core.rangeSliderSpan
import io.github.mazengomaa.heatblend.core.shutterHeldText
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.live.LiveViewModel
import io.github.mazengomaa.heatblend.live.Readings
import io.github.mazengomaa.heatblend.usb.ConnState
import io.github.mazengomaa.heatblend.usb.ShutterState
import java.util.Locale

private const val STEP = 0.5 // degrees in the shown unit, for − / +

private val LINE_GAP = 14.dp

/** For tests: the two-handle slider. */
internal const val RANGE_SLIDER_TAG = "rangeSlider"

/**
 * Range: the camera's own range (its gain; a fixed one is sent at once while streaming) with the shutter's menu, then the
 * colour range: Auto or Manual, and one line with its two ends and a slider. The three lines stand still: in Auto the
 * third one is grey, follows the picture and takes no touch. Sideways, small texts under the camera line say what each
 * range measures and which one runs, when there is room for them.
 */
@Composable
internal fun RangePanel(
    vm: LiveViewModel, s: LiveSettings, readings: () -> Readings?, openKeypad: (KeypadRequest) -> Unit, wide: Boolean,
) {
    val lines: @Composable (Boolean) -> Unit = { explain -> RangeLines(vm, s, readings, openKeypad, wide, explain) }
    FitOrScroll(variants = if (wide) listOf({ lines(false) }) else listOf({ lines(true) }, { lines(false) }))
}

@Composable
private fun RangeLines(
    vm: LiveViewModel, s: LiveSettings, readings: () -> Readings?, openKeypad: (KeypadRequest) -> Unit, wide: Boolean, explain: Boolean,
) {
    val stacked = panelStacked(wide)
    val manual = s.rangeMode as? RangeMode.Manual
    val ownColours = vm.diffRef != null // difference mode: this range has no effect
    Column(verticalArrangement = Arrangement.spacedBy(if (stacked) 8.dp else LINE_GAP)) {
        PanelRow("Camera", stacked) {
            JoinedBar(
                RangeLock.entries, { it.name }, { it == s.rangeLock }, Modifier.weight(1f),
                describe = { "Camera " + rangeLockText(it, s.unit) },
            ) { vm.setRangeLock(it) }
            ShutterMenu(vm)
        }
        if (explain) CameraRangeTexts(vm, s)
        PanelRow("Colours", stacked, enabled = !ownColours) {
            JoinedBar(
                listOf(false, true), { if (it) "Manual" else "Auto" }, { it == (manual != null) }, Modifier.weight(1f),
                enabled = !ownColours, describe = { if (it) "Colours Manual" else "Colours Auto" },
            ) { toManual ->
                if (toManual) vm.work.rangeNoPicture = !vm.chooseManualRange()
                else { vm.work.rangeNoPicture = false; vm.updateSettings { it.copy(rangeMode = RangeMode.Auto) } }
            }
        }
        // The pills are drawn lower than the line: less gap above it keeps the drawn lines evenly spaced.
        Box(Modifier.layoutUp(if (stacked) 0.dp else (LINE_HEIGHT - CONTROL_HEIGHT) / 2)) {
            RangeLine(vm, s, manual, ownColours, readings, openKeypad, stacked)
        }
    }
}

/** What the two camera ranges measure, and which one runs now; the second text keeps its height when it changes. */
@Composable
private fun CameraRangeTexts(vm: LiveViewModel, s: LiveSettings) {
    val gain by vm.gainFlow.collectAsState()
    val switching by vm.gainSwitching.collectAsState()
    val style = MaterialTheme.typography.bodySmall
    Column {
        FitText("${rangeLockText(RangeLock.Normal, s.unit)}, ${rangeLockText(RangeLock.High, s.unit)}", style = style)
        FixedLines(
            when {
                switching -> SWITCHING_STATUS
                s.rangeLock == RangeLock.Auto -> "Now ${rangeLabelOf(gain)}; ${autoRangeHint(s.unit)}"
                else -> "Now ${rangeLabelOf(gain)}"
            },
            2, style,
        )
    }
}

/**
 * From, the slider and To ([stacked]: the slider above the two), in the shown unit. A drag is drawn at once
 * ([LiveViewModel.rangePreview]) and saved when it ends; steps and typed values save at once. When the colour range
 * cannot be set, the reason takes the line's place and height.
 */
@Composable
private fun RangeLine(
    vm: LiveViewModel, s: LiveSettings, manual: RangeMode.Manual?, ownColours: Boolean, readings: () -> Readings?,
    openKeypad: (KeypadRequest) -> Unit, stacked: Boolean,
) {
    val unit = s.unit
    val seen = if (manual == null || vm.work.rangeNoPicture) readings() else null // read per picture in Auto only
    val noPicture = vm.work.rangeNoPicture && seen?.lockRange == null
    if (ownColours || noPicture) {
        val color = if (ownColours) Color.Unspecified else MaterialTheme.colorScheme.error
        val text = if (ownColours) DIFF_OWN_COLOURS else NO_PICTURE_YET
        Box(Modifier.fillMaxWidth().height(if (stacked) LINE_HEIGHT * 2 else LINE_HEIGHT), Alignment.CenterStart) {
            if (stacked) Text(text, style = MaterialTheme.typography.bodySmall, color = color)
            else FitText(text, style = MaterialTheme.typography.bodySmall, color = color)
        }
        return
    }
    val range = manual ?: seen?.lockRange
    val lo = range?.let { shown(it.loC, unit) } ?: 1.0 // before the first picture: any place on the track
    val hi = range?.let { shown(it.hiC, unit) } ?: 3.0
    val on = manual != null
    fun span(r: Readings?) = rangeSliderSpan(r?.coldC?.let { shown(it, unit) }, r?.hotC?.let { shown(it, unit) }, lo, hi)
    // Manual: the track is fixed from the moment it is chosen (the scene is read once, not per picture); it grows only to
    // take in a value outside it, so a handle never moves under the finger. Auto: it follows the picture.
    var kept by remember(unit, on) { mutableStateOf(span(Snapshot.withoutReadObservation { readings() })) }
    val track = when {
        !on -> span(seen)
        lo < kept.start || hi > kept.endInclusive -> rangeSliderSpan(kept.start, kept.endInclusive, lo, hi)
        else -> kept
    }
    if (on) LaunchedEffect(track) { kept = track }
    var drag by remember(on) { mutableStateOf<ClosedFloatingPointRange<Float>?>(null) }
    fun save(a: Double, b: Double) = vm.updateSettings { it.copy(rangeMode = manualRangeShown(a, b, unit)) }

    val slider: @Composable (Modifier) -> Unit = { m ->
        PaletteRangeSlider(
            drag ?: lo.toFloat()..hi.toFloat(), track.start.toFloat()..track.endInclusive.toFloat(), s.palette, on, m,
            onChange = { v ->
                drag = v
                vm.rangePreview = manualRangeShown(tenth(v.start), tenth(v.endInclusive), unit)
            },
            onEnd = {
                drag?.let { save(tenth(it.start), tenth(it.endInclusive)) }
                drag = null
                vm.rangePreview = null
            },
        )
    }
    // [seenText]: Auto's end as the colour bar has it; an over-range one (">185 C") is shown so, never as its number.
    fun text(c: Double?, seenText: String?) = when {
        c == null -> "–"
        !on && seenText?.startsWith(">") == true -> seenText.substringBeforeLast(' ')
        else -> fieldText(c, unit).replace('-', '−')
    }
    fun type(name: String, c: Double, typed: (Double) -> Unit) =
        openKeypad(KeypadRequest(name, fieldText(c, unit), unit) { typed(shown(it, unit)) })
    val from: @Composable (Modifier) -> Unit = { m ->
        NumberPill(
            text(range?.loC, seen?.loText), "From", on, m, { save(lo - STEP, hi) }, { save(minOf(lo + STEP, hi - STEP), hi) },
        ) { manual?.let { type("From", it.loC) { v -> save(v, hi) } } }
    }
    val to: @Composable (Modifier) -> Unit = { m ->
        NumberPill(
            text(range?.hiC, seen?.hiText), "To", on, m, { save(lo, maxOf(hi - STEP, lo + STEP)) }, { save(lo, hi + STEP) },
        ) { manual?.let { type("To", it.hiC) { v -> save(lo, v) } } }
    }
    if (stacked) {
        Column {
            slider(Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { from(Modifier.weight(1f)); to(Modifier.weight(1f)) }
        }
    } else {
        // A fixed width, so the slider keeps its place whatever the numbers are.
        val pill = Modifier.width(64.dp + 40.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.2f))
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            from(pill)
            slider(Modifier.weight(1f))
            to(pill)
        }
    }
}

/**
 * The two-handle slider, painted in [palette]'s colours between the handles and with its end colours outside them; not
 * [enabled]: the same in grey.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PaletteRangeSlider(
    value: ClosedFloatingPointRange<Float>, track: ClosedFloatingPointRange<Float>, palette: PaletteId, enabled: Boolean, modifier: Modifier,
    onChange: (ClosedFloatingPointRange<Float>) -> Unit, onEnd: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val stops = if (enabled) paletteStops(palette) else listOf(Color.Black, scheme.onSurface)
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) { // the line's height is its touch height
        RangeSlider(
            value = value, onValueChange = onChange, onValueChangeFinished = onEnd, valueRange = track, enabled = enabled,
            modifier = modifier.testTag(RANGE_SLIDER_TAG).alpha(if (enabled) 1f else DISABLED_ALPHA),
            startThumb = { SliderHandle(enabled) }, endThumb = { SliderHandle(enabled) },
            track = { st ->
                Canvas(Modifier.fillMaxWidth().height(SLIDER_TRACK)) {
                    val span = st.valueRange.endInclusive - st.valueRange.start
                    fun x(v: Float) = size.width * ((v - st.valueRange.start) / span).coerceIn(0f, 1f)
                    val a = x(st.activeRangeStart)
                    val round = CornerRadius(size.height / 2)
                    drawRoundRect(Brush.horizontalGradient(stops, startX = a, endX = maxOf(x(st.activeRangeEnd), a + 1f)), cornerRadius = round)
                    val line = 1.dp.toPx() // the dark end of a palette would vanish on the panel
                    drawRoundRect(
                        scheme.outline, Offset(line / 2, line / 2), Size(size.width - line, size.height - line), round, style = Stroke(line),
                    )
                }
            },
        )
    }
}

/**
 * "− 23.3 +" in one pill: steps down and up, and a tap on the number ([onType]) to type it. [name] ("From") is what
 * TalkBack puts before each part. The pill is not clipped, so Compose extends the touch areas of − and + past its ends.
 */
@Composable
internal fun NumberPill(
    value: String, name: String, enabled: Boolean, modifier: Modifier = Modifier, onDown: () -> Unit, onUp: () -> Unit, onType: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val ink = if (enabled) colors.primary else colors.onSurface
    Row(
        modifier.height(LINE_HEIGHT).alpha(if (enabled) 1f else DISABLED_ALPHA).drawBehind {
            val line = 1.dp.toPx()
            val h = CONTROL_HEIGHT.toPx() - line
            drawRoundRect(
                colors.outline, Offset(line / 2, (size.height - h) / 2), Size(size.width - line, h), CornerRadius(h / 2), style = Stroke(line),
            )
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PillPart("−", "$name down", enabled, ink, Modifier.width(32.dp), onDown)
        PillPart(value, "$name $value", enabled, ink, Modifier.weight(1f), onType)
        PillPart("+", "$name up", enabled, ink, Modifier.width(32.dp), onUp)
    }
}

@Composable
private fun PillPart(text: String, description: String, enabled: Boolean, ink: Color, modifier: Modifier, onClick: () -> Unit) {
    val press = remember { MutableInteractionSource() }
    Box(
        modifier.fillMaxHeight().clickable(press, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.fillMaxWidth().height(CONTROL_HEIGHT).clip(CircleShape).indication(press, LocalIndication.current))
        FitText(text, style = MaterialTheme.typography.labelLarge, color = ink)
    }
}

/** Places the content [by] higher without taking that room, for a line whose touch height is more than what is drawn. */
private fun Modifier.layoutUp(by: Dp) = layout { m, c ->
    val p = m.measure(c)
    val up = by.roundToPx()
    layout(p.width, (p.height - up).coerceAtLeast(0)) { p.place(0, -up) }
}

/**
 * The camera's shutter: "Shutter now" (its FFC) and the auto-shutter hold, each with what went wrong under it; either
 * failure turns the icon red. The status line shows a hold's time left.
 */
@Composable
private fun ShutterMenu(vm: LiveViewModel) {
    val shutter by vm.shutterState.collectAsState()
    val holdFailed by vm.holdFailed.collectAsState()
    val conn by vm.connState.collectAsState()
    val streaming = conn == ConnState.Streaming
    val heldS = vm.status.shutterHeldS.takeIf { streaming }
    val colors = MaterialTheme.colorScheme
    val failed = streaming && (shutter is ShutterState.Failed || holdFailed)
    PillMenu("Shutter", face = {
        Icon(ToolIcons.Shutter, contentDescription = null, Modifier.size(18.dp), tint = if (failed) colors.error else colors.onSurface)
    }) { close ->
        val small = MaterialTheme.typography.bodySmall
        if (!streaming) Text(SHUTTER_NO_CAMERA, Modifier.padding(horizontal = 12.dp, vertical = 4.dp), style = small)
        DropdownMenuItem(
            text = {
                Column {
                    Text("Shutter now")
                    if (streaming) shutterMessage(shutter)?.let {
                        Text(it, style = small, color = if (shutter is ShutterState.Failed) colors.error else Color.Unspecified)
                    }
                }
            },
            onClick = { close(); vm.shutterNow() }, enabled = streaming && shutter !is ShutterState.Waiting,
        )
        DropdownMenuItem(
            text = {
                Column {
                    Text(if (heldS != null) "End hold (${shutterHeldText(heldS).removePrefix("Shutter held ")})" else holdLabel(null))
                    if (streaming && holdFailed) Text("Shutter hold failed", style = small, color = colors.error)
                }
            },
            onClick = { close(); vm.setShutterHold(heldS == null) }, enabled = streaming,
        )
    }
}

/** A camera range's name and what it measures in [unit] (Normal −20…150 C, High up to about 550 C; from the camera's manual). */
internal fun rangeLockText(l: RangeLock, unit: TempUnit): String {
    fun t(c: Double) = String.format(Locale.US, "%.0f", shown(c, unit)).replace('-', '−')
    return when (l) {
        RangeLock.Auto -> "Auto"
        RangeLock.Normal -> "Normal ${t(-20.0)}…${t(150.0)} ${unit.suffix()}"
        RangeLock.High -> "High to ~${if (unit == TempUnit.F) "1020" else "550"} ${unit.suffix()}"
    }
}

/** What Auto does, in [unit]: the policy's thresholds (camera C 135 / 125, [io.github.mazengomaa.heatblend.core.GainPolicy]). */
internal fun autoRangeHint(unit: TempUnit): String {
    fun t(c: Double) = String.format(Locale.US, "%.0f", shown(c, unit))
    return "switches by itself above ${t(135.0)} ${unit.suffix()} and back below ${t(125.0)} ${unit.suffix()}"
}

/** What the newest "Shutter now" did, for the line under it in the menu; null before any. */
internal fun shutterMessage(st: ShutterState): String? = when (st) {
    ShutterState.Idle -> null
    is ShutterState.Waiting -> "Camera not ready, retrying…"
    ShutterState.Done -> "Shutter done"
    is ShutterState.Failed -> if (st.error != null) "Shutter failed: ${st.error}" else "Shutter failed"
}

/** The hold's label: what it does, or the time left while held ([heldS] seconds). */
internal fun holdLabel(heldS: Int?): String = if (heldS != null) shutterHeldText(heldS) else "Hold shutter (2 min)"

/** Why the shutter controls are off without a camera. */
internal const val SHUTTER_NO_CAMERA = "Connect the camera to use its shutter"

private fun shown(c: Double, unit: TempUnit) = if (unit == TempUnit.F) c * 9.0 / 5.0 + 32.0 else c

private fun tenth(v: Float): Double = Math.round(v * 10.0) / 10.0
