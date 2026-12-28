package io.github.mazengomaa.heatblend.ui

import androidx.compose.material3.Icon
import androidx.compose.foundation.shape.CircleShape
import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.media.AudioAttributes
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.Window
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import io.github.mazengomaa.heatblend.core.MAX_TOOLS
import io.github.mazengomaa.heatblend.core.MeasureTool
import io.github.mazengomaa.heatblend.core.REC_DOT
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.displayHeight
import io.github.mazengomaa.heatblend.core.displayWidth
import io.github.mazengomaa.heatblend.core.recordingPrefix
import io.github.mazengomaa.heatblend.core.statusText
import io.github.mazengomaa.heatblend.live.ExtrasTab
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.live.LiveViewModel
import io.github.mazengomaa.heatblend.live.MeasureTab
import io.github.mazengomaa.heatblend.live.Panel
import io.github.mazengomaa.heatblend.live.Readings
import io.github.mazengomaa.heatblend.usb.ConnState
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * Draws the picture into the given modifier; the Boolean says whether the status line, the link banner and the
 * tools-full hint go on the picture (normal views) or nowhere near it (full screen draws them in its band).
 */
private typealias Picture = @Composable (Modifier, Boolean) -> Unit

/** Readings for the text panels (throttled); read only inside the small leaf composables. */
private typealias PanelReadings = () -> Readings?

/** The readings panel, or the open tool panel in its place; the Boolean says whether the space is wide (portrait). */
private typealias Side = @Composable (Boolean) -> Unit

/** The strip under (or beside) the picture: colour bar, Freeze, Full screen. */
private typealias Strip = @Composable (Modifier) -> Unit

/** The capture buttons, placed in a row (under the readings or in the strip); the Boolean: with the Raw / Mic switches. */
private typealias Capture = @Composable RowScope.(Boolean) -> Unit

/** The readings panel's first variants carry the capture row; the later ones leave it to the strip. */
private const val CAPTURE_ROW_VARIANTS = 3

/** The picture box (letterboxed thermal image); emulator tests tap spots on it. */
const val PICTURE_TAG = "picture"
const val TOOLS_FULL_HINT = "Up to $MAX_TOOLS tools; long-press one to remove it"
/** Blend without its photo, after a phone camera error. */
internal const val PHONE_CAM_FAILED = "Phone camera not available, trying again"
private val MESSAGE_WIDTH = 240.dp

/** At least [MESSAGE_WIDTH] to lay out in: over a narrow picture (split screen) a message may reach past its sides. */
private fun Modifier.overPicture(): Modifier = layout { m, c ->
    val p = m.measure(c.copy(minWidth = 0, maxWidth = maxOf(c.maxWidth, MESSAGE_WIDTH.roundToPx())))
    layout(minOf(p.width, c.maxWidth), p.height) { p.place((minOf(p.width, c.maxWidth) - p.width) / 2, 0) }
}
private const val HINT_MS = 3000L
private const val TOUCH_RADIUS_DP = 20f

/**
 * The live view: landscape, portrait or full screen, chosen by [chooseLayout].
 *
 * Frame-rate state (picture, markers, tools' values, status on the picture) is read only inside ThermalImage's draw
 * block, and the throttled panel readings only inside small leaf composables. The layout skeleton recomposes only on
 * link, settings, rotation, panel, Freeze or full-screen changes, never per frame or per drag step.
 *
 * Gestures on the picture (every layout): two fingers zoom ([PictureZoom]). With Measure > Tools > Draw on: tap empty
 * adds a spot, drag from empty draws the panel's kind, drag a tool moves it, long-press a tool removes it; with it off
 * one finger moves the zoomed picture.
 */
@Composable
fun LiveScreen(vm: LiveViewModel, onOpenSettings: () -> Unit, onOpenGallery: () -> Unit) {
    val conn by vm.connState.collectAsState()
    val settings by vm.settings.collectAsState()
    val toolsState = vm.tools.collectAsState()
    val rotation = rememberDisplayRotation()
    val orientation = effectiveOrientation(settings.orientation, rotation)
    SideEffect { vm.displayRotation = rotation }
    val phoneInfo by vm.phoneInfo.collectAsState()
    val blendView = remember(settings.blend, rotation, settings.orientation.flipX, phoneInfo) {
        vm.blendView(settings.blend, rotation, settings.orientation.flipX, phoneInfo)
    }
    val photoBitmap: () -> Bitmap? = remember(vm) { { vm.photo } }
    val inset = remember { FloatArray(4) }
    val zoom = remember(orientation) { PictureZoom() } // a turned picture starts whole again
    val fullScreen = vm.fullScreen
    ImmersiveMode(fullScreen)
    // Back would close the app on some phones, which ends a recording and loses a log: leave as Home does. First, so
    // every other Back below comes before it.
    val context = LocalContext.current
    val keepOpen by remember(vm) { derivedStateOf { vm.recording != null || vm.logRunning || vm.logUnsaved } }
    BackHandler(enabled = keepOpen) { context.findActivity()?.moveTaskToBack(true) }
    BackHandler(enabled = fullScreen) { vm.fullScreen = false }
    var keypad by remember { mutableStateOf<KeypadRequest?>(null) }
    val closeKeypad: () -> Unit = remember { { keypad = null } }
    BackHandler(enabled = !fullScreen && vm.panel != Panel.None && keypad == null) { vm.closePanel() }
    BackHandler(enabled = !fullScreen && keypad != null) { keypad = null }

    val hasPicture = vm.hasPicture
    // While recording: a red dot and the elapsed time first ("● 01:05 - 25 fps - Normal").
    val status: () -> String = remember(vm) {
        { (vm.recording?.let { recordingPrefix(it.elapsedMs) } ?: "") + statusText(vm.status, vm.panelReadings?.smallTarget == true) }
    }
    val placeholder: () -> String = remember(vm) { { if (vm.status.calibrating) "Calibrating..." else "Waiting for picture..." } }
    val panel: PanelReadings = remember(vm) { { vm.panelReadings } }
    val markers: () -> Readings? = remember(vm) { { vm.extremes.value } }
    val tools: () -> List<MeasureTool> = remember(toolsState) { { toolsState.value } }

    val previewState = remember { mutableStateOf<Shape?>(null) }
    val preview: () -> Shape? = remember(previewState) { { previewState.value } }
    var hintSeq by remember { mutableIntStateOf(0) }
    var hintShown by remember { mutableStateOf(false) }
    LaunchedEffect(hintSeq) {
        if (hintSeq == 0) return@LaunchedEffect
        hintShown = true
        delay(HINT_MS)
        hintShown = false
    }
    // One hint line at a time: a photo's outcome ("Saved HeatBlend_...") wins over the tools-full hint.
    val phoneCamFailed by vm.phoneCamFailed.collectAsState()
    val hint = vm.captureMessage ?: if (hintShown) TOOLS_FULL_HINT else if (phoneCamFailed) PHONE_CAM_FAILED else null
    val view = LocalView.current
    val handler = remember(vm, view) {
        ImageGestureHandler(
            editor = object : ToolEditor {
                override val tools: List<MeasureTool> get() = vm.tools.value
                override fun add(shape: Shape) = vm.addTool(shape)
                override fun move(id: Int, dx: Int, dy: Int) = vm.moveTool(id, dx, dy)
                override fun remove(id: Int) = vm.removeTool(id)
            },
            kind = { vm.drawKind },
            onPreview = { previewState.value = it },
            onFull = { hintSeq++ },
            onRemoved = { view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) },
            tapFirst = { x, y ->
                val hit = inset[2] > 0f && x >= inset[0] && x <= inset[0] + inset[2] && y >= inset[1] && y <= inset[1] + inset[3]
                if (hit) vm.nextPipCorner()
                hit
            },
            enabled = { vm.touchEdits },
        )
    }
    val touchRadius = TOUCH_RADIUS_DP * LocalDensity.current.density
    // Android opens a USB camera only for an app holding CAMERA (no USB dialog without it): ask for it first, once by
    // itself, then again from the banner's Connect; either answer retries the connect.
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        vm.onCameraAnswer(granted, !granted && deniedForGood(context, Manifest.permission.CAMERA))
    }
    val askCamera: () -> Unit = remember(cameraPermission) { { cameraPermission.launch(Manifest.permission.CAMERA) } }
    val cameraBlocked = Manifest.permission.CAMERA in vm.blockedPermissions
    val connect: () -> Unit = remember(vm, askCamera, context) {
        {
            when {
                vm.connState.value != ConnState.NeedCameraPermission -> vm.connect()
                Manifest.permission.CAMERA in vm.blockedPermissions -> openAppSettings(context)
                else -> askCamera()
            }
        }
    }
    LaunchedEffect(conn) {
        if (conn == ConnState.NeedCameraPermission && !vm.cameraPermissionAsked) {
            vm.cameraPermissionAsked = true
            askCamera()
        }
    }
    val photo: () -> Unit = remember(vm, orientation) { { vm.takePhoto(orientation) } }
    // Mic switch: asks for the microphone first (denied: the switch stays off, with a message;
    // denied for good: a dialog offers the phone's settings). Android 13+: the first
    // recording asks once for notifications (denied only hides the recording notification).
    var micDialog by remember { mutableStateOf(false) }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        micDialog = !granted && deniedForGood(context, Manifest.permission.RECORD_AUDIO)
        vm.onMicPermission(granted, blocked = micDialog, message = !micDialog)
    }
    if (micDialog) MicBlockedDialog(onOpen = { micDialog = false; openAppSettings(context) }, onDismiss = { micDialog = false })
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val video: () -> Unit = remember(vm, orientation) {
        {
            if (vm.recording == null && vm.shouldAskNotifications()) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            vm.toggleRecording(orientation)
        }
    }
    val onMic: (Boolean) -> Unit = remember(vm) {
        { on -> if (on && !vm.micAllowed) micPermission.launch(Manifest.permission.RECORD_AUDIO) else vm.setRecordAudio(on) }
    }
    val onRaw: (Boolean) -> Unit = remember(vm) { { vm.setRecordRaw(it) } }
    val recording = vm.recording != null
    val record = RecordControls(recording, settings.recordRaw, settings.recordAudio, vm.rawAllowed, video, onRaw, onMic)
    val captureRow: Capture = remember(photo, record) { { switches -> CaptureButtons(photo, record, switches) } }
    // Set by the readings panel's FitOrScroll: true when the capture row did not fit under the readings.
    var captureInStrip by remember { mutableStateOf(false) }
    val picture: Picture = { m, onPicture ->
        Box(m) {
            ThermalImage(
                { vm.bitmap }, vm.frameTick, hasPicture, markers, settings, orientation, if (onPicture) status else null,
                placeholder, tools, preview,
                Modifier.fillMaxSize().testTag(PICTURE_TAG).pictureZoom(zoom, orientation) { !vm.touchEdits }
                    .imageGestures(handler, orientation, touchRadius, zoom),
                blendView, photoBitmap, inset, focusArea = { vm.focusOpen }, focusEdges = { vm.focusEdges },
                zoom = zoom,
            )
            ToolBackExclusion({ if (vm.touchEdits) tools() else emptyList() }, orientation, touchRadius, zoom)
            ZoomChip(zoom, Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp))
            if (onPicture) {
                // Over the picture, so the picture never moves when the banner comes and goes.
                ConnBanner(conn, cameraBlocked, connect, Modifier.align(Alignment.TopCenter).overPicture())
                if (hint != null) Hint(hint, Modifier.align(Alignment.BottomCenter).padding(bottom = 44.dp).overPicture())
            }
        }
    }
    val openPanel = vm.panel
    val rail = remember(onOpenSettings, onOpenGallery, openPanel) { railTools(vm, openPanel, onOpenSettings, onOpenGallery) }
    // Portrait: while Measure or Extras is open its sub-tabs take the bottom bar (the panel then gets the full width).
    val measureTab = vm.measureTab
    val extrasTab = vm.extrasTab
    val menu = remember(openPanel, measureTab, extrasTab) {
        when (openPanel) {
            Panel.Measure -> measureBar(vm, measureTab)
            Panel.Extras -> extrasBar(vm, extrasTab)
            else -> null
        }
    }
    val bottomBar: @Composable () -> Unit = {
        if (menu != null) MenuBarView(menu)
        else ToolBar(rail, vertical = false, Modifier.background(MaterialTheme.colorScheme.surface))
    }
    val openKeypad: (KeypadRequest) -> Unit = remember { { keypad = it } }
    LaunchedEffect(openPanel) { keypad = null } // the keypad belongs to the panel that opened it
    // What can change which readings variant fits: the rows shown, not their values.
    val rawShown = vm.rawAllowed
    val readingsKey: () -> Any? = {
        readingsPanelKey(vm.panelReadings, settings, listOf(recording, settings.recordRaw, settings.recordAudio, rawShown))
    }
    val side: Side = { wide ->
        when (openPanel) {
            // Each panel fits the space it gets (compact variants first); only if nothing fits does it scroll.
            // The capture row goes right under the readings; when no variant has room for it at full size, the
            // capture buttons move into the strip (next to Freeze / Full screen) and the readings get the whole area.
            Panel.None -> FitOrScroll(
                onChoice = { i -> (i >= CAPTURE_ROW_VARIANTS).let { if (it != captureInStrip) captureInStrip = it } },
                variants = listOf(
                    { ReadingsPanel(panel, settings, 1, captureRow) },
                    { ReadingsPanel(panel, settings, 2, captureRow) },
                    { ReadingsPanel(panel, settings, 2, captureRow, compact = true) }, // Hottest/Coldest/Centre on one line frees a row
                    { ReadingsPanel(panel, settings, 1, null) },
                    { ReadingsPanel(panel, settings, 2, null) },
                    { ReadingsPanel(panel, settings, 2, null, compact = true) }, // else scrolls
                ),
                stableKey = readingsKey,
            )
            else -> ToolPanel(vm, openPanel, settings, panel, openKeypad, askCamera, wide)
        }
    }
    val frozen = vm.frozen
    val freeze: () -> Unit = remember(vm) { { vm.toggleFreeze() } }
    val stripCapture = if (openPanel == Panel.None && captureInStrip) captureRow else null
    val strip: Strip = { m -> PictureStrip(m, panel, settings, frozen, freeze, stripCapture) { vm.fullScreen = true } }
    val ratio = orientation.displayWidth().toFloat() / orientation.displayHeight()
    // Calibrate and Find emissivity need more rows than the panel area has: like the keypad, they take the place of
    // the strip, the panel and (portrait) the tool bar; Close or Back returns.
    val takeover = openPanel == Panel.Calibrate || openPanel == Panel.Emissivity
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        when (chooseLayout(maxWidth.value, maxHeight.value, fullScreen)) {
            LiveMode.LandscapeNormal -> LandscapeLayout(picture, ratio, rail, strip, side, keypad, closeKeypad, takeover)
            LiveMode.PortraitNormal -> PortraitLayout(picture, ratio, bottomBar, strip, side, keypad, closeKeypad, takeover)
            LiveMode.Full -> FullLayout(
                conn, cameraBlocked, connect, picture, ratio, maxHeight > maxWidth, panel, settings, status, hint, frozen, freeze, photo,
                recording, video, focus = if (vm.focusOpen) ({ FocusReadout(vm) }) else null,
            ) { vm.fullScreen = false }
        }
    }
}

/** While zoomed: how much, on the picture; a tap shows the whole picture again. Under the hint line, between the PiP corners. */
@Composable
private fun ZoomChip(zoom: PictureZoom, modifier: Modifier) {
    if (!zoom.zoomed) return
    val text = String.format(Locale.US, "%.1fx", zoom.scale)
    Box(
        modifier.height(36.dp).clip(RoundedCornerShape(18.dp)).background(SEE_THROUGH)
            .clickable(onClickLabel = "show the whole picture", role = Role.Button) { zoom.reset() }
            .semantics { contentDescription = "Zoom $text" }.padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) { Text("$text  ✕", color = Color.White, style = MaterialTheme.typography.labelLarge, maxLines = 1) }
}

/**
 * One alarm buzz each time [onsets] increments (an alarm turned on), not on the first composition. Uses the
 * vibrator with alarm usage, not touch feedback: some phones drop touch feedback on Mute.
 */
@Composable
internal fun AlarmHaptic(onsets: State<Int>) {
    val ctx = LocalContext.current
    LaunchedEffect(onsets, ctx) {
        var last = onsets.value
        snapshotFlow { onsets.value }.collect { n ->
            if (n != last) {
                last = n
                alarmBuzz(ctx)
            }
        }
    }
}

private val ALARM_PATTERN = longArrayOf(0, 150, 100, 150) // off, on, off, on (ms): two short pulses

private fun alarmBuzz(ctx: Context) {
    val vibrator = if (Build.VERSION.SDK_INT >= 31) {
        ctx.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION") ctx.getSystemService(Vibrator::class.java)
    } ?: return
    if (!vibrator.hasVibrator()) return
    val effect = VibrationEffect.createWaveform(ALARM_PATTERN, -1)
    if (Build.VERSION.SDK_INT >= 33) {
        vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
    } else {
        @Suppress("DEPRECATION")
        vibrator.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
    }
}

/**
 * A short message over the picture (tools full, photo saved), see-through. A last word too long to wrap (a file name,
 * "Saved HeatBlend_20261109_101500") goes on its own line and shrinks to fit a narrow band.
 */
@Composable
private fun Hint(text: String, modifier: Modifier) {
    val style = MaterialTheme.typography.bodyMedium
    val last = text.substringAfterLast(' ')
    Surface(color = SEE_THROUGH, shape = RoundedCornerShape(8.dp), modifier = modifier.padding(horizontal = 12.dp)) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            if (last.length > LONG_WORD && last != text) {
                Text(text.substringBeforeLast(' '), color = Color.White, style = style)
                FitText(last, style = style, color = Color.White, minScale = 0.35f)
            } else {
                Text(text, color = Color.White, style = style)
            }
        }
    }
}

/** Longer words than this (characters) in a [Hint] get their own shrinking line. */
private const val LONG_WORD = 14

/**
 * Tool rail left, the picture (as tall as the window allows while leaving the side column room, see [pictureSizeDp];
 * never changed by panels), then the strip (colour bar, Freeze, Full screen) over the readings or the open panel on
 * the right. The keypad takes the strip's and the panel's place.
 */
@Composable
private fun LandscapeLayout(
    picture: Picture, ratio: Float, tools: List<Tool>, strip: Strip, side: Side, keypad: KeypadRequest?,
    closeKeypad: () -> Unit, takeover: Boolean,
) {
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val (pw, ph) = pictureSizeDp(maxWidth.value, maxHeight.value, ratio, landscape = true, LANDSCAPE_RESERVE_DP)
        Row(Modifier.fillMaxSize()) {
            ToolBar(
                tools, vertical = true,
                Modifier.fillMaxHeight().width(84.dp).background(MaterialTheme.colorScheme.surface)
                    .verticalScroll(rememberScrollState()).padding(vertical = 4.dp),
            )
            Box(Modifier.fillMaxHeight().width(pw.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(pw.dp, ph.dp)) { picture(Modifier.fillMaxSize(), true) }
            }
            KeypadHost(keypad, closeKeypad, Modifier.weight(1f).fillMaxHeight()) {
                if (takeover) {
                    PanelArea(side, false, Modifier.fillMaxSize())
                } else {
                    Column(Modifier.fillMaxSize()) {
                        strip(Modifier.fillMaxWidth())
                        PanelArea(side, false, Modifier.weight(1f).fillMaxWidth())
                    }
                }
            }
        }
    }
}

/**
 * The picture (as wide as the window allows while leaving room for the controls under it, see [pictureSizeDp];
 * opening panels, adding tools or typing never changes it), the strip under it, the readings or the open panel in
 * the space left, the tool bar at the bottom. The keypad takes the place of the strip, the panel and the tool bar.
 * A window too short for the picture and the controls (split screen) scrolls; the keypad then comes into view by itself.
 */
@Composable
private fun PortraitLayout(
    picture: Picture, ratio: Float, bottom: @Composable () -> Unit, strip: Strip, side: Side, keypad: KeypadRequest?,
    closeKeypad: () -> Unit, takeover: Boolean,
) {
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val (pw, ph) = pictureSizeDp(maxWidth.value, maxHeight.value, ratio, landscape = false, PORTRAIT_RESERVE_DP)
        val controls = if (keypad != null || takeover) PORTRAIT_MIN_KEYPAD_DP else PORTRAIT_MIN_CONTROLS_DP
        val short = maxHeight.value - ph < controls
        val scroll = rememberScrollState()
        LaunchedEffect(keypad != null, short) { if (keypad != null && short) scroll.scrollTo(Int.MAX_VALUE) }
        Column(Modifier.fillMaxSize().then(if (short) Modifier.verticalScroll(scroll) else Modifier)) {
            Box(Modifier.fillMaxWidth().height(ph.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(pw.dp, ph.dp)) { picture(Modifier.fillMaxSize(), true) }
            }
            KeypadHost(keypad, closeKeypad, (if (short) Modifier.height(controls.dp) else Modifier.weight(1f)).fillMaxWidth()) {
                if (takeover) {
                    PanelArea(side, true, Modifier.fillMaxSize())
                    return@KeypadHost
                }
                Column(Modifier.fillMaxSize()) {
                    strip(Modifier.fillMaxWidth())
                    PanelArea(side, true, Modifier.weight(1f).fillMaxWidth())
                    bottom()
                }
            }
        }
    }
}

/** The readings or the open panel in its fixed area (each panel fits it or scrolls; see `side`). */
@Composable
private fun PanelArea(side: Side, wide: Boolean, modifier: Modifier) {
    Box(modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { side(wide) }
}

/**
 * [content] (strip, panel, tool bar), with the keypad over all of it while [keypad] is set. Drawn over, not in its
 * place, so the panel stays composed and keeps its state (a typed alarm value, the scroll position, the Δ picks); while
 * covered, TalkBack does not see it.
 */
@Composable
private fun KeypadHost(keypad: KeypadRequest?, closeKeypad: () -> Unit, modifier: Modifier, content: @Composable () -> Unit) {
    Box(modifier) {
        Box(if (keypad != null) Modifier.clearAndSetSemantics { } else Modifier) { content() }
        if (keypad != null) {
            NumberKeypad(
                keypad, closeKeypad,
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).pointerInput(Unit) {
                    // Taps between the keys stop here instead of reaching the panel underneath.
                    awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
                },
            )
        }
    }
}

/**
 * Only the picture (whole, as large as the window allows while leaving the bands room), with black bands around it
 * and nothing on it but its markers and tools.
 * Portrait: above, the status and the marker readings (the link banner and the tools-full hint cover them, so the
 * picture never moves); below, the colour bar across the band, Freeze and Exit under it on the right (where the
 * strip's buttons sit in the normal view), then the tool grid.
 * Landscape: left, the banner, status, marker readings and tool grid; right, the colour bar with Photo, Video (Stop while
 * recording), Freeze and Exit (wrapping onto more lines when the band is too narrow for all of them). The Raw and Mic
 * switches are only in the normal view.
 * [hint] (photo saved, tools full) shows in the banner's place while it lasts. While Extras > Focus is open, the focus
 * readout ([focus]) follows the tool grid in both.
 * A window too small for the bands (split screen, a very large font on a small phone): only the picture, as large as it
 * fits, with the status, the banner and the hint on it, and the buttons beside or under it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FullLayout(
    conn: ConnState, cameraBlocked: Boolean, onConnect: () -> Unit, picture: Picture, ratio: Float, tall: Boolean, readings: PanelReadings,
    settings: LiveSettings, status: () -> String, hint: String?, frozen: Boolean, onFreeze: () -> Unit,
    onPhoto: () -> Unit, recording: Boolean, onVideo: () -> Unit,
    /** The focus aid's readout while Extras > Focus is open, under the readings; null = none. */
    focus: (@Composable () -> Unit)?, onExit: () -> Unit,
) {
    val grid: @Composable (Modifier) -> Unit = { m ->
        FitOrScroll(m, listOf({ ToolGrid(readings, settings.unit) }, { ToolGrid(readings, settings.unit, columns = 2) }))
    }
    val buttons: @Composable () -> Unit = {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PhotoButton(onPhoto)
            VideoButton(recording, onVideo)
            RoundIconButton(if (frozen) "Live" else "Freeze", { FreezeIcon(frozen) }, onFreeze)
            RoundIconButton("Exit full screen", { FullScreenIcon(exit = true) }, onExit)
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        val fontScale = LocalDensity.current.fontScale
        val reserve = if (tall) fullPortraitReserveDp(fontScale) else fullLandscapeReserveDp(fontScale)
        val (pw, ph) = pictureSizeDp(maxWidth.value, maxHeight.value, ratio, landscape = !tall, reserve, minShort = 0f)
        if (minOf(pw, ph) < MIN_PICTURE_DP) {
            FullSmall(picture, ratio, maxWidth.value, maxHeight.value, tall, buttons)
            return@BoxWithConstraints
        }
        val pictureBox: @Composable () -> Unit = {
            Box(Modifier.size(pw.dp, ph.dp)) { picture(Modifier.fillMaxSize(), false) }
        }
        if (tall) {
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                // The banner and the hint cover the status and readings instead of pushing the picture down; the Δ
                // line always takes its row (blank while there is no Δ), so the band keeps one height.
                Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        StatusLabel(status)
                        MarkerReadings(readings, settings)
                        DeltaLine(readings)
                    }
                    Column(Modifier.matchParentSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        // The hint stands in for the banner for its 3 s (both would not fit over the band).
                        if (hint != null) Hint(hint, Modifier) else ConnBanner(conn, cameraBlocked, onConnect)
                    }
                }
                pictureBox()
                Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    // The bar across the band, its range on the buttons' line (saves a row for the tool grid).
                    RangeBar(readings, settings, Modifier.fillMaxWidth(), labels = false)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RangeText(readings, Modifier.weight(1f))
                        buttons()
                    }
                    FitOrScroll(Modifier.weight(1f, fill = false), listOf(
                        { ToolGrid(readings, settings.unit, withDelta = false) },
                        { ToolGrid(readings, settings.unit, columns = 2, withDelta = false) },
                    ))
                    focus?.invoke()
                }
            }
        } else {
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).fillMaxHeight().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (hint != null) Hint(hint, Modifier) else ConnBanner(conn, cameraBlocked, onConnect, stacked = true)
                    StatusLabel(status)
                    MarkerReadings(readings, settings, big = false)
                    grid(Modifier.weight(1f, fill = false))
                    if (focus != null) FitOrScroll(variants = listOf(focus)) // a tall banner or hint above can take its room
                }
                pictureBox()
                Column(Modifier.width(FULL_CONTROLS_DP.dp).fillMaxHeight().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    RangeBar(readings, settings, Modifier.fillMaxWidth())
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) { buttons() }
                }
            }
        }
    }
}

/** [FullLayout] in a [w] x [h] dp window too small for its bands: the picture and the [buttons]. */
@Composable
private fun FullSmall(picture: Picture, ratio: Float, w: Float, h: Float, tall: Boolean, buttons: @Composable () -> Unit) {
    val (pw, ph) = pictureSizeDp(w, h, ratio, landscape = !tall, if (tall) FULL_SMALL_UNDER_DP else FULL_SMALL_BESIDE_DP)
    val pictureBox: @Composable () -> Unit = { Box(Modifier.size(pw.dp, ph.dp)) { picture(Modifier.fillMaxSize(), true) } }
    if (tall) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            pictureBox()
            Box(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp)) { buttons() }
        }
    } else {
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { pictureBox() }
            Box(Modifier.width(FULL_SMALL_BESIDE_DP.dp).verticalScroll(rememberScrollState()).padding(12.dp)) { buttons() }
        }
    }
}

/**
 * Under (or beside) the picture: the colour bar with the range ends, the capture buttons when the readings panel had no
 * room for them ([capture]), Freeze ("Live" while frozen), Full screen. The colour bar needs [MIN_BAR_DP] x font scale
 * for its range labels. If the capture buttons with the Raw / Mic switches leave it that much, all go on one line; else
 * if the buttons alone do, the switches are left out (a second line would take the readings' last rows; they are in
 * Settings > Video too); else (the landscape column) the capture buttons and switches go on a line of their own under the
 * bar, right-aligned like the buttons above, wrapping again if even that line is too narrow.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PictureStrip(
    modifier: Modifier, readings: PanelReadings, settings: LiveSettings, frozen: Boolean, onFreeze: () -> Unit,
    capture: Capture?, onFull: () -> Unit,
) {
    val gap = 10.dp
    val buttons: @Composable RowScope.() -> Unit = {
        RoundIconButton(if (frozen) "Live" else "Freeze", { FreezeIcon(frozen) }, onFreeze)
        RoundIconButton("Full screen", { FullScreenIcon(exit = false) }, onFull)
    }
    // On the bar's line: null = no capture buttons there, else with (true) or without (false) the switches.
    val line: @Composable (Boolean?) -> Unit = { withCapture ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap)) {
            Box(Modifier.weight(1f)) { RangeBar(readings, settings, Modifier.fillMaxWidth()) }
            if (withCapture != null) capture?.invoke(this, withCapture)
            buttons()
        }
    }
    val fontScale = LocalDensity.current.fontScale
    SubcomposeLayout(modifier.background(MaterialTheme.colorScheme.surface).padding(horizontal = 12.dp, vertical = 4.dp)) { c ->
        // Unbounded: the trial rows must never squeeze a chip (they are measured only, but their texts still get checked).
        val loose = Constraints(maxHeight = c.maxHeight)
        fun widthOf(key: String, switches: Boolean): Int = if (capture == null) 0 else {
            subcompose(key) { Row(Modifier.clearAndSetSemantics { }, horizontalArrangement = Arrangement.spacedBy(gap)) { capture(switches) } }
                .maxOfOrNull { it.measure(loose).width } ?: 0
        }
        val base = 2 * 44.dp.roundToPx() + 2 * gap.roundToPx()
        val minBar = (MIN_BAR_DP * fontScale).dp.roundToPx()
        val fits: (Int) -> Boolean = { w -> c.maxWidth - (base + w + gap.roundToPx()) >= minBar }
        // 0: one line with the switches; 1: one line without them; 2: the capture buttons on a line of their own.
        val mode = when {
            capture == null || fits(widthOf("withSwitches", true)) -> 0
            fits(widthOf("withoutSwitches", false)) -> 1
            else -> 2
        }
        // One slot for every mode: a slot left from another mode would stay composed (and in the semantics tree).
        val shown = subcompose("strip") {
            when (mode) {
                0 -> line(true)
                1 -> line(false)
                else -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    line(null)
                    FlowRow(
                        Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) { capture?.invoke(this, true) }
                }
            }
        }.map { it.measure(c.copy(minHeight = 0)) }
        val h = (shown.maxOfOrNull { it.height } ?: 0).coerceIn(c.minHeight, c.maxHeight)
        layout(c.maxWidth, h) { shown.forEach { it.place(0, 0) } }
    }
}

/** The narrowest the strip's colour bar gets at font scale 1 (dp) before the capture buttons wrap under it. */
private const val MIN_BAR_DP = 120f

/** [container]: the button's colour (null = the theme's tonal colour). */
@Composable
private fun RoundIconButton(description: String, icon: @Composable () -> Unit, onClick: () -> Unit, container: Color? = null) {
    FilledTonalIconButton(
        onClick = onClick, modifier = Modifier.size(44.dp).semantics { contentDescription = description },
        colors = if (container == null) IconButtonDefaults.filledTonalIconButtonColors()
        else IconButtonDefaults.filledTonalIconButtonColors(containerColor = container, contentColor = Color.White),
    ) {
        icon()
    }
}

/**
 * The video controls the capture buttons show: [recording] turns Video into a red Stop and hides the switches; [raw] /
 * [mic] are the "Raw data" and Mic switches (Raw only while [rawShown]: not in the Mix and Photo blend modes).
 */
internal data class RecordControls(
    val recording: Boolean, val raw: Boolean, val mic: Boolean, val rawShown: Boolean,
    val onVideo: () -> Unit, val onRaw: (Boolean) -> Unit, val onMic: (Boolean) -> Unit,
)

/**
 * The capture buttons: Photo, then Video (a red Stop while recording) with the Raw and Mic icon toggles in one capsule (while recording only
 * their space, so Stop stays where Video was).
 * (Gallery is in the tool bar: a third round button here pushed the strip's capture line under the bar on the Android 17 phone,
 * hiding the last readings row.) Buttons are always full size (44 dp). They go in one of two places with the same content: a row
 * of their own right under the readings ([ReadingsPanel], no gap), or in the strip next to Freeze / Full
 * screen when the readings panel has no room for that row. Either place wraps them onto another line when too narrow;
 * the strip may leave the switches out ([switches] false, see [PictureStrip]); Settings > Video has them as well.
 */
@Composable
internal fun RowScope.CaptureButtons(onPhoto: () -> Unit, rec: RecordControls, switches: Boolean) {
    PhotoButton(onPhoto)
    if (!switches) {
        VideoButton(rec.recording, rec.onVideo)
        return
    }
    // Video and its switches in one capsule. While recording the switches keep their place, unseen and inert: the row
    // does not recentre, so Stop is where Video was and a second tap stops instead of taking a photo.
    val shape = RoundedCornerShape(22.dp)
    Row(
        Modifier.height(44.dp).clip(shape).background(MaterialTheme.colorScheme.surface)
            .border(1.dp, CAPSULE_BORDER, shape).padding(end = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VideoButton(rec.recording, rec.onVideo)
        if (rec.rawShown) IconToggle(ToolIcons.Raw, ToolIcons.RawOff, "Raw data", rec.raw, rec.onRaw, hidden = rec.recording)
        IconToggle(ToolIcons.Mic, ToolIcons.MicOff, "Microphone", rec.mic, rec.onMic, hidden = rec.recording)
    }
}

private val CAPSULE_BORDER = Color(0xFF2C2F36)

/** Video (a red record dot), or Stop (a white square on red) while recording. */
@Composable
private fun VideoButton(recording: Boolean, onClick: () -> Unit) {
    if (recording) {
        RoundIconButton("Stop recording", { RecordIcon(stop = true) }, onClick, container = RECORD_RED)
    } else {
        RoundIconButton("Video", { RecordIcon(stop = false) }, onClick)
    }
}

/** A filled circle (record, red) or a rounded square (stop, in the content colour). */
@Composable
private fun RecordIcon(stop: Boolean) {
    val color = LocalContentColor.current
    Canvas(Modifier.size(20.dp)) {
        val w = size.width
        if (stop) {
            drawRoundRect(color, Offset(w * 0.22f, w * 0.22f), Size(w * 0.56f, w * 0.56f), CornerRadius(w * 0.08f))
        } else {
            drawCircle(RECORD_RED, radius = w * 0.3f)
        }
    }
}

/**
 * A round on/off icon in a 44 dp touch box (36 dp circle drawn): on = amber circle with [onIcon], off = no fill with
 * the crossed [offIcon], dimmed. Same size either way, so switching moves nothing (G3). [hidden]: keeps its space only
 * (not drawn, not tappable, not announced).
 */
@Composable
private fun IconToggle(
    onIcon: ImageVector, offIcon: ImageVector, description: String, on: Boolean, onChange: (Boolean) -> Unit,
    hidden: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.size(44.dp).clip(CircleShape) // a round touch highlight, not a square one
            .then(
                if (hidden) Modifier.alpha(0f).clearAndSetSemantics {}
                else Modifier.toggleable(value = on, role = Role.Switch, onValueChange = onChange)
                    .semantics { contentDescription = description },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(36.dp).clip(CircleShape).background(if (on) colors.primary else Color.Transparent),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (on) onIcon else offIcon, contentDescription = null, Modifier.size(22.dp),
                tint = if (on) colors.onPrimary else colors.onSurface.copy(alpha = 0.7f),
            )
        }
    }
}

private val RECORD_RED = Color(0xFFE53935)

@Composable
private fun PhotoButton(onPhoto: () -> Unit) = RoundIconButton("Photo", { PhotoIcon() }, onPhoto)

/** A camera: body outline with a lens circle and a small viewfinder bump. */
@Composable
private fun PhotoIcon() {
    val color = LocalContentColor.current
    Canvas(Modifier.size(20.dp)) {
        val w = size.width
        val stroke = Stroke(width = w * 0.1f)
        drawRect(color, Offset(w * 0.32f, w * 0.18f), Size(w * 0.36f, w * 0.12f))
        drawRoundRect(color, Offset(w * 0.08f, w * 0.28f), Size(w * 0.84f, w * 0.56f), CornerRadius(w * 0.1f), style = stroke)
        drawCircle(color, radius = w * 0.15f, center = Offset(w * 0.5f, w * 0.56f), style = stroke)
    }
}

/** Two bars (Freeze), or a play triangle while frozen (back to live). */
@Composable
private fun FreezeIcon(frozen: Boolean) {
    val color = LocalContentColor.current
    Canvas(Modifier.size(20.dp)) {
        val w = size.width
        if (frozen) {
            drawPath(Path().apply { moveTo(w * 0.28f, w * 0.18f); lineTo(w * 0.82f, w * 0.5f); lineTo(w * 0.28f, w * 0.82f); close() }, color)
        } else {
            drawRect(color, Offset(w * 0.25f, w * 0.2f), Size(w * 0.15f, w * 0.6f))
            drawRect(color, Offset(w * 0.6f, w * 0.2f), Size(w * 0.15f, w * 0.6f))
        }
    }
}

/** Four corners pointing out (Full screen) or in (Exit). */
@Composable
private fun FullScreenIcon(exit: Boolean) {
    val color = LocalContentColor.current
    Canvas(Modifier.size(20.dp)) {
        val w = size.width
        val a = w * 0.15f
        val b = w * 0.4f
        val stroke = Stroke(width = w * 0.1f)
        for ((sx, sy) in listOf(1f to 1f, -1f to 1f, 1f to -1f, -1f to -1f)) {
            // Corner at (cx, cy) with arms of length (b - a) towards the centre (exit) or along the edge (enter).
            val cx = if (sx > 0) (if (exit) b else a) else w - (if (exit) b else a)
            val cy = if (sy > 0) (if (exit) b else a) else w - (if (exit) b else a)
            val dx = (b - a) * sx * (if (exit) -1f else 1f)
            val dy = (b - a) * sy * (if (exit) -1f else 1f)
            drawPath(Path().apply { moveTo(cx + dx, cy); lineTo(cx, cy); lineTo(cx, cy + dy) }, color, style = stroke)
        }
    }
}

/**
 * Leaf: the colour bar (current palette) with the current range ends under it ([labels] false: the bar only), recomposing
 * only when the panel readings change.
 */
@Composable
private fun RangeBar(readings: PanelReadings, settings: LiveSettings, modifier: Modifier, labels: Boolean = true) {
    val r = readings() ?: return
    ColorBar(r.loText, r.hiText, settings.palette, modifier, labels, difference = r.diff != null)
}

/** Leaf: the current range as one line ("23.3 – 29.7 C"), beside the buttons in full screen. */
@Composable
private fun RangeText(readings: PanelReadings, modifier: Modifier) {
    val r = readings() ?: return
    FitText("${r.loText.substringBeforeLast(' ')} – ${r.hiText}", modifier, MaterialTheme.typography.labelMedium, Color.White)
}

/**
 * Leaf: the status line (recomposes only when the status changes); a leading recording dot is red. One fixed line: a
 * recording status (the dot's glyph is a pixel taller) or a long one never moves the full-screen picture under it.
 */
@Composable
private fun StatusLabel(status: () -> String) {
    val s = status()
    val text = if (!s.startsWith(REC_DOT)) AnnotatedString(s) else buildAnnotatedString {
        withStyle(SpanStyle(color = RECORD_RED)) { append(REC_DOT) }
        append(s.substring(REC_DOT.length))
    }
    FixedLines(text, 1, MaterialTheme.typography.labelMedium, color = Color.White)
}

private val SEE_THROUGH = Color(0x99000000)

/** What a tool opens: a panel on the live view, a menu (a second bar of tabs in portrait), or a screen of its own. */
internal enum class ToolKind { Panel, Menu, Screen }

/** A tool bar cell, or a tab of the Measure and Extras bars. */
internal class Tool(
    val label: String, val enabled: Boolean, val selected: Boolean = false, val description: String? = null,
    val icon: ImageVector? = null, val kind: ToolKind = ToolKind.Panel,
    val onClick: () -> Unit = {},
)

/**
 * The tools, grouped by what they open: Palette, Range and Blend toggle their panel; Measure
 * and Extras open their menu; Gallery and Settings leave the live view for their screen.
 */
internal fun railTools(vm: LiveViewModel, open: Panel, onOpenSettings: () -> Unit, onOpenGallery: () -> Unit) = listOf(
    Tool("Palette", true, open == Panel.Palette, icon = ToolIcons.Palette) { vm.togglePanel(Panel.Palette) },
    Tool("Range", true, open == Panel.Range, icon = ToolIcons.Range) { vm.togglePanel(Panel.Range) },
    Tool("Blend", true, open == Panel.Blend, icon = ToolIcons.Blend) { vm.togglePanel(Panel.Blend) },
    Tool("Measure", true, open == Panel.Measure, icon = ToolIcons.Measure, kind = ToolKind.Menu) { vm.togglePanel(Panel.Measure) },
    Tool("Extras", true, open == Panel.Extras, icon = ToolIcons.Extras, kind = ToolKind.Menu) { vm.togglePanel(Panel.Extras) },
    Tool("Gallery", true, icon = ToolIcons.Gallery, kind = ToolKind.Screen, onClick = onOpenGallery),
    Tool("Settings", true, icon = ToolIcons.Settings, kind = ToolKind.Screen, onClick = onOpenSettings),
)

internal fun measureTabs(open: MeasureTab, onTab: (MeasureTab) -> Unit) = MeasureTab.entries.map { t ->
    val icon = when (t) {
        MeasureTab.Tools -> ToolIcons.Tools
        MeasureTab.Delta -> ToolIcons.Delta
        MeasureTab.Markers -> ToolIcons.Markers
        MeasureTab.Alarms -> ToolIcons.Alarms
        MeasureTab.Flatten -> ToolIcons.Flatten
    }
    Tool(t.label, true, open == t, icon = icon) { onTab(t) }
}

internal fun extrasTabs(open: ExtrasTab, onTab: (ExtrasTab) -> Unit) = ExtrasTab.entries.map { t ->
    val icon = when (t) {
        ExtrasTab.Log -> ToolIcons.Log
        ExtrasTab.Difference -> ToolIcons.Difference
        ExtrasTab.Focus -> ToolIcons.Focus
    }
    Tool(t.label, true, open == t, icon = icon) { onTab(t) }
}

/** The portrait bottom bar while Measure is open: its sub-tabs, then Back (closes Measure, the usual bar returns). */
internal fun measureBar(open: MeasureTab, onClose: () -> Unit, onTab: (MeasureTab) -> Unit) = MenuBar(
    "Measure", ToolIcons.Measure, "Close Measure", onClose, measureTabs(open, onTab),
)

internal fun measureBar(vm: LiveViewModel, open: MeasureTab) =
    measureBar(open, onClose = { vm.panel = Panel.None }, onTab = { vm.measureTab = it })

/** The portrait bottom bar while Extras is open: its tabs, then Back (closes Extras). */
internal fun extrasBar(open: ExtrasTab, onClose: () -> Unit, onTab: (ExtrasTab) -> Unit) = MenuBar(
    "Extras", ToolIcons.Extras, "Close Extras", onClose, extrasTabs(open, onTab),
)

internal fun extrasBar(vm: LiveViewModel, open: ExtrasTab) =
    extrasBar(open, onClose = { vm.panel = Panel.None }, onTab = { vm.extrasTab = it })

/**
 * Hottest, coldest and centre side by side (each only when its marker is on), the tools as a grid ([columns] 2: two
 * tools per row, for a short panel), then the capture row right under the last reading ([capture]; null when the
 * capture buttons are in the strip).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReadingsPanel(r: PanelReadings, s: LiveSettings, columns: Int, capture: Capture?, compact: Boolean = false) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        MarkerReadings(r, s, big = !compact, inline = compact)
        ToolGrid(r, s.unit, columns = columns)
        if (capture != null) {
            // Wraps onto a second line when the panel is narrow (landscape column, big font); FitOrScroll then sees the height.
            FlowRow(
                Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                capture(true)
            }
        }
    }
}

/**
 * Everything that can change the height of a [ReadingsPanel] variant, for [FitOrScroll]'s kept choice: the marker
 * switches, the number of tool rows, whether there is a Δ line, the capture row's state ([capture]) and the shape of the
 * marker values (digits as "0": the one-line marker cells of the compact variants depend on the value's width, and
 * digits are equally wide). The values themselves are left out, so a new reading does not try the variants again.
 */
internal fun readingsPanelKey(r: Readings?, s: LiveSettings, capture: Any?): List<Any?> = listOf(
    s.showHot, s.showCold, s.showCentre, s.unit, capture, r == null, r?.toolRows?.size ?: 0, r?.deltaText != null,
    if (s.showHot) textShape(r?.hotText) else null, if (s.showCold) textShape(r?.coldText) else null,
    if (s.showCentre) textShape(r?.centreText) else null,
)

private fun textShape(t: String?): String? {
    if (t == null) return null
    val c = CharArray(t.length) { i -> if (t[i] in '0'..'9') '0' else t[i] }
    return String(c)
}

/** The camera link when not streaming: no camera, needs permission, connecting, disconnected, failed. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConnBanner(
    conn: ConnState, cameraBlocked: Boolean, onConnect: () -> Unit, modifier: Modifier = Modifier, stacked: Boolean = false,
) {
    val text = connBannerText(conn, cameraBlocked) ?: return
    val button = if (cameraBlocked && conn == ConnState.NeedCameraPermission) OPEN_SETTINGS else "Connect"
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(8.dp), modifier = modifier.padding(6.dp)) {
        if (stacked) { // a narrow band (full screen, landscape): the button under the text
            Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                Text(text, style = MaterialTheme.typography.bodyMedium)
                if (connCanRetry(conn)) TextButton(onClick = onConnect) { Text(button) }
            }
            return@Surface
        }
        // Connect moves under the text when both do not fit on one line (small phone, large font).
        FlowRow(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.align(Alignment.CenterVertically))
            if (connCanRetry(conn)) TextButton(onClick = onConnect) { Text(button) }
        }
    }
}

/** Keeps the display on while [active]. One place calls it ([AppRoot]): two would switch each other off. */
@Composable
internal fun KeepScreenOn(active: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, active) {
        view.keepScreenOn = active
        onDispose { view.keepScreenOn = false }
    }
}

/**
 * The live screen and Align hide the status bar (portrait and landscape: the picture gets its room);
 * full screen also hides the navigation bar. A swipe from the edge shows them for a moment. Leaving
 * them (Settings, Gallery) shows both again.
 */
@Composable
internal fun ImmersiveMode(fullScreen: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, fullScreen) {
        val ctl = view.context.findActivity()?.window?.let { applyImmersive(it, view, fullScreen) }
        onDispose { ctl?.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

/**
 * [ImmersiveMode]'s window flags. MainActivity also applies them before setContent when it starts on Live or Align, so
 * the first layout already has no status bar (N3: the picture is laid out once, not again when the effect runs).
 */
internal fun applyImmersive(window: Window, view: View, fullScreen: Boolean): WindowInsetsControllerCompat {
    val ctl = WindowCompat.getInsetsController(window, view)
    ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    if (fullScreen) {
        ctl.hide(WindowInsetsCompat.Type.systemBars())
    } else {
        ctl.hide(WindowInsetsCompat.Type.statusBars())
        ctl.show(WindowInsetsCompat.Type.navigationBars())
    }
    return ctl
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * The screen's rotation in quarter turns (Display.getRotation). A configuration change covers 90-degree turns; the
 * display listener also catches 180-degree turns, which do not change the configuration.
 */
@Composable
internal fun rememberDisplayRotation(): Int {
    val view = LocalView.current
    val ctx = LocalContext.current
    var rotation by remember { mutableIntStateOf(view.display?.rotation ?: 0) }
    val config = LocalConfiguration.current // a 90-degree turn changes the configuration
    DisposableEffect(ctx, view) {
        val dm = ctx.getSystemService(DisplayManager::class.java)
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayChanged(displayId: Int) {
                // also fires for refresh-rate and other changes: write the state only when the rotation really changed
                val r = view.display?.rotation ?: return
                if (r != rotation) rotation = r
            }
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
        }
        dm?.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        onDispose { dm?.unregisterDisplayListener(listener) }
    }
    return remember(config, rotation) { view.display?.rotation ?: rotation }
}
