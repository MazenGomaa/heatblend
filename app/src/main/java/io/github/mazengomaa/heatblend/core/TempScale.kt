package io.github.mazengomaa.heatblend.core

import java.util.Locale

/** [v] with [decimals] (0 to 2) digits, never "-0.0": a value that rounds to zero has no sign. */
fun fixed(v: Double, decimals: Int): String {
    val t = String.format(Locale.US, FIXED[decimals], v)
    return if (t[0] == '-' && v.isFinite() && t.none { it in '1'..'9' }) t.substring(1) else t
}

/** As [fixed], with "+" before a positive value and zero: a difference. */
fun signed(v: Double, decimals: Int): String = fixed(v, decimals).let { if (it[0] == '-') it else "+$it" }

private val FIXED = arrayOf("%.0f", "%.1f", "%.2f")

enum class Gain { HIGH, LOW }

enum class TempUnit { C, F }

/** User calibration: shown = a + b * camera. Identity by default. */
data class Correction(val a: Double = 0.0, val b: Double = 1.0) {
    fun apply(c: Double): Double = a + b * c
    fun inverse(c: Double): Double = (c - a) / b
}

/**
 * Raw value to shown temperature. Raw values already include any flatten. Over-range text never gets the
 * correction. A difference in F is d * 9/5 with no +32.
 */
class TempScale(val gain: Gain, val unit: TempUnit, val correction: Correction = Correction()) {
    fun celsius(raw: Double): Double = correction.apply(raw / 64.0 - 273.15)

    fun isOverRange(raw: Int): Boolean = gain == Gain.HIGH && raw >= HIGH_GAIN_RAW_MAX

    private fun toShown(c: Double): Double = if (unit == TempUnit.F) c * 9.0 / 5.0 + 32.0 else c

    private fun suffix() = if (unit == TempUnit.F) "F" else "C"

    /** A text made before, by the raw value it was made from. Immutable, so any thread may read one. */
    private class Made(val bits: Long, val text: String)

    // The last texts by raw value: the render thread asks for the same few values frame after frame. A scale is made
    // anew whenever the gain, unit or calibration changes, so no text outlives the scale it was made for. A slot is
    // read and written without a lock: at worst two threads format the same value.
    private val made = arrayOfNulls<Made>(256)
    private val overText by lazy(LazyThreadSafetyMode.PUBLICATION) { ">${Math.round(toShown(rawToCelsius(HIGH_GAIN_RAW_MAX)))} ${suffix()}" }

    fun text(raw: Double, overRange: Boolean): String {
        if (overRange) return overText
        val bits = raw.toRawBits()
        val slot = ((bits * -0x61c8864680b583ebL) ushr 56).toInt()
        made[slot]?.let { if (it.bits == bits) return it.text }
        val t = fixed(toShown(celsius(raw)), 1) + " " + suffix()
        made[slot] = Made(bits, t)
        return t
    }

    fun deltaText(d: Double): String = signed(if (unit == TempUnit.F) d * 9.0 / 5.0 else d, 1) + " " + suffix()

    /** Shown (calibrated) degrees C to raw, whatever the display unit (Manual range and alarms are stored in C). */
    fun celsiusToRaw(shownC: Double): Double = (correction.inverse(shownC) + 273.15) * 64.0

    fun shownToRaw(shown: Double): Double {
        val c = if (unit == TempUnit.F) (shown - 32.0) * 5.0 / 9.0 else shown
        return celsiusToRaw(c)
    }
}
