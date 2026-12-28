package io.github.mazengomaa.heatblend.core

import java.util.Locale
import kotlin.math.abs

/** A saved user calibration and the camera parameters (camera units) it was taken at. points = (camera C, true C). */
data class SavedCalibration(
    val correction: Correction,
    val emsAt: Int,
    val tuAt: Int,
    val points: List<Pair<Double, Double>>,
    val savedAtMs: Long,
)

sealed interface FitResult {
    data class Ok(val correction: Correction) : FitResult
    /** [reason] is in C; [kind] lets the UI say it in the display unit ([reasonText]). */
    data class Rejected(val reason: String, val kind: RejectKind? = null) : FitResult
}

enum class RejectKind { OFFSET, GAP, SLOPE, POINT }

private const val MAX_OFFSET_C = 20.0
private const val MAX_POINT_OFFSET_SHARE = 0.1
private const val MIN_POINT_GAP_C = 10.0
private const val MIN_SLOPE = 0.8
private const val MAX_SLOPE = 1.25

/** Point 1: offset only, T_shown = T + a. */
fun fitOnePoint(cameraC: Double, trueC: Double): FitResult {
    val a = trueC - cameraC
    if (!a.isFinite() || abs(a) > MAX_OFFSET_C) return FitResult.Rejected("Offset over 20 C: check the thermocouple", RejectKind.OFFSET)
    return FitResult.Ok(Correction(a, 1.0))
}

/**
 * Point 2: slope and offset through both points, T_shown = a + b * T. Each point may be off by [MAX_OFFSET_C], or by 10 %
 * of its true temperature where that is more (a hot target).
 */
fun fitTwoPoints(c1: Double, t1: Double, c2: Double, t2: Double): FitResult {
    if (!(abs(c1 - c2) >= MIN_POINT_GAP_C)) return FitResult.Rejected("Points under 10 C apart: use a hotter or colder second point", RejectKind.GAP)
    val b = (t2 - t1) / (c2 - c1)
    if (!(b in MIN_SLOPE..MAX_SLOPE)) return FitResult.Rejected("Slope outside 0.80 to 1.25: check both readings", RejectKind.SLOPE)
    fun off(c: Double, t: Double) = abs(t - c) > maxOf(MAX_OFFSET_C, MAX_POINT_OFFSET_SHARE * abs(t))
    if (off(c1, t1) || off(c2, t2)) return FitResult.Rejected("A point is off by over 20 C: check the thermocouple", RejectKind.POINT)
    return FitResult.Ok(Correction(t1 - b * c1, b))
}

/** The rejection in [unit]: the C limits as differences (x 9/5, no +32) in F. */
fun FitResult.Rejected.reasonText(unit: TempUnit): String {
    if (unit == TempUnit.C) return reason
    return when (kind) {
        RejectKind.OFFSET -> "Offset over 36 F: check the thermocouple"
        RejectKind.POINT -> "A point is off by over 36 F: check the thermocouple"
        RejectKind.GAP -> "Points under 18 F apart: use a hotter or colder second point"
        RejectKind.SLOPE, null -> reason
    }
}

/**
 * The correction in [unit]. In F the same line is shown_F = b * camera_F + a', with a' = 9/5 a + 32 (1 - b); for an
 * offset-only correction (b = 1) that is the offset as a difference, 9/5 a.
 */
fun Correction.describe(unit: TempUnit): String {
    if (unit == TempUnit.C) return describe()
    if (a == 0.0 && b == 1.0) return "none"
    val af = 9.0 / 5.0 * a + 32.0 * (1 - b)
    if (b == 1.0) return signed(af, 1) + " F"
    val sign = signed(af, 1).take(1)
    return String.format(Locale.US, "x%.2f %s %.1f F", b, sign, abs(af))
}

fun Correction.describe(): String {
    if (a == 0.0 && b == 1.0) return "none"
    if (b == 1.0) return signed(a, 1) + " C"
    val sign = signed(a, 1).take(1)
    return String.format(Locale.US, "x%.2f %s %.1f C", b, sign, abs(a))
}

/**
 * Steady when the last windowMs of samples span less than maxSpreadC. Fixed ring, no allocation in add().
 * Steady needs the in-window samples to reach back to the window start and number at least 25, so a data gap is never steady.
 * Not thread-safe: the caller confines it to one thread.
 */
class SteadyMeter(val windowMs: Long = 2_000, val maxSpreadC: Double = 0.3) {
    private val times = LongArray(CAPACITY)
    private val values = DoubleArray(CAPACITY)
    private var count = 0
    private var head = 0 // next write slot

    fun add(nowMs: Long, c: Double) {
        times[head] = nowMs
        values[head] = c
        head = (head + 1) % CAPACITY
        if (count < CAPACITY) count++
    }

    fun reset() { count = 0; head = 0 }

    private fun slot(i: Int) = (head - 1 - i + 2 * CAPACITY) % CAPACITY // i = 0 newest

    val steady: Boolean
        get() {
            if (count < MIN_SAMPLES) return false
            val newest = times[slot(0)]
            var lo = Double.POSITIVE_INFINITY
            var hi = Double.NEGATIVE_INFINITY
            var n = 0
            var oldest = newest
            for (i in 0 until count) {
                val s = slot(i)
                if (newest - times[s] > windowMs) break
                if (values[s] < lo) lo = values[s]
                if (values[s] > hi) hi = values[s]
                oldest = times[s]
                n++
            }
            // The in-window samples themselves must span the window (a data gap must not count) and be dense enough.
            if (n < MIN_SAMPLES || oldest > newest - windowMs + EDGE_TOLERANCE_MS) return false
            return hi - lo < maxSpreadC
        }

    /** Mean of the samples inside the window (NaN when empty). */
    val mean: Double
        get() {
            if (count == 0) return Double.NaN
            val newest = times[slot(0)]
            var sum = 0.0
            var n = 0
            for (i in 0 until count) {
                val s = slot(i)
                if (newest - times[s] > windowMs) break
                sum += values[s]; n++
            }
            return sum / n
        }

    private companion object {
        const val CAPACITY = 100
        const val MIN_SAMPLES = 25 // about 1 s at 25 fps
        const val EDGE_TOLERANCE_MS = 100L // about one frame interval of slack at the window start
    }
}

enum class CalBadge { NONE, ACTIVE, PARAMS_CHANGED }

fun calBadge(saved: SavedCalibration?, ems: Int, tu: Int): CalBadge = when {
    saved == null -> CalBadge.NONE
    saved.emsAt != ems || saved.tuAt != tu -> CalBadge.PARAMS_CHANGED
    else -> CalBadge.ACTIVE
}

/** Status-line text for the badge; null when no calibration is saved. */
fun calBadgeText(saved: SavedCalibration?, ems: Int, tu: Int): String? = when (calBadge(saved, ems, tu)) {
    CalBadge.NONE -> null
    CalBadge.ACTIVE -> CAL_OK_TEXT
    CalBadge.PARAMS_CHANGED -> if (saved!!.emsAt != ems) CAL_EMS_TEXT else CAL_AMBIENT_TEXT
}

const val CAL_OK_TEXT = "Cal ✓"
const val CAL_EMS_TEXT = "Cal ⚠ ε changed"
const val CAL_AMBIENT_TEXT = "Cal ⚠ ambient changed"
