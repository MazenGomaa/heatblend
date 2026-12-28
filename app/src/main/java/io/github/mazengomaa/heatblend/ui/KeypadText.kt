package io.github.mazengomaa.heatblend.ui

import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.core.parseTemperature

/** What a typed temperature may be (shown C): the camera reads about -20 to 550 C, with some room on both sides. */
internal val TYPED_LIMITS_C = -40.0..600.0

/** "−40 to 600 C": [limits] (C) in [unit], under the typed value. */
internal fun limitsText(limits: ClosedFloatingPointRange<Double>, unit: TempUnit): String =
    "${fieldText(limits.start, unit).removeSuffix(".0")} to ${fieldText(limits.endInclusive, unit).removeSuffix(".0")} ${unit.suffix()}".replace('-', '−')

/** [c] when it is inside [limits], a limit typed as it is shown (one decimal) counting as inside; else null. */
internal fun withinLimits(c: Double, limits: ClosedFloatingPointRange<Double>): Double? =
    c.takeIf { it >= limits.start - 0.05 && it <= limits.endInclusive + 0.05 }?.coerceIn(limits)

/** A key of the app's number keypad (the phone keyboard has no minus sign on some phones). */
sealed interface Key {
    data class Digit(val n: Int) : Key
    object Dot : Key
    object Sign : Key
    object Delete : Key
}

private const val MAX_DIGITS = 4 // up to 9999, enough for any degree value

/**
 * The keypad's text. It starts as the current value, shown as selected: the first digit or dot replaces it, while
 * ± and delete edit it. One dot, at most [decimals] decimals, a leading "-" only.
 */
data class KeypadText(val text: String, val fresh: Boolean, val decimals: Int = 1) {
    fun press(k: Key): KeypadText {
        val neg = text.startsWith("-")
        val body = text.removePrefix("-")
        val sign = if (neg) "-" else ""
        return when (k) {
            is Key.Digit -> {
                val b = if (fresh) "" else body
                val dot = b.indexOf('.')
                val full = if (dot < 0) b.length >= MAX_DIGITS else b.length - dot - 1 >= decimals
                if (full) copy(fresh = false) else typed((if (fresh) "" else sign) + b + k.n)
            }
            Key.Dot -> {
                val b = if (fresh) "" else body
                if ('.' in b) copy(fresh = false)
                else typed((if (fresh) "" else sign) + (if (b.isEmpty()) "0." else "$b."))
            }
            Key.Sign -> typed(if (neg) body else "-$body")
            Key.Delete -> typed(text.dropLast(1)) // "-" stays, so a negative can be typed after clearing
        }
    }

    private fun typed(t: String) = copy(text = t, fresh = false)

    /** Degrees C, or null when the text is not a number yet ("", "-"). A trailing dot is fine. */
    fun valueC(unit: TempUnit): Double? = parseTemperature(text.removeSuffix("."), unit)

    companion object {
        fun start(text: String, decimals: Int = 1) = KeypadText(text, fresh = true, decimals)
    }
}
