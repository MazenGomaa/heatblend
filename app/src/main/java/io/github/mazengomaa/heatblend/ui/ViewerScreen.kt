package io.github.mazengomaa.heatblend.ui

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.mazengomaa.heatblend.capture.shareOptions
import io.github.mazengomaa.heatblend.core.MeasureTool
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.displayHeight
import io.github.mazengomaa.heatblend.core.displayWidth
import io.github.mazengomaa.heatblend.gallery.CaptureInfo
import io.github.mazengomaa.heatblend.gallery.ViewerModel
import io.github.mazengomaa.heatblend.live.Readings
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/**
 * A saved photo or raw video, re-measured: the picture as it was saved (orientation, markers, tools) with the
 * same gestures as the live view (tap adds a spot, drag draws the chosen kind or moves a tool, long-press removes), a
 * video's transport (play / pause, frame step, seek, time), the colour bar and the tabs
 * ([ViewerTab]). The top bar has Share (also the frame shown as CSV) and Delete, which asks, then [onDelete]; each
 * pauses a playing video.
 *
 * Portrait: top bar, picture, the open tab's panel, the tabs at the bottom; landscape: the picture on the left at full
 * height, the rest beside it with the tabs over the panel. The picture's size depends on the window only
 * ([pictureSizeDp]); the panel fits the space left ([FitOrScroll]). Frame-rate state is read only in the picture's draw block.
 */
@Composable
fun ViewerScreen(vm: ViewerModel, onBack: () -> Unit, onDelete: () -> Unit) {
    var over by remember(vm) { mutableStateOf<Over?>(null) }
    val open: (Over) -> Unit = { vm.pause(); over = it }
    val settings = vm.viewSettings()
    val orientation = settings.orientation
    val previewState = remember { mutableStateOf<Shape?>(null) }
    var hintSeq by remember { mutableIntStateOf(0) }
    var hintShown by remember { mutableStateOf(false) }
    LaunchedEffect(hintSeq) {
        if (hintSeq == 0) return@LaunchedEffect
        hintShown = true
        delay(VIEWER_HINT_MS)
        hintShown = false
    }
    var tab by rememberSaveable(vm) { mutableStateOf(ViewerTab.Info) }
    var info by remember(vm) { mutableStateOf<CaptureInfo?>(null) }
    LaunchedEffect(vm) { info = vm.info() }
    val view = LocalView.current
    val handler = remember(vm, view) {
        ImageGestureHandler(
            editor = object : ToolEditor {
                override val tools: List<MeasureTool> get() = vm.tools.tools
                override fun add(shape: Shape) = vm.addTool(shape)
                override fun move(id: Int, dx: Int, dy: Int) = vm.moveTool(id, dx, dy)
                override fun remove(id: Int) = vm.removeTool(id)
            },
            kind = { vm.drawKind },
            onPreview = { previewState.value = it },
            onFull = { hintSeq++ },
            onRemoved = { view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) },
        )
    }
    val touchRadius = VIEWER_TOUCH_RADIUS_DP * LocalDensity.current.density
    val readings: () -> Readings? = remember(vm) { { vm.panelReadings } }
    val picture: @Composable (Modifier) -> Unit = { m ->
        Box(m) {
            ThermalImage(
                { vm.bitmap }, vm.frameTick, vm.hasPicture, { vm.markers.value }, settings, orientation, null,
                { vm.error ?: "Loading..." }, { vm.tools.tools }, { previewState.value },
                Modifier.fillMaxSize().testTag(PICTURE_TAG).imageGestures(handler, orientation, touchRadius),
            )
            ToolBackExclusion({ vm.tools.tools }, orientation, touchRadius)
            if (hintShown) ViewerHint(TOOLS_FULL_HINT, Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp))
        }
    }
    val title = (if (vm.isVideo) "Video " else "Photo ") + timeText(vm.item.time)
    val ratio = orientation.displayWidth().toFloat() / orientation.displayHeight()
    val fontScale = LocalDensity.current.fontScale
    val hidden = over == Over.Share // a dialog hides the screen by itself
    BoxWithConstraints(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()
            .then(if (hidden) Modifier.clearAndSetSemantics { } else Modifier),
    ) {
        // [scrolls]: the page scrolls, so the panel takes the height it needs instead of fitting the space left.
        // [tabs]: the tabs stand over the panel.
        val controls: @Composable (Modifier, Boolean, Boolean, Boolean) -> Unit = { m, scrolls, tabs, wide ->
            Column(m.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (vm.isVideo) Transport(vm)
                readings()?.let { r -> ColorBar(r.loText, r.hiText, settings.palette, Modifier.fillMaxWidth()) }
                vm.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
                vm.csvMessage?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
                if (tabs) ViewerTabs(tab) { tab = it }
                key(tab) { // each tab scrolls from its top
                    FitOrScroll(if (scrolls) Modifier else Modifier.weight(1f, fill = false), listOf { ViewerTabPanel(tab, vm, readings, info, wide) })
                }
            }
        }
        if (chooseLayout(maxWidth.value, maxHeight.value, fullScreen = false) == LiveMode.LandscapeNormal) {
            val (pw, ph) = pictureSizeDp(maxWidth.value, maxHeight.value, ratio, landscape = true, VIEWER_LANDSCAPE_RESERVE_DP)
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxHeight().width(pw.dp), contentAlignment = Alignment.Center) { picture(Modifier.size(pw.dp, ph.dp)) }
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    TopBar(title, onBack, open, vm)
                    controls(Modifier.weight(1f), false, true, this@BoxWithConstraints.maxWidth.value - pw >= VIEWER_WIDE_DP)
                }
            }
        } else {
            val reserve = viewerPortraitReserveDp(fontScale, vm.isVideo, maxWidth.value)
            val (pw, ph) = pictureSizeDp(maxWidth.value, maxHeight.value, ratio, landscape = false, reserve)
            // Split screen or a very large font: the picture keeps its minimum and the page scrolls.
            val short = ph > maxHeight.value - reserve
            Column(Modifier.fillMaxSize().then(if (short) Modifier.verticalScroll(rememberScrollState()) else Modifier), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                TopBar(title, onBack, open, vm)
                Box(Modifier.fillMaxWidth().height(ph.dp), contentAlignment = Alignment.Center) { picture(Modifier.size(pw.dp, ph.dp)) }
                controls(if (short) Modifier else Modifier.weight(1f), short, short, true)
                if (!short) ViewerTabs(tab, Modifier.background(MaterialTheme.colorScheme.surface).padding(horizontal = 4.dp)) { tab = it }
            }
        }
    }
    val close = { over = null }
    when (over) {
        Over.Share -> SharePanel(
            shareTitle(vm.item), remember(vm) { shareOptions(listOf(vm.item)) }, onPick = { close(); vm.share(it) },
            onCsv = { close(); vm.exportCsv() }, csvEnabled = vm.hasPicture, onClose = close,
        )
        Over.Delete -> DeleteDialog(listOf(vm.item), onDelete = { close(); onDelete() }, onDismiss = close)
        Over.Info, null -> Unit // the facts are a tab here; the card is the gallery's
    }
}

/** Landscape: the narrowest column beside the picture that still holds the controls (dp). */
private const val VIEWER_LANDSCAPE_RESERVE_DP = 300f

/** Landscape: from this column width a label stands beside its control, as in portrait (dp). */
private const val VIEWER_WIDE_DP = 340f

/**
 * Portrait: the room under (and over) the picture: the top bar, the colour bar, a short panel and the tabs, plus a video's
 * transport and (narrow, [widthDp]) the top bar's second line. Text rows grow with the user's font size ([fontScale]).
 */
private fun viewerPortraitReserveDp(fontScale: Float, video: Boolean, widthDp: Float): Float =
    90f + 200f * maxOf(1f, fontScale) + (if (video) 52f + 20f * maxOf(1f, fontScale) else 0f) +
        (if (topBarOneLine(widthDp - 24f, fontScale)) 0f else 48f) // the buttons on a line of their own

private const val VIEWER_HINT_MS = 3000L
private const val VIEWER_TOUCH_RADIUS_DP = 20f

/**
 * Back, the title (kind over time), Share and Delete ([onOpen]) on one line; when that is too narrow for the title (small
 * phone, big font, the landscape column) the two go on a second line. A share sheet the model asks for ([ViewerModel.pendingShare])
 * is started here.
 */
@Composable
private fun TopBar(title: String, onBack: () -> Unit, onOpen: (Over) -> Unit, vm: ViewerModel) {
    val ctx = LocalContext.current
    val pending = vm.pendingShare
    LaunchedEffect(pending) {
        if (pending == null) return@LaunchedEffect
        vm.shareStarted()
        startShare(ctx, pending) { vm.csvMessage = "Could not share" }
    }
    val actions: @Composable () -> Unit = {
        RoundButton(ToolIcons.Share, "Share") { onOpen(Over.Share) }
        RoundButton(ToolIcons.Bin, "Delete") { onOpen(Over.Delete) }
    }
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 6.dp)) {
        val wide = topBarOneLine(maxWidth.value, fontScale)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RoundButton(ToolIcons.Back, "Back", onBack)
                // Two short lines (kind, then time) so the buttons fit beside them.
                Column(Modifier.weight(1f)) {
                    FitText(title.substringBefore(' '), style = MaterialTheme.typography.labelMedium)
                    FitText(title.substringAfter(' '), style = MaterialTheme.typography.titleSmall)
                }
                if (wide) actions()
            }
            if (!wide) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) { actions() }
        }
    }
}

/** Whether [widthDp] holds the three 44 dp buttons, the 8 dp gaps and the title (about 136 dp at font scale 1) on one line. */
private fun topBarOneLine(widthDp: Float, fontScale: Float) = widthDp >= 156f + 140f * fontScale

/**
 * A video's transport: play / pause, one frame back and forward, the seek slider (follows the finger while dragged),
 * then the time and frame ("0:03.24 / 0:12.00 · frame 81 of 300"). Reads the position, published at panel rate.
 */
@Composable
private fun Transport(vm: ViewerModel) {
    var drag by remember { mutableStateOf<Float?>(null) }
    val last = maxOf(1, vm.frameCount - 1)
    Column {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            IconButton44(if (vm.playing) "Pause" else "Play", { PlayIcon(vm.playing) }) { vm.togglePlay() }
            IconButton44("Previous frame", { StepIcon(forward = false) }) { vm.step(-1) }
            IconButton44("Next frame", { StepIcon(forward = true) }) { vm.step(1) }
            SlimSlider(
                (drag ?: vm.position.toFloat()).coerceIn(0f, last.toFloat()), 0f..last.toFloat(), 0, vm.frameCount > 1,
                Modifier.weight(1f).semantics { contentDescription = "Seek" }, onDone = { drag = null },
            ) { drag = it; vm.seek(it.roundToInt()) }
        }
        FitText(
            "${clockText(vm.positionNs)} / ${clockText(vm.durationNs)} · " +
                if (vm.frameCount == 0) "no frames" else "frame ${vm.position + 1} of ${vm.frameCount}",
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

/** "1:03.24" from ns. */
internal fun clockText(ns: Long): String {
    val cs = ns / 10_000_000
    return String.format(Locale.US, "%d:%02d.%02d", cs / 6000, cs / 100 % 60, cs % 100)
}

@Composable
private fun IconButton44(description: String, icon: @Composable () -> Unit, onClick: () -> Unit) {
    FilledTonalIconButton(onClick = onClick, modifier = Modifier.size(44.dp).semantics { contentDescription = description }) { icon() }
}

/** A play triangle, or two pause bars while playing. */
@Composable
private fun PlayIcon(playing: Boolean) {
    val color = LocalContentColor.current
    Canvas(Modifier.size(20.dp)) {
        val w = size.width
        if (playing) {
            drawRect(color, Offset(w * 0.25f, w * 0.2f), Size(w * 0.15f, w * 0.6f))
            drawRect(color, Offset(w * 0.6f, w * 0.2f), Size(w * 0.15f, w * 0.6f))
        } else {
            drawPath(Path().apply { moveTo(w * 0.28f, w * 0.18f); lineTo(w * 0.82f, w * 0.5f); lineTo(w * 0.28f, w * 0.82f); close() }, color)
        }
    }
}

/** A bar and a triangle: one frame forward (or back). */
@Composable
private fun StepIcon(forward: Boolean) {
    val color = LocalContentColor.current
    Canvas(Modifier.size(20.dp)) {
        val w = size.width
        val (bar, tip, base) = if (forward) Triple(w * 0.72f, w * 0.68f, w * 0.22f) else Triple(w * 0.15f, w * 0.32f, w * 0.78f)
        drawRect(color, Offset(bar, w * 0.2f), Size(w * 0.13f, w * 0.6f))
        drawPath(Path().apply { moveTo(base, w * 0.2f); lineTo(tip, w * 0.5f); lineTo(base, w * 0.8f); close() }, color)
    }
}

/** A short message over the picture (tools full), see-through. */
@Composable
private fun ViewerHint(text: String, modifier: Modifier) {
    Surface(color = Color(0x99000000), shape = RoundedCornerShape(8.dp), modifier = modifier.padding(horizontal = 12.dp)) {
        Text(text, Modifier.padding(horizontal = 12.dp, vertical = 6.dp), color = Color.White, style = MaterialTheme.typography.bodyMedium)
    }
}
