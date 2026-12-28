package io.github.mazengomaa.heatblend.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import io.github.mazengomaa.heatblend.core.FocusState
import io.github.mazengomaa.heatblend.core.TempLog
import io.github.mazengomaa.heatblend.core.TempLogView
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.live.ExtrasTab
import io.github.mazengomaa.heatblend.live.LOG_CENTRE
import io.github.mazengomaa.heatblend.live.LOG_COLD
import io.github.mazengomaa.heatblend.live.LOG_HOT
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.live.LiveViewModel
import io.github.mazengomaa.heatblend.live.LogDrop
import io.github.mazengomaa.heatblend.live.logSourceChoices
import io.github.mazengomaa.heatblend.usb.ConnState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** One colour per logged series, in source order (repeats after eight). */
private val SERIES_COLOURS = listOf(
    Color(0xFFFF6E40), Color(0xFF40C4FF), Color(0xFFFFFFFF), Color(0xFFFFD740),
    Color(0xFF69F0AE), Color(0xFFE040FB), Color(0xFFFF8A80), Color(0xFFB0BEC5),
)

internal fun seriesColour(i: Int) = SERIES_COLOURS[i % SERIES_COLOURS.size]

/** "02:15" / "1:02:15": a log's running time. */
internal fun logElapsedText(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
    else String.format(Locale.US, "%02d:%02d", s / 60, s % 60)
}

/**
 * Extras: tabs Log (temperature log), Difference and Focus. [wide] (portrait): the tabs are in the bottom bar, so
 * the panel shows only the open tab.
 */
@Composable
fun ExtrasPanel(vm: LiveViewModel, settings: LiveSettings, wide: Boolean) {
    if (vm.extrasTab == ExtrasTab.Log) LogDropDialog(vm)
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!wide) MenuTabs(extrasTabs(vm.extrasTab) { vm.extrasTab = it })
            when (vm.extrasTab) {
                ExtrasTab.Log -> FitOrScroll(
                    Modifier.fillMaxWidth(),
                    LogLayout.entries.map { l -> { LogTab(vm, settings.unit, l, panelStacked(wide)) } },
                )
                ExtrasTab.Difference -> FitOrScroll(
                    Modifier.fillMaxWidth(),
                    listOf({ DifferenceTab(vm, settings.unit, panelStacked(wide), hint = true) }, { DifferenceTab(vm, settings.unit, panelStacked(wide), hint = false) }),
                )
                ExtrasTab.Focus -> FitOrScroll(
                    Modifier.fillMaxWidth(),
                    listOf({ FocusTab(vm, panelStacked(wide), hint = true) }, { FocusTab(vm, panelStacked(wide), hint = false) }),
                )
            }
        }
    }
}

/** New or Clear on a log that is not saved: drop it? */
@Composable
private fun LogDropDialog(vm: LiveViewModel) {
    val ask = vm.logDropAsk ?: return
    AlertDialog(
        onDismissRequest = { vm.logDropAsk = null },
        title = { Text("Drop the last log?") },
        text = { Text("It is not saved as CSV (${vm.tempLog?.taken ?: 0} samples).") },
        confirmButton = {
            TextButton(onClick = {
                vm.logDropAsk = null
                if (ask == LogDrop.Start) vm.startLog(drop = true) else vm.clearLog(drop = true)
            }) { Text("Drop") }
        },
        dismissButton = { TextButton(onClick = { vm.logDropAsk = null }) { Text("Keep") } },
    )
}

/**
 * How much room the Log tab has: the graph's height, the gap between lines, and how much the legend says ([LogLegend]).
 * Tiny leaves out the number of samples.
 */
private enum class LogLayout(val graphDp: Int, val gapDp: Int) { Roomy(96, 14), Short(56, 10), Tight(40, 6), Tiny(32, 4) }

/**
 * The temperature log. Without a log: what to record (the markers at one tap, the drawn tools and the Δ row in a menu), the
 * interval, what that makes and Start. With one: the running time and samples, Stop (New and Clear once stopped), Save CSV,
 * Share, the graph and each series' values. New and Clear ask before they drop an unsaved log, so a second tap at Stop's
 * place loses nothing.
 */
@Composable
private fun LogTab(vm: LiveViewModel, unit: TempUnit, layout: LogLayout, stacked: Boolean) {
    val view = vm.logView
    val started = vm.tempLog != null && view != null
    Column(verticalArrangement = Arrangement.spacedBy((if (started) minOf(layout.gapDp, 8) else layout.gapDp).dp)) {
        if (!started) LogSetup(vm, stacked) else {
            LogStatus(vm, view, stacked, samples = layout < LogLayout.Tiny)
            LogGraph(view, Modifier.fillMaxWidth().height(layout.graphDp.dp))
            LogLegend(view, unit, ranges = layout < LogLayout.Tight, short = layout == LogLayout.Tiny)
        }
        // The path of a saved CSV shrinks to fit: one line upright, sideways two with the file's name on the second.
        val small = MaterialTheme.typography.bodySmall
        vm.logCsvMessage?.let {
            when {
                !it.startsWith("Saved ") -> Text(it, style = small)
                stacked -> FixedLines(it.substringBeforeLast('/') + "/\n" + it.substringAfterLast('/'), 2, small)
                else -> FitText(it, style = small)
            }
        }
    }
}

/** The lines before a log: Record, Every, and the summary with Start. */
@Composable
private fun LogSetup(vm: LiveViewModel, stacked: Boolean) {
    val tools by vm.tools.collectAsState()
    val pair by vm.deltaPairFlow.collectAsState()
    val (markers, drawn) = logSourceChoices(tools, pair).partition { it.key in SHORT_NAMES }
    fun toggle(key: String) { vm.logPicks = if (key in vm.logPicks) vm.logPicks - key else vm.logPicks + key }
    PanelRow("Record", stacked) {
        JoinedBar(markers, { if (it.key == LOG_CENTRE) it.label else SHORT_NAMES.getValue(it.key) }, { it.key in vm.logPicks }, Modifier.weight(1f), single = false) { toggle(it.key) }
        PillMenu("Tools to record", enabled = drawn.isNotEmpty(), face = { Text("Tools", style = MaterialTheme.typography.labelLarge) }) {
            for (src in drawn) {
                val on = src.key in vm.logPicks
                DropdownMenuItem(
                    text = { Text(src.label) }, onClick = { toggle(src.key) }, leadingIcon = { Checkbox(on, onCheckedChange = null) },
                    modifier = Modifier.semantics { toggleableState = ToggleableState(on); role = Role.Checkbox },
                )
            }
        }
    }
    PanelRow("Every", stacked) {
        JoinedBar(
            TempLog.INTERVALS_MS, { TempLog.intervalText(it).let { t -> if (it == TempLog.INTERVALS_MS.last()) t else t.removeSuffix(" s") } },
            { it == vm.logIntervalMs }, Modifier.weight(1f), describe = { "Every " + TempLog.intervalText(it) },
        ) { vm.logIntervalMs = it }
    }
    val n = (markers + drawn).count { it.key in vm.logPicks }
    PanelRow("$n ${if (n == 1) "value" else "values"}, every ${TempLog.intervalText(vm.logIntervalMs)}") {
        PillButton("Start", Modifier.widthIn(min = 96.dp), primary = true) { vm.startLog() }
    }
}

/** The running time over the [samples], and the buttons at the right; the buttons go under them when the line is too narrow. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LogStatus(vm: LiveViewModel, view: TempLogView, stacked: Boolean, samples: Boolean) {
    val context = LocalContext.current
    val running = vm.logRunning
    val time = (if (running) "● " else "") + logElapsedText(view.elapsedMs)
    val small = MaterialTheme.typography.bodySmall
    val rowGap = Arrangement.spacedBy(4.dp)
    FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, rowGap) {
        if (stacked) {
            Text(if (samples) "$time · ${view.samples} samples" else time, Modifier.align(Alignment.CenterVertically), style = small)
        } else {
            Column(Modifier.align(Alignment.CenterVertically).padding(end = 4.dp)) {
                Text(time, style = MaterialTheme.typography.bodyMedium, softWrap = false)
                // Stopped there are four buttons beside it: the number alone.
                if (samples) Text(if (running) "${view.samples} samples" else "${view.samples}", style = small, color = MaterialTheme.colorScheme.onSurfaceVariant, softWrap = false)
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = rowGap) {
            if (running) {
                PillButton("Stop", primary = true) { vm.stopLog() }
            } else {
                PillButton("New", primary = true) { vm.startLog() }
                PillButton("Clear") { vm.clearLog() }
            }
            PillButton("Save CSV", enabled = view.samples > 0) { vm.saveLogCsv() }
            PillButton("Share", enabled = view.samples > 0) { vm.shareLogCsv { context.startActivity(it) } }
        }
    }
}

/**
 * Difference mode: when the reference was taken, with Set reference (the picture on screen), then Retake and Clear; with a
 * reference, the colour range (Auto: follows the scene; Lock: keeps the range shown now). [hint]: the explaining line.
 */
@Composable
private fun DifferenceTab(vm: LiveViewModel, unit: TempUnit, stacked: Boolean, hint: Boolean) {
    val ref = vm.diffRef
    Column(verticalArrangement = Arrangement.spacedBy(if (hint) 14.dp else 8.dp)) {
        PanelRow("Reference", stacked, sub = ref?.let { "taken " + SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(it.timeMs)) } ?: "none yet") {
            PillButton(if (ref == null) "Set reference" else "Retake", primary = true) { vm.setReference() }
            if (ref != null) PillButton("Clear") { vm.clearReference() }
        }
        if (ref != null) {
            PanelRow("Colours", stacked, sub = vm.panelReadings?.diff?.rangeC?.let { "±" + diffRangeText(it, unit) }) {
                JoinedBar(
                    listOf(false, true), { if (it) "Lock" else "Auto" }, { it == (vm.diffLockC != null) },
                    if (stacked) Modifier.weight(1f) else Modifier.width(160.dp),
                ) { vm.lockDiffRange(it) }
            }
        }
        if (hint) PanelHint(if (ref == null) DIFFERENCE_HINT else "Red is warmer, blue is cooler")
    }
}

private const val DIFFERENCE_HINT =
    "Shows what changed since the reference picture: red is warmer, blue is cooler. Readings do not change."

@Composable
private fun PanelHint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

/**
 * Focus aid: what to do now ([focusStateText]), the share of the best (once it was passed) and Reset on one line, then the
 * sharpness of the middle of the picture (outlined on it) as a bar with a mark at the best. No bar while there is nothing
 * to measure. [hint]: the explaining line.
 */
@Composable
private fun FocusTab(vm: LiveViewModel, stacked: Boolean, hint: Boolean) {
    val (state, f) = focusShown(vm)
    Column(verticalArrangement = Arrangement.spacedBy(if (hint) 14.dp else 8.dp)) {
        PanelRow(state, stacked) {
            if (f?.passed == true) {
                Text(focusPercent(f), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary, softWrap = false)
            }
            PillButton("Reset") { vm.resetFocus() }
        }
        if (f != null) FocusBar(f.share, f.sharpest, f.passed, Modifier.fillMaxWidth().height(20.dp))
        if (hint) PanelHint("Turn the ring past the sharpest point, then back")
    }
}

/** The full-screen readings column's focus aid: the bar (once the best was passed: its mark and the percentage), then the state line. */
@Composable
internal fun FocusReadout(vm: LiveViewModel) {
    val (state, f) = focusShown(vm)
    val style = MaterialTheme.typography.bodyMedium
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (f != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FocusBar(f.share, f.sharpest, f.passed, Modifier.weight(1f).height(16.dp))
                if (f.passed) Text(focusPercent(f), style = style, softWrap = false)
            }
        }
        Text(state, style = style)
    }
}

/** The state line, and the focus state when there is a bar to show (null: no camera, no score yet, or a flat scene). */
@Composable
private fun focusShown(vm: LiveViewModel): Pair<String, FocusState?> {
    val focus by vm.focus.collectAsState()
    val conn by vm.connState.collectAsState()
    val streaming = conn == ConnState.Streaming || vm.focusStreamingForTest
    return focusStateText(focus, streaming, vm.frozen) to focus?.takeIf { streaming && !it.flat }
}

private fun focusStateText(f: FocusState?, streaming: Boolean, frozen: Boolean): String = when {
    !streaming -> "Connect the camera"
    f == null -> if (frozen) "Unfreeze to measure focus" else "Measuring…"
    f.flat -> "Not enough detail here to judge focus"
    !f.passed -> "Turn past the sharpest point"
    f.sharpest -> "Sharpest"
    else -> "Turn back to the mark"
}

private fun focusPercent(f: FocusState) = "${(f.share * 100).roundToInt()} %"

/** Where the best score sits on the focus bar (a share of its width): the bar has room past it. */
private const val FOCUS_BEST_AT = 0.85f

/** [share] of the best as a filled bar (green when [sharpest]) with a white mark at the best when [mark]. */
@Composable
private fun FocusBar(share: Double, sharpest: Boolean, mark: Boolean, modifier: Modifier) {
    val fill = if (sharpest) FOCUS_SHARPEST else MaterialTheme.colorScheme.primary
    Canvas(modifier.testTag(FOCUS_BAR_TAG).background(LOG_GRAPH_BG, RoundedCornerShape(4.dp))) {
        val w = size.width * FOCUS_BEST_AT * share.coerceIn(0.0, 1.0).toFloat()
        drawRect(fill, size = Size(w, size.height))
        val x = size.width * FOCUS_BEST_AT
        if (mark) drawLine(Color.White, Offset(x, 0f), Offset(x, size.height), strokeWidth = 2.dp.toPx())
    }
}

internal const val FOCUS_BAR_TAG = "focusBar" // tests

private val FOCUS_SHARPEST = Color(0xFF69F0AE)

/** "0.8 C" / "1.4 F": a colour range half-width (a difference: no +32 in F). */
internal fun diffRangeText(c: Double, unit: TempUnit): String =
    String.format(Locale.US, "%.1f %s", if (unit == TempUnit.F) c * 9.0 / 5.0 else c, unit.suffix())

/**
 * Each series: its colour, name and last value, with min…max over the log when [ranges] ("S1 23.4 (21.0…25.1) C",
 * else "S1 23.4 C"); [short]: "Hot", "Cold", "Ctr" for the markers.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LogLegend(view: TempLogView, unit: TempUnit, ranges: Boolean, short: Boolean) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        for ((i, src) in view.sources.withIndex()) {
            val st = view.stats[i]
            val d = src.difference
            val range = if (ranges) " (${TempLog.text(st.min, unit, d, st.minBound)}…${TempLog.text(st.max, unit, d, st.maxBound)})" else ""
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.size(8.dp).background(seriesColour(i), CircleShape))
                val name = if (short) SHORT_NAMES[src.key] ?: src.label else src.label
                Text("$name ${TempLog.text(st.last, unit, d, st.lastBound)}$range ${unit.suffix()}", style = MaterialTheme.typography.labelSmall, softWrap = false)
            }
        }
    }
}

/**
 * The series over time (the graph style of [ProfileGraph]): x is time since the start; the temperatures share one y
 * scale and the differences (Δ row) another, each spanning its values (at least 0.5 C). The line breaks at gaps and
 * where a value is missing or a point includes an over-range sample.
 */
@Composable
private fun LogGraph(view: TempLogView, modifier: Modifier) {
    val path = remember { Path() }
    val density = LocalDensity.current.density
    val stroke = remember(density) { Stroke(width = 2f * density) }
    Canvas(modifier.background(LOG_GRAPH_BG, RoundedCornerShape(4.dp))) {
        val xs = view.xs
        var t1 = 0f
        for (x in xs) if (!x.isNaN() && x > t1) t1 = x
        val pad = 4.dp.toPx()
        val w = size.width - 2 * pad
        val h = size.height - 2 * pad
        for (diff in booleanArrayOf(false, true)) {
            var lo = Float.POSITIVE_INFINITY
            var hi = Float.NEGATIVE_INFINITY
            for ((s, row) in view.ys.withIndex()) {
                if (view.sources[s].difference != diff) continue
                for (v in row) if (!v.isNaN()) { if (v < lo) lo = v; if (v > hi) hi = v }
            }
            if (lo > hi) continue
            val span = (hi - lo).coerceAtLeast(0.5f)
            val mid = (hi + lo) / 2
            for ((s, row) in view.ys.withIndex()) {
                if (view.sources[s].difference != diff) continue
                path.reset()
                var down = false
                for (i in xs.indices) {
                    val v = row[i]
                    if (xs[i].isNaN() || v.isNaN()) { down = false; continue }
                    val x = pad + if (t1 > 0f) w * xs[i] / t1 else w / 2
                    val y = pad + h / 2 - h * (v - mid) / span
                    if (down) path.lineTo(x, y) else { path.moveTo(x, y); path.lineTo(x + 0.5f, y) }
                    down = true
                }
                drawPath(path, seriesColour(s), style = stroke)
            }
        }
    }
}

private val SHORT_NAMES = mapOf(LOG_HOT to "Hot", LOG_COLD to "Cold", LOG_CENTRE to "Ctr")

private val LOG_GRAPH_BG = Color(0xFF22252B)
