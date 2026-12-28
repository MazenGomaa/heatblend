package io.github.mazengomaa.heatblend.blend

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Measure sync: how much later the thermal picture shows a movement than the phone picture. Each stream gives
 * a motion signal (one value per frame: the mean absolute change from the frame before, [meanAbsDiff]) with its frame
 * times; both are resampled to 5 ms steps and cross-correlated over −300..+300 ms. The lag with the highest normalised
 * correlation (refined between steps) is the sync offset: positive = thermal later. Refuses with [TOO_LITTLE_MOTION]
 * when a signal hardly varies (nothing moved), and with [NO_CLEAR_PEAK] when the best correlation is weak, lies at the end
 * of the searched lags (the true peak may be outside), or has a rival (steady waving matches itself one wave later).
 */
object LatencyEstimator {
    const val TOO_LITTLE_MOTION = "TooLittleMotion"
    const val NO_CLEAR_PEAK = "NoClearPeak"
    private const val STEP_NS = 5_000_000L
    private const val MAX_LAG_MS = 300
    private const val MIN_VARIATION = 0.25 // standard deviation / mean of a motion signal
    private const val MIN_QUALITY = 0.4
    private const val RIVAL = 0.9 // a second peak this close to the best one makes the best one a guess

    sealed class Result {
        data class Ok(val lagMs: Int, val quality: Double) : Result()
        data class Refused(val reason: String) : Result()
    }

    /** Mean |a − b| over the first [n] values. */
    fun meanAbsDiff(a: FloatArray, b: FloatArray, n: Int): Double {
        var s = 0.0
        for (i in 0 until n) s += abs(a[i] - b[i])
        return if (n > 0) s / n else 0.0
    }

    /** Thermal motion [tm] at times [tt] (first [tn]); phone motion [pm] at [pt] (first [pn]); times elapsedRealtimeNanos. */
    fun estimate(tt: LongArray, tm: DoubleArray, tn: Int, pt: LongArray, pm: DoubleArray, pn: Int): Result {
        if (tn < 10 || pn < 10 || variation(tm, tn) < MIN_VARIATION || variation(pm, pn) < MIN_VARIATION) {
            return Result.Refused(TOO_LITTLE_MOTION)
        }
        val t0 = tt[0]; val p0 = pt[0]
        val ts = resample(tt, tm, tn, t0)
        val ps = resample(pt, pm, pn, p0)
        val maxK = MAX_LAG_MS / 5
        val corr = DoubleArray(2 * maxK + 1)
        var best = 0
        for (k in -maxK..maxK) {
            // thermal at time t matches phone at t − lag: thermal index i (time t0 + i·step) ↔ phone time t0 + i·step − lag
            val shift = t0 - k * STEP_NS - p0 // phone time offset of thermal index 0
            corr[k + maxK] = ncc(ts, ps, shift)
            if (corr[k + maxK] > corr[best]) best = k + maxK
        }
        val q = corr[best]
        if (q < MIN_QUALITY || best == 0 || best == corr.size - 1 || hasRival(corr, best)) return Result.Refused(NO_CLEAR_PEAK)
        var lag = (best - maxK) * 5.0
        // parabola through the peak and its neighbours
        val a = corr[best - 1]; val b = corr[best]; val c = corr[best + 1]
        val d = a - 2 * b + c
        if (d < 0) lag += 5.0 * 0.5 * (a - c) / d
        return Result.Ok(lag.roundToInt(), q)
    }

    /** Whether [corr] comes back to within 10 % of its [best] value after it has fallen below that, on either side. */
    private fun hasRival(corr: DoubleArray, best: Int): Boolean {
        val limit = corr[best] * RIVAL
        for (step in intArrayOf(-1, 1)) {
            var k = best
            while (k in corr.indices && corr[k] >= limit) k += step
            while (k in corr.indices) {
                if (corr[k] >= limit) return true
                k += step
            }
        }
        return false
    }

    /** Linear interpolation of ([t], [m]) at [t0] + i·5 ms up to the last time. */
    private fun resample(t: LongArray, m: DoubleArray, n: Int, t0: Long): DoubleArray {
        val count = ((t[n - 1] - t0) / STEP_NS).toInt() + 1
        val out = DoubleArray(count)
        var j = 0
        for (i in 0 until count) {
            val x = t0 + i * STEP_NS
            while (j < n - 2 && t[j + 1] < x) j++
            val span = (t[j + 1] - t[j]).toDouble()
            val f = if (span > 0) ((x - t[j]) / span).coerceIn(0.0, 1.0) else 0.0
            out[i] = m[j] + (m[j + 1] - m[j]) * f
        }
        return out
    }

    /** NCC of thermal samples [a] with phone samples [b], thermal index 0 at phone time offset [shiftNs] from b's start. */
    private fun ncc(a: DoubleArray, b: DoubleArray, shiftNs: Long): Double {
        val off = Math.floorDiv(shiftNs, STEP_NS).toInt()
        var sa = 0.0; var sb = 0.0; var sab = 0.0; var saa = 0.0; var sbb = 0.0; var n = 0
        for (i in a.indices) {
            val j = i + off
            if (j < 0 || j >= b.size) continue
            val x = a[i]; val y = b[j]
            sa += x; sb += y; sab += x * y; saa += x * x; sbb += y * y; n++
        }
        if (n < 20) return -1.0
        val va = saa - sa * sa / n; val vb = sbb - sb * sb / n
        if (va <= 0 || vb <= 0) return -1.0
        return (sab - sa * sb / n) / sqrt(va * vb)
    }

    private fun variation(m: DoubleArray, n: Int): Double {
        var s = 0.0; var ss = 0.0
        for (i in 0 until n) { s += m[i]; ss += m[i] * m[i] }
        val mean = s / n
        val sd = sqrt(maxOf(0.0, ss / n - mean * mean))
        return if (mean > 0) sd / mean else 0.0
    }
}
