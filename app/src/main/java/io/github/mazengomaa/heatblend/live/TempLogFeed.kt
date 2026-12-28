package io.github.mazengomaa.heatblend.live

import io.github.mazengomaa.heatblend.core.Correction
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.rangeLabelOf
import io.github.mazengomaa.heatblend.core.LogSource
import io.github.mazengomaa.heatblend.core.MeasureTool
import io.github.mazengomaa.heatblend.core.signed
import java.util.Locale

/** What the Log tab offers to log: Hottest, Coldest, Centre, each tool (its main value) and the Δ row if there is one. */
fun logSourceChoices(tools: List<MeasureTool>, delta: Pair<Int, Int>?): List<LogSource> {
    val out = arrayListOf(LogSource(LOG_HOT, "Hottest"), LogSource(LOG_COLD, "Coldest"), LogSource(LOG_CENTRE, "Centre"))
    for (t in tools) out.add(LogSource(LOG_TOOL + t.id, t.label))
    if (delta != null) {
        val a = tools.firstOrNull { it.id == delta.first }
        val b = tools.firstOrNull { it.id == delta.second }
        if (a != null && b != null) out.add(LogSource(LOG_DELTA, "${a.label}-${b.label}", difference = true, pair = delta))
    }
    return out
}

/**
 * The gain as the CSV says it: the range the app shows, then the camera's gain, which reads the other way (HIGH gain =
 * Normal range), so neither is misread.
 */
fun gainNoteText(g: Gain): String = "${rangeLabelOf(g)} range (gain ${g.name})"

/** The CSV's settings line, at the top and again at each change: "ε 0.95, Cal +1.8 C, Normal range (gain HIGH)" (Cal off without a calibration; "Cal 1.020x +1.8 C" with a slope). */
fun logMetaLine(emissivity: Double, correction: Correction?, gain: Gain): String {
    val cal = when {
        correction == null || correction == Correction() -> "Cal off"
        correction.b == 1.0 -> "Cal " + signed(correction.a, 1) + " C"
        else -> String.format(Locale.US, "Cal %.3fx ", correction.b) + signed(correction.a, 1) + " C"
    }
    return String.format(Locale.US, "ε %.2f, %s, %s", emissivity, cal, gainNoteText(gain))
}

/**
 * The temperature log's sample for [sources] from [r] into [out] (shown C): +Inf over range (the value itself at the
 * saturation level), NaN when the source has no value (its tool was removed, no Δ row or one of another pair, or a Δ side over range: a
 * difference of lower bounds is not a number). [lowerBound] marks a mean that includes saturated pixels: "at least".
 */
fun logValues(r: Readings, sources: List<LogSource>, out: DoubleArray, lowerBound: BooleanArray) {
    for (i in sources.indices) {
        val k = sources[i].key
        var lb = false
        out[i] = when {
            k == LOG_HOT -> if (r.hotOver) Double.POSITIVE_INFINITY else r.hotC ?: Double.NaN
            k == LOG_COLD -> if (r.coldText.startsWith(">")) Double.POSITIVE_INFINITY else r.coldC ?: Double.NaN
            k == LOG_CENTRE -> if (r.centreC.isNaN()) Double.POSITIVE_INFINITY else r.centreC.also { lb = r.centreLowerBound }
            k == LOG_DELTA -> r.deltaC?.takeIf { r.deltaPair == sources[i].pair } ?: Double.NaN
            k.startsWith(LOG_TOOL) -> {
                val id = k.substring(LOG_TOOL.length).toIntOrNull()
                val row = r.toolRows.firstOrNull { it.id == id }
                when {
                    row == null -> Double.NaN
                    row.meanC.isNaN() -> Double.POSITIVE_INFINITY
                    else -> row.meanC.also { lb = row.valueC.isNaN() }
                }
            }
            else -> Double.NaN
        }
        lowerBound[i] = lb
    }
}

const val LOG_HOT = "hot"
const val LOG_COLD = "cold"
const val LOG_CENTRE = "centre"
const val LOG_DELTA = "delta"
const val LOG_TOOL = "tool:"
