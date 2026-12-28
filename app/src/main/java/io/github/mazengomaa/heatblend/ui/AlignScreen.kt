package io.github.mazengomaa.heatblend.ui

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.LayoutModifier
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mazengomaa.heatblend.blend.BlendGeometry
import io.github.mazengomaa.heatblend.blend.BlendMode
import io.github.mazengomaa.heatblend.blend.EdgeAlign
import io.github.mazengomaa.heatblend.blend.MAX_ALIGN_SCALE
import io.github.mazengomaa.heatblend.blend.MIN_ALIGN_SCALE
import io.github.mazengomaa.heatblend.blend.moveStep
import io.github.mazengomaa.heatblend.blend.sizePercent
import io.github.mazengomaa.heatblend.blend.sizeStep
import io.github.mazengomaa.heatblend.core.BlendAlignment
import io.github.mazengomaa.heatblend.core.displayHeight
import io.github.mazengomaa.heatblend.core.displayWidth
import io.github.mazengomaa.heatblend.core.fitRect
import io.github.mazengomaa.heatblend.live.AlignView
import io.github.mazengomaa.heatblend.live.LiveViewModel
import io.github.mazengomaa.heatblend.live.Readings
import io.github.mazengomaa.heatblend.live.SyncMeasure
import io.github.mazengomaa.heatblend.render.BlendView
import kotlinx.coroutines.launch

/** What Auto-align found ([r] null: no phone picture yet). */
internal fun autoAlignText(r: EdgeAlign.Result?): String = when (r) {
    null -> "No phone picture yet."
    is EdgeAlign.Result.Ok -> "Auto-aligned. Check it, then Save."
    is EdgeAlign.Result.Refused -> if (r.reason == EdgeAlign.TOO_FEW_EDGES) "Not enough outlines. Point at something with clear edges."
        else "No clear match. Align by hand."
}

/**
 * The one line under the picture, the first that applies: the phone camera failed; no phone picture yet ([ready]); a sync
 * measurement while its menu is closed ([syncOpen]: the menu says it itself); Auto-align's answer ([auto]); what to do.
 */
internal fun alignMessage(camFailed: Boolean, ready: Boolean, auto: String?, sync: SyncMeasure, syncOpen: Boolean, view: AlignView): String = when {
    camFailed -> "$PHONE_CAM_FAILED."
    !ready -> "Waiting for the phone's picture…"
    !syncOpen && sync is SyncMeasure.Recording -> "Measuring sync: wave a hand in front of both cameras."
    !syncOpen && sync != SyncMeasure.Idle -> "Sync measurement finished: open Sync."
    auto != null -> auto
    view == AlignView.Thermal -> "Thermal only: choose Both or Photo to align."
    else -> "Drag to move the photo, pinch to size it."
}

/** Photo moved by ([panX], [panY]) screen pixels and sized by [zoom] about the centre, over a picture [fitW] x [fitH]. */
internal fun alignGesture(a: BlendAlignment, panX: Float, panY: Float, zoom: Float, fitW: Float, fitH: Float): BlendAlignment {
    // On screen the photo point p sits at thermal t = c + (p - c - offset) / scale: a larger offset moves the photo
    // against the finger, a smaller scale makes the photo bigger.
    val s = (a.scale / zoom).coerceIn(MIN_ALIGN_SCALE, MAX_ALIGN_SCALE)
    return a.copy(scale = s, dx = a.dx - panX / fitW * s, dy = a.dy - panY / fitH * s)
}

/**
 * Align (layout C): the thermal picture over the live phone picture, with an arrow on each edge that moves the photo by
 * one thermal pixel; drag moves it, pinch sizes it. Under the picture (sideways: beside it) one message line, which
 * picture shows, Blend's opacity, the size steps, Auto-align and Reset; on top Cancel, the Sync menu and Save.
 */
@Composable
fun AlignScreen(vm: LiveViewModel) {
    val settings by vm.settings.collectAsState()
    val info by vm.phoneInfo.collectAsState()
    val rotation = rememberDisplayRotation()
    SideEffect { vm.displayRotation = rotation }
    val orientation = effectiveOrientation(settings.orientation, rotation)
    val b = settings.blend
    // The alignment being edited is the view model's, in the portrait frame, so a rotation keeps it. The gestures
    // and buttons read it when they act: the gesture block outlives a Reset and a rotation.
    val rotationNow by rememberUpdatedState(rotation)
    fun current(): BlendAlignment = BlendGeometry.forDisplay(vm.alignNow, rotationNow)
    val default = vm.alignmentOf(b.copy(alignment = null), info) // for its size only, which no rotation changes

    val phoneCamFailed by vm.phoneCamFailed.collectAsState()
    val aligning = vm.alignReady && vm.alignView != AlignView.Thermal
    // A second finger anywhere on the screen ends a held arrow or size button: the control sees only its own finger.
    var fingers by remember { mutableIntStateOf(0) }
    val stepping = aligning && fingers < 2
    var syncOpen by remember { mutableStateOf(false) }

    // Auto-align: any change by hand drops its answer, a late one too ([edits] tells).
    val scope = rememberCoroutineScope()
    var auto by remember { mutableStateOf<String?>(null) }
    var searching by remember { mutableStateOf(false) }
    val edits = remember { intArrayOf(0) }
    fun touched() {
        edits[0]++
        auto = null
    }
    fun move(shown: BlendAlignment) {
        touched()
        vm.moveAlign(BlendGeometry.fromDisplay(shown, rotationNow))
    }
    fun autoAlign() {
        touched()
        auto = "Aligning…"
        searching = true
        val asked = edits[0]
        val from = current()
        scope.launch {
            val r = vm.autoAlign(orientation, rotation, from)
            searching = false
            if (edits[0] != asked) return@launch
            // At the rotation it started with: the phone may have been turned meanwhile.
            if (r is EdgeAlign.Result.Ok) vm.moveAlign(BlendGeometry.fromDisplay(r.alignment, rotation))
            auto = autoAlignText(r)
        }
    }

    val work = current()
    val flipX = orientation.flipX
    val view = remember(work, rotation, flipX, info, vm.alignView, b.opacity) {
        when (vm.alignView) {
            AlignView.Thermal -> null
            AlignView.Both -> BlendView(BlendMode.Mix, b.opacity, work, vm.photoRotationDeg(rotation, info), 0, flipX)
            AlignView.Photo -> BlendView(BlendMode.Photo, b.opacity, work, vm.photoRotationDeg(rotation, info), 0, flipX)
        }
    }
    val noReadings: () -> Readings? = remember { { null } }
    val photo: () -> Bitmap? = remember(vm) { { vm.photo } }
    val picture: @Composable (Modifier) -> Unit = { m ->
        Box(
            m.testTag(ALIGN_TAG).pointerInput(orientation, aligning) {
                if (aligning) detectTransformGestures { _, pan, zoom, _ ->
                    val fit = fitRect(size.width.toFloat(), size.height.toFloat(), orientation.displayWidth(), orientation.displayHeight())
                    // The alignment is the unmirrored one: on a mirrored picture the finger moves it the other way.
                    val px = if (orientation.flipX) -pan.x else pan.x
                    move(alignGesture(current(), px, pan.y, zoom, fit.width, fit.height))
                }
            },
        ) {
            ThermalImage(
                { vm.bitmap }, vm.frameTick, vm.hasPicture, noReadings, settings.copy(showHot = false, showCold = false, showCentre = false),
                orientation, null, { "Waiting for picture..." }, { emptyList() }, { null }, Modifier.fillMaxSize(),
                view, photo,
            )
            if (aligning) {
                val arrow: @Composable (ImageVector, String, Alignment, Int, Int) -> Unit = { icon, way, at, right, down ->
                    ArrowButton(icon, "Move photo $way", stepping, Modifier.align(at).padding(8.dp)) {
                        move(moveStep(current(), right, down, orientation.displayWidth(), orientation.displayHeight(), orientation.flipX))
                    }
                }
                arrow(ToolIcons.ArrowLeft, "left", Alignment.CenterStart, -1, 0)
                arrow(ToolIcons.ArrowUp, "up", Alignment.TopCenter, 0, -1)
                arrow(ToolIcons.ArrowRight, "right", Alignment.CenterEnd, 1, 0)
                arrow(ToolIcons.ArrowDown, "down", Alignment.BottomCenter, 0, 1)
            }
        }
    }

    val topLine: @Composable (Boolean) -> Unit = { title ->
        Row(Modifier.fillMaxWidth().height(ALIGN_TOP_DP.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            PillButton("Cancel", onClick = vm::cancelAlign)
            if (title) Text("Align", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            else Spacer(Modifier.weight(1f))
            PillMenu("Sync", onOpen = { syncOpen = it }, face = {
                FitText("Sync", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }) {
                Column(Modifier.width(280.dp).then(NoIntrinsicHeight).padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp)) {
                    SyncSlider(vm, b, stacked = panelStacked(wide = true), touchHeight = SLIDER_DP.dp)
                    Text(
                        "How much later the thermal picture is than the photo.", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SyncMeasureRow(vm)
                }
            }
            PillButton("Save", primary = true, onClick = vm::saveAlign)
        }
    }
    val lines: @Composable (Modifier, Boolean) -> Unit = { m, oneLine ->
        Column(m, Arrangement.SpaceEvenly) {
            val line = Modifier.fillMaxWidth().padding(vertical = (LINE_GAP_DP / 2).dp)
            Box(line, Alignment.Center) {
                FixedLines(
                    alignMessage(phoneCamFailed, vm.alignReady, auto, vm.syncMeasure, syncOpen, vm.alignView), 1,
                    MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            JoinedBar(AlignView.entries, { it.name }, { it == vm.alignView }, line) {
                touched()
                vm.alignView = it
            }
            Box(line) { OpacitySlider(vm, b, vm.alignView == AlignView.Both, stacked = false, touchHeight = SLIDER_DP.dp) }
            val size: @Composable RowScope.() -> Unit = {
                fun step(by: Int) = move(sizeStep(current(), default, by))
                StepButton("−", "Smaller", aligning, stepping) { step(-1) }
                Box(Modifier.width(with(LocalDensity.current) { SIZE_TEXT_SP.sp.toDp() }).alpha(if (aligning) 1f else DISABLED_ALPHA), Alignment.Center) {
                    FitText("${sizePercent(work, default)} %", style = MaterialTheme.typography.bodyMedium)
                }
                StepButton("+", "Larger", aligning, stepping) { step(1) }
            }
            val buttons: @Composable RowScope.(Modifier) -> Unit = { w ->
                PillButton("Auto-align", w, enabled = aligning && !searching) { autoAlign() }
                PillButton("Reset", w, enabled = vm.alignView != AlignView.Thermal) {
                    touched()
                    vm.resetAlign()
                }
            }
            val gap = Arrangement.spacedBy(8.dp)
            if (oneLine) {
                Row(line, gap, Alignment.CenterVertically) {
                    size()
                    Spacer(Modifier.weight(1f))
                    buttons(Modifier)
                }
            } else {
                Row(line, gap, Alignment.CenterVertically) {
                    Text("Size", Modifier.weight(1f).alpha(if (aligning) 1f else DISABLED_ALPHA), style = MaterialTheme.typography.bodyMedium)
                    size()
                }
                Row(line, gap, Alignment.CenterVertically) { buttons(Modifier.weight(1f)) }
            }
        }
    }

    // The picture's size comes from the window and the font size only, so no text or state moves it.
    // The top line always stays; what does not fit under it scrolls (split screen, a very large font).
    // Status bar hidden as on the live screen; the buttons stay clear of the navigation bar and the camera cut-out
    // (on one phone they sat behind the navigation bar and could not be pressed).
    ImmersiveMode(fullScreen = false)
    BoxWithConstraints(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) fingers = awaitPointerEvent(PointerEventPass.Initial).changes.count { it.pressed }
            }
        }.safeDrawingPadding(),
    ) {
        val font = LocalDensity.current.fontScale
        val ratio = orientation.displayWidth().toFloat() / orientation.displayHeight()
        val w = maxWidth.value
        val h = maxHeight.value
        if (chooseLayout(w, h, fullScreen = false) == LiveMode.LandscapeNormal) {
            val (pw, ph) = pictureSizeDp(w, h, ratio, landscape = true, alignLandscapeReserveDp(font))
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                picture(Modifier.size(pw.dp, ph.dp))
                Column(Modifier.weight(1f).fillMaxHeight().padding(horizontal = SIDE_DP.dp)) {
                    topLine(false)
                    val room = h - ALIGN_TOP_DP
                    if (alignLinesDp(font, oneLine = false) <= room) lines(Modifier.weight(1f), false)
                    else Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { lines(Modifier, false) }
                }
            }
        } else {
            val oneLine = w >= 200f + 155f * font // the size steps and the two buttons beside each other
            val reserve = alignLinesDp(font, oneLine)
            val room = h - ALIGN_TOP_DP
            val (pw, ph) = pictureSizeDp(w, room, ratio, landscape = false, reserve)
            val side = Modifier.padding(horizontal = SIDE_DP.dp)
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(side) { topLine(w >= 150f + 150f * font) }
                if (ph <= room - reserve + 0.5f) {
                    picture(Modifier.size(pw.dp, ph.dp))
                    lines(side.weight(1f), oneLine)
                } else Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                    picture(Modifier.size(pw.dp, ph.dp))
                    lines(side, oneLine)
                }
            }
        }
    }
}

/** A menu asks its content how high it would like to be, which a text that shrinks to fit cannot answer: 0, it is measured anyway. */
private object NoIntrinsicHeight : LayoutModifier {
    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val p = measurable.measure(constraints)
        return layout(p.width, p.height) { p.place(0, 0) }
    }
    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int) = 0
    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int) = 0
}

/** An arrow on the picture: a dark disc of the full touch size. */
@Composable
private fun ArrowButton(icon: ImageVector, name: String, enabled: Boolean, modifier: Modifier, onStep: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier.size(48.dp).background(colors.background.copy(alpha = 0.72f), CircleShape).repeatingClick(enabled, name, onStep),
        Alignment.Center,
    ) { Icon(icon, contentDescription = null, Modifier.size(22.dp), tint = colors.primary) }
}

/** − or +, drawn like the other buttons; [on] shows it as usable, [enabled] lets it act (a second finger stops it without dimming it). */
@Composable
private fun StepButton(sign: String, name: String, on: Boolean, enabled: Boolean, onStep: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.alpha(if (on) 1f else DISABLED_ALPHA).repeatingClick(enabled, name, onStep)) {
        Box(Modifier.width(44.dp).heightIn(min = CONTROL_HEIGHT).border(1.dp, colors.outline, CircleShape), Alignment.Center) {
            Text(sign, Modifier.clearAndSetSemantics { }, style = MaterialTheme.typography.labelLarge, color = colors.primary)
        }
    }
}

/** The top line's height (dp): the buttons' touch height, which also holds them at the largest font. */
private const val ALIGN_TOP_DP = 48f

/** The sliders' height to the touch (dp). */
private const val SLIDER_DP = 48f

/** Left and right of the top line and the lines (dp). */
private const val SIDE_DP = 12f

/** The least gap between two lines (dp). */
private const val LINE_GAP_DP = 8f

/** The width of "100 %" between − and +, so they stand still. */
private const val SIZE_TEXT_SP = 48

/** The least height (dp) of the lines under the picture: the message, the switch, the slider, and the size and buttons in one line or two. */
internal fun alignLinesDp(fontScale: Float, oneLine: Boolean): Float {
    val f = maxOf(1f, fontScale)
    val bar = maxOf(CONTROL_HEIGHT.value, 20f * f + 2f)
    val last = if (oneLine) 1 else 2
    return 16f * f + bar + SLIDER_DP + last * bar + (3 + last) * LINE_GAP_DP + 2f // 2: rounding
}

/** Sideways: the least width (dp) beside the picture, for the top line's three buttons at any font size. */
internal fun alignLandscapeReserveDp(fontScale: Float): Float = maxOf(300f, 130f + 120f * fontScale)

const val ALIGN_TAG = "align-picture"
