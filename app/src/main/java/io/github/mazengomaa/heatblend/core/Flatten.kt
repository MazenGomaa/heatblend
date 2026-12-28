package io.github.mazengomaa.heatblend.core

/** Residual SD (deg C) above which the scene is not uniform enough to fit the edge ring. */
const val FLATTEN_MAX_RESIDUAL_C = 0.5

/** The squared radius: 0 at the centre and 1 at the corners; x is scaled by W/H. */
val RADIUS_SQ: FloatArray = FloatArray(W * H).also { out ->
    val cy = (H - 1) / 2.0
    val cx = (W - 1) / 2.0
    val aspect = W.toDouble() / H
    val rMax = Math.hypot(1.0, aspect) // the corner: (±1, ±1 * W/H)
    for (y in 0 until H) for (x in 0 until W) {
        val r = Math.hypot((y - cy) / cy, (x - cx) / cx * aspect) / rMax
        out[y * W + x] = (r * r).toFloat()
    }
}

/** Least-squares fit c = a + b * r^2 in deg C: [b] is the ring at the corners, [residualSd] the scatter left over. */
data class FlatFit(val b: Double, val residualSd: Double)

fun fitFlat(raw: ShortArray): FlatFit {
    val n = W * H
    var sx = 0.0; var sy = 0.0; var sxx = 0.0; var sxy = 0.0
    for (i in 0 until n) {
        val x = RADIUS_SQ[i].toDouble()
        val y = rawToCelsius(raw[i].toInt() and 0xFFFF)
        sx += x; sy += y; sxx += x * x; sxy += x * y
    }
    val den = n * sxx - sx * sx
    val b = (n * sxy - sx * sy) / den
    val a = (sy - b * sx) / n
    var ss = 0.0
    for (i in 0 until n) {
        val e = rawToCelsius(raw[i].toInt() and 0xFFFF) - (a + b * RADIUS_SQ[i])
        ss += e * e
    }
    return FlatFit(b, Math.sqrt(ss / n))
}

sealed interface FlattenResult {
    data class Ok(val b: Double, val residualSd: Double) : FlattenResult
    /** "Point at a uniform surface (wall, sky, lens cap) and try again". */
    data class NotUniform(val residualSd: Double) : FlattenResult
}

fun flattenFrom(raw: ShortArray): FlattenResult {
    val fit = fitFlat(raw)
    return if (fit.b.isFinite() && fit.residualSd <= FLATTEN_MAX_RESIDUAL_C) FlattenResult.Ok(fit.b, fit.residualSd)
    else FlattenResult.NotUniform(fit.residualSd)
}

/** Per-pixel raw offset round(b * 64 * r^2), subtracted from the raw frame before any reading. Compute once per flatten. */
fun flatOffsets(b: Double): IntArray = IntArray(W * H) { Math.round(b * 64.0 * RADIUS_SQ[it]).toInt() }
