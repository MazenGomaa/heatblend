package io.github.mazengomaa.heatblend.live

import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.HIGH_GAIN_RAW_MAX
import io.github.mazengomaa.heatblend.core.RangeMode
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.TempScale
import io.github.mazengomaa.heatblend.core.ToolStats
import io.github.mazengomaa.heatblend.core.lockCurrent
import io.github.mazengomaa.heatblend.core.primaryRaw

/**
 * One tool's readings. [text] is the panel row: Spot "S1 23.4 C"; others "B1 max 45.2 / min 21.0 / avg 30.1 C".
 * [short] is the on-image label without the unit: Spot "S1 23.4" (its value), others "B1 max 45.2". [maxText],
 * [minText], [avgText] are the grid's cells without the unit ("45.2", ">185"); a Spot has only [avgText] (its value),
 * the others are "". For a Line, Box
 * or Circle ([area]) the hottest and coldest pixels are at ([maxX], [maxY]) / ([minX], [minY]), sensor pixels.
 */
data class ToolRow(
    val id: Int, val label: String, val text: String,
    val short: String = "", val area: Boolean = false,
    val maxText: String = "", val minText: String = "", val avgText: String = "",
    val minX: Int = 0, val minY: Int = 0, val maxX: Int = 0, val maxY: Int = 0,
    /** The tool's main value (a Spot's reading, the others' average) in shown C; NaN when it includes saturated pixels. */
    val valueC: Double = Double.NaN,
    /** Difference mode: the main value's change since the reference without the unit ("+0.8", "over range"); else null. */
    val refDelta: String? = null,
    /**
     * The main value in shown C even when it includes saturated pixels (then only a lower bound: [valueC] is NaN); NaN
     * only when the mean itself is at the saturation level.
     */
    val meanC: Double = Double.NaN,
)

/**
 * Difference mode's extra readings: the colour range ±[rangeC] shown C ([locked] or auto); the largest rise
 * ("▲+2.3", null when nothing rose) at ([riseX], [riseY]) and fall ("▼−1.1", null when nothing fell) at ([fallX],
 * [fallY]), sensor pixels.
 */
data class DiffReadings(
    val rangeC: Double, val locked: Boolean,
    val riseX: Int, val riseY: Int, val riseText: String?,
    val fallX: Int, val fallY: Int, val fallText: String?,
)

/**
 * One frame's readings, made on the render thread and handed to the UI whole. Coordinates are sensor pixels; every
 * text is in the current unit and comes from the raw thermal half (over-range shows as ">185 C").
 * [profile] is a copy of the first Line tool's raw values, made only on panel updates (null otherwise or with no line).
 * [profileMaxText] / [profileMinText] are the profile's hottest and coldest values (with the profile only).
 * [alarm] is "Above 60.0 C" / "Below 5.0 C" while tripped, "Over range" when the picture saturates below the high
 * threshold (the target may be above it). [lockRange] is the colour range this frame used, as a
 * Manual range in shown C (where "Manual" starts). [coldC] / [hotC] are the scene's coldest and hottest in shown C
 * (the Range slider's track). For the temperature log, in shown C: [hotOver] (the hottest is over range), [centreC]
 * (NaN when the mean itself is saturated; [centreLowerBound] when it includes saturated pixels) and [deltaC] (the Δ row;
 * null without one, NaN when a side is over range).
 */
data class Readings(
    val hotX: Int, val hotY: Int, val hotText: String,
    val coldX: Int, val coldY: Int, val coldText: String,
    val centreText: String,
    val loText: String, val hiText: String,
    val toolRows: List<ToolRow> = emptyList(),
    val deltaText: String? = null,
    val profile: IntArray? = null,
    val smallTarget: Boolean = false,
    val alarm: String? = null,
    /** Without an alarm: how far the scene is from the nearest threshold, shown C (+Inf without one set). */
    val alarmClearC: Double = Double.POSITIVE_INFINITY,
    val profileMaxText: String? = null,
    val profileMinText: String? = null,
    val lockRange: RangeMode.Manual? = null,
    val coldC: Double? = null,
    val hotC: Double? = null,
    val hotOver: Boolean = false,
    val centreC: Double = Double.NaN,
    /** [centreC] is only a lower bound: the centre box includes saturated pixels. */
    val centreLowerBound: Boolean = false,
    val deltaC: Double? = null,
    /** The tool ids [deltaC] compares (first − second); null without a Δ row. */
    val deltaPair: Pair<Int, Int>? = null,
    /** Difference mode is on: its range and markers ([loText] / [hiText] are then −range / +range). */
    val diff: DiffReadings? = null,
)

/**
 * Readings of the renderer's last render. [cfg] must be the config that render used (toolStats slot i = cfg.tools[i]).
 * [alarmHighC] / [alarmLowC] are the settings' thresholds (shown C), used for the alarm text. Allocates; call it off
 * the main thread.
 */
fun buildReadings(
    r: LiveRenderer, cfg: RenderConfig, alarmHighC: Double?, alarmLowC: Double?, deltaPair: Pair<Int, Int>?,
    withProfile: Boolean,
): Readings {
    val e = r.extremes
    val s = cfg.scale
    val n = minOf(cfg.tools.size, r.toolCount)
    val rows = ArrayList<ToolRow>(n)
    for (k in 0 until n) {
        val t = cfg.tools[k]
        val st = r.toolStats[k]
        val area = t.shape !is Shape.Spot
        val refDelta = if (r.diffOn) refDeltaText(st, r.toolRefStats[k], s) else null
        val text = toolText(t.label, t.shape, st, s).let { if (refDelta != null) "$it (Δ $refDelta)" else it }
        rows.add(
            ToolRow(
                t.id, t.label, text, shortText(t.label, t.shape, st, s), area,
                if (area) s.text(st.maxRaw.toDouble(), st.overRange).number() else "",
                if (area) s.text(st.minRaw.toDouble(), minOver(st, s)).number() else "",
                avgText(st, s).number(),
                st.minX, st.minY, st.maxX, st.maxY,
                if (st.overRange) Double.NaN else s.celsius(primaryRaw(t.shape, st)),
                refDelta,
                meanC = meanOrNaN(primaryRaw(t.shape, st), st.overRange, st.avgOver, s),
            ),
        )
    }
    val saturationC = s.celsius(HIGH_GAIN_RAW_MAX.toDouble())
    val coldC = s.celsius(e.coldRaw.toDouble())
    val hotC = s.celsius(e.hotRaw.toDouble())
    // In HIGH gain a threshold above the saturation level trips at that level.
    val highC = alarmHighC?.let { if (s.gain == Gain.HIGH) minOf(it, saturationC) else it }
    val alarm = when {
        r.alarmHigh && alarmHighC != null && s.gain == Gain.HIGH && alarmHighC > saturationC -> OVER_RANGE_ALARM
        r.alarmHigh && alarmHighC != null -> "Above " + s.text(s.celsiusToRaw(alarmHighC), false)
        r.alarmLow && alarmLowC != null -> "Below " + s.text(s.celsiusToRaw(alarmLowC), false)
        else -> null
    }
    val profile = if (withProfile && r.profileCount > 0) r.profile.copyOf(r.profileCount) else null
    // The profile's tool: the same pixels, with over-range decided on the frame before flatten.
    val line = if (profile == null) null else r.toolStats[cfg.tools.indexOfFirst { it.shape is Shape.Line }]
    val diff = if (r.diffOn) diffReadings(r, cfg) else null
    return Readings(
        e.hotX, e.hotY, s.text(e.hotRaw.toDouble(), e.hotOverRange),
        e.coldX, e.coldY, s.text(e.coldRaw.toDouble(), e.coldOverRange || s.isOverRange(e.coldRaw)),
        meanText(e.centreRaw, e.centreOverRange, e.centreMeanOver, s),
        if (diff != null) diffBarText(-diff.rangeC, s) else rangeText(r.rangeLo, cfg.rangeMode, lo = true, s),
        if (diff != null) diffBarText(diff.rangeC, s) else rangeText(r.rangeHi, cfg.rangeMode, lo = false, s),
        toolRows = rows,
        deltaText = deltaText(r, cfg, n, deltaPair),
        profile = profile,
        profileMaxText = line?.let { s.text(it.maxRaw.toDouble(), it.overRange || s.isOverRange(it.maxRaw)) },
        profileMinText = line?.let { s.text(it.minRaw.toDouble(), minOver(it, s)) },
        smallTarget = e.smallHotTarget(),
        alarm = alarm,
        alarmClearC = minOf(highC?.minus(hotC) ?: Double.POSITIVE_INFINITY, alarmLowC?.let { coldC - it } ?: Double.POSITIVE_INFINITY),
        lockRange = lockCurrent(r.rangeLo, r.rangeHi, s),
        coldC = coldC,
        hotC = hotC,
        hotOver = e.hotOverRange,
        centreC = meanOrNaN(e.centreRaw, e.centreOverRange, e.centreMeanOver, s),
        centreLowerBound = e.centreOverRange && !meanOrNaN(e.centreRaw, true, e.centreMeanOver, s).isNaN(),
        deltaC = deltaC(r, cfg, n, deltaPair),
        deltaPair = deltaPair.takeIf { deltaSlots(cfg, n, it) != null },
        diff = diff,
    )
}

/** The high alarm on a saturated picture whose threshold lies above what the range can read. */
const val OVER_RANGE_ALARM = "Over range"

/** Raw difference to shown C: the user calibration's slope applies, its offset cancels. */
private fun diffC(raw: Int, s: TempScale): Double = raw / 64.0 * s.correction.b

/** A colour-bar end in difference mode: "+1.2 C", "−1.2 C" (in F as a difference, no +32). */
private fun diffBarText(c: Double, s: TempScale): String = s.deltaText(c).replace('-', '−')

private fun diffReadings(r: LiveRenderer, cfg: RenderConfig): DiffReadings {
    val d = r.diff
    val s = cfg.scale
    val rise = if (d.valid && d.riseRaw > 0) "▲" + s.deltaText(diffC(d.riseRaw, s)).number() else null
    val fall = if (d.valid && d.fallRaw < 0) "▼" + s.deltaText(diffC(d.fallRaw, s)).number().replace('-', '−') else null
    return DiffReadings(diffC(d.rangeRaw, s), cfg.diff?.lockC != null, d.riseX, d.riseY, rise, d.fallX, d.fallY, fall)
}

/** A tool's change since the reference ("+0.8"; "over range" when either side includes saturated pixels). */
private fun refDeltaText(now: ToolStats, ref: ToolStats, s: TempScale): String =
    if (now.overRange || ref.overRange) "over range" else s.deltaText(s.celsius(now.avgRaw) - s.celsius(ref.avgRaw)).number()

/**
 * A mean's text ([overRange]: it includes saturated pixels): over-range text if the mean itself is saturated ([meanOver],
 * decided before flatten), ">" + value otherwise (the true mean is higher).
 */
private fun meanText(raw: Double, overRange: Boolean, meanOver: Boolean, s: TempScale): String = when {
    !overRange -> s.text(raw, false)
    meanOver || s.isOverRange(Math.ceil(raw).toInt()) -> s.text(raw, true) // mean >= the saturation level
    else -> ">" + s.text(raw, false)
}

/** A mean in shown C; NaN when it includes saturated pixels ([overRange]) and is itself at the saturation level. */
private fun meanOrNaN(raw: Double, overRange: Boolean, meanOver: Boolean, s: TempScale): Double =
    if (overRange && (meanOver || s.isOverRange(Math.ceil(raw).toInt()))) Double.NaN else s.celsius(raw)

private fun avgText(st: ToolStats, s: TempScale): String = meanText(st.avgRaw, st.overRange, st.avgOver, s)

private fun minOver(st: ToolStats, s: TempScale): Boolean = st.minOver || s.isOverRange(st.minRaw)

/** A colour-bar end: in Manual the typed value (a range end is not a reading, so never over-range text). */
private fun rangeText(raw: Int, mode: RangeMode, lo: Boolean, s: TempScale): String = when (mode) {
    is RangeMode.Manual -> s.text(s.celsiusToRaw(if (lo) mode.loC else mode.hiC), false)
    RangeMode.Auto -> s.text(raw.toDouble(), s.isOverRange(raw))
}

private fun toolText(label: String, shape: Shape, st: ToolStats, s: TempScale): String {
    if (shape is Shape.Spot) return "$label ${avgText(st, s)}"
    // A saturated pixel in the tool means the true max is at least the saturation level.
    val mx = s.text(st.maxRaw.toDouble(), st.overRange)
    val mn = s.text(st.minRaw.toDouble(), minOver(st, s))
    return "$label max ${mx.number()} / min ${mn.number()} / avg ${avgText(st, s).number()} ${s.unit.name}"
}

/** The on-image label: Spot "S1 23.4", others "B1 max 45.2" (over range ">185"). */
private fun shortText(label: String, shape: Shape, st: ToolStats, s: TempScale): String =
    if (shape is Shape.Spot) "$label ${avgText(st, s).number()}"
    else "$label max ${s.text(st.maxRaw.toDouble(), st.overRange).number()}"

/** "45.2 C" -> "45.2", ">185 C" -> ">185". */
private fun String.number(): String = substring(0, lastIndexOf(' '))

/** The Δ row's value in shown C: null without a Δ row, NaN when a side is over range. */
private fun deltaC(r: LiveRenderer, cfg: RenderConfig, n: Int, pair: Pair<Int, Int>?): Double? {
    val (a, b) = deltaSlots(cfg, n, pair) ?: return null
    val sa = r.toolStats[a]
    val sb = r.toolStats[b]
    if (sa.overRange || sb.overRange) return Double.NaN
    val s = cfg.scale
    return s.celsius(primaryRaw(cfg.tools[a].shape, sa)) - s.celsius(primaryRaw(cfg.tools[b].shape, sb))
}

/** The Δ pair's tool slots in [cfg] (first, second), or null when there is no Δ row. */
private fun deltaSlots(cfg: RenderConfig, n: Int, pair: Pair<Int, Int>?): Pair<Int, Int>? {
    if (pair == null) return null
    var a = -1
    var b = -1
    for (k in 0 until n) {
        if (cfg.tools[k].id == pair.first) a = k
        if (cfg.tools[k].id == pair.second) b = k
    }
    return if (a < 0 || b < 0 || a == b) null else a to b
}

private fun deltaText(r: LiveRenderer, cfg: RenderConfig, n: Int, pair: Pair<Int, Int>?): String? {
    val (a, b) = deltaSlots(cfg, n, pair) ?: return null
    val head = "${cfg.tools[a].label} \u2212 ${cfg.tools[b].label} = "
    val sa = r.toolStats[a]
    val sb = r.toolStats[b]
    // A saturated value is only a lower bound, so the difference is not a number.
    if (sa.overRange || sb.overRange) return head + "over range"
    val s = cfg.scale
    return head + s.deltaText(s.celsius(primaryRaw(cfg.tools[a].shape, sa)) - s.celsius(primaryRaw(cfg.tools[b].shape, sb)))
}
