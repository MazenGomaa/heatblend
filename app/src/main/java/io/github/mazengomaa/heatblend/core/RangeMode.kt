package io.github.mazengomaa.heatblend.core

/** Colour range: follow the picture, or fixed between two shown (calibrated) degrees C, loC < hiC. */
sealed interface RangeMode {
    object Auto : RangeMode
    data class Manual(val loC: Double, val hiC: Double) : RangeMode
}

private const val MIN_SPAN_C = 0.5
private val NUMBER = Regex("""-?([0-9]+([.][0-9]+)?|[.][0-9]+)""")

/** Parses a typed temperature in [unit]; returns degrees C, or null if it is not a plain finite number. */
fun parseTemperature(text: String, unit: TempUnit): Double? {
    val t = text.trim().replace(',', '.').replace('\u2212', '-').removePrefix("+")
    if (!NUMBER.matches(t)) return null
    val v = t.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
    return if (unit == TempUnit.F) (v - 32.0) * 5.0 / 9.0 else v
}

fun manualRange(loText: String, hiText: String, unit: TempUnit): RangeMode.Manual? {
    val a = parseTemperature(loText, unit) ?: return null
    val b = parseTemperature(hiText, unit) ?: return null
    if (a == b) return null
    return orderedRange(a, b)
}

/** Swaps if needed and widens around the middle to at least MIN_SPAN_C. */
private fun orderedRange(a: Double, b: Double): RangeMode.Manual {
    var lo = minOf(a, b); var hi = maxOf(a, b)
    if (hi - lo < MIN_SPAN_C) {
        val mid = (lo + hi) / 2
        lo = mid - MIN_SPAN_C / 2; hi = mid + MIN_SPAN_C / 2
    }
    return RangeMode.Manual(lo, hi)
}

/** The current auto range as a Manual range in shown degrees C (calibrated, independent of the display unit). */
fun lockCurrent(loRaw: Int, hiRaw: Int, scale: TempScale): RangeMode.Manual =
    orderedRange(scale.celsius(loRaw.toDouble()), scale.celsius(hiRaw.toDouble()))

/** A Manual range from two values shown in [unit] (the slider and steppers): converted to C, ordered, min span kept. */
fun manualRangeShown(a: Double, b: Double, unit: TempUnit): RangeMode.Manual {
    fun c(v: Double) = if (unit == TempUnit.F) (v - 32.0) * 5.0 / 9.0 else v
    return orderedRange(c(a), c(b))
}

/**
 * The Range slider's track, in the shown unit: the scene's coldest to hottest ([sceneLo], [sceneHi]; null before the
 * first picture) and the current range [lo]..[hi], plus a margin (15 %, at least 2 degrees), out to whole degrees.
 * Fixed while the panel is open, so a handle never moves under the finger.
 */
fun rangeSliderSpan(sceneLo: Double?, sceneHi: Double?, lo: Double, hi: Double): ClosedFloatingPointRange<Double> {
    val a = minOf(sceneLo ?: lo, lo)
    val b = maxOf(sceneHi ?: hi, hi)
    val pad = maxOf(2.0, (b - a) * 0.15)
    return Math.floor(a - pad)..Math.ceil(b + pad)
}

/**
 * The camera range (gain) the user chose, a setting of its own (persisted), separate from the colour [RangeMode].
 * The names are the user's, the gains the camera's (TPD id5): [Normal] = [Gain.HIGH]
 * (id5 = 1, the power-on gain, about -20...150 C, saturates at 185.1 C); [High] = [Gain.LOW] (id5 = 0, up to about
 * 550 C, coarser). [Auto] starts each connect in HIGH and lets [GainPolicy] switch.
 */
enum class RangeLock {
    Auto, Normal, High;

    /** The gain this lock holds the camera in; null for [Auto]. */
    val fixedGain: Gain?
        get() = when (this) {
            Auto -> null
            Normal -> Gain.HIGH
            High -> Gain.LOW
        }
}

/** The user's name for a gain's range, on the status line, in captures and in the Calibrate panel. */
fun rangeLabelOf(g: Gain): String = if (g == Gain.HIGH) "Normal" else "High"
