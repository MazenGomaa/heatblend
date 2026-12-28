package io.github.mazengomaa.heatblend.core

/**
 * Difference mode's colours: blue (cooler than the reference) through white (unchanged) to red (warmer).
 * Index 0 is the full fall, 255 the full rise.
 */
val DIFF_LUT: IntArray = IntArray(256) { i ->
    val t = (i - 127.5) / 127.5 // -1..1
    val (r, g, b) = if (t < 0) {
        val k = -t
        Triple(255 + (0x1E - 255) * k, 255 + (0x50 - 255) * k, 255.0)
    } else {
        Triple(255.0, 255 + (0x28 - 255) * t, 255 + (0x1E - 255) * t)
    }
    (0xFF shl 24) or (Math.round(r).toInt() shl 16) or (Math.round(g).toInt() shl 8) or Math.round(b).toInt()
}

/** Pixels with no difference (saturated in the frame or the reference, HIGH gain): dark grey. */
const val DIFF_NONE = 0xFF404040.toInt()

/**
 * One difference render's result, raw units (64 per camera C): [rangeRaw] is the half-range of the colours (±);
 * [riseRaw] at ([riseX], [riseY]) the largest Δ, [fallRaw] at ([fallX], [fallY]) the smallest (a fall when negative);
 * [valid] false when no pixel had a difference.
 */
class DiffResult {
    var rangeRaw = 0
    var riseRaw = 0
    var riseX = 0
    var riseY = 0
    var fallRaw = 0
    var fallX = 0
    var fallY = 0
    var valid = false
}

/** Size of [renderDifference]'s |Δ| histogram: differences of 64 C and more share the last bin. */
const val DIFF_HIST_BINS = 4096

/**
 * Colours [out] from Δ = [held] − [ref] (raw, both before flatten, so a flatten cancels out) with [DIFF_LUT] over
 * ±range, and finds the largest rise and fall. In HIGH gain ([highGain]) a pixel saturated in either frame has no Δ
 * ([DIFF_NONE]). The range is [lockRaw] when set, else the 99th percentile of |Δ| over the valid pixels, at least
 * [minRaw]. [hist] is scratch of [DIFF_HIST_BINS]. No allocation.
 */
fun renderDifference(
    held: ShortArray, ref: ShortArray, highGain: Boolean, lockRaw: Int?, minRaw: Int, hist: IntArray, out: IntArray, r: DiffResult,
) {
    hist.fill(0)
    var n = 0
    var rise = Int.MIN_VALUE
    var fall = Int.MAX_VALUE
    var riseI = 0
    var fallI = 0
    for (i in held.indices) {
        val h = held[i].toInt() and 0xFFFF
        val f = ref[i].toInt() and 0xFFFF
        if (highGain && (h >= HIGH_GAIN_RAW_MAX || f >= HIGH_GAIN_RAW_MAX)) continue
        val d = h - f
        if (d > rise) { rise = d; riseI = i }
        if (d < fall) { fall = d; fallI = i }
        hist[minOf(Math.abs(d), DIFF_HIST_BINS - 1)]++
        n++
    }
    r.valid = n > 0
    var range = minRaw
    if (lockRaw != null) {
        range = lockRaw
    } else if (n > 0) {
        val target = Math.ceil(0.99 * n).toLong()
        var acc = 0L
        var p = 0
        while (p < DIFF_HIST_BINS - 1) {
            acc += hist[p]
            if (acc >= target) break
            p++
        }
        range = maxOf(p, minRaw)
    }
    range = range.coerceAtLeast(1)
    r.rangeRaw = range
    r.riseRaw = if (n > 0) rise else 0
    r.fallRaw = if (n > 0) fall else 0
    r.riseX = riseI % W
    r.riseY = riseI / W
    r.fallX = fallI % W
    r.fallY = fallI / W
    val k = 127.5f / range
    for (i in held.indices) {
        val h = held[i].toInt() and 0xFFFF
        val f = ref[i].toInt() and 0xFFFF
        out[i] = if (highGain && (h >= HIGH_GAIN_RAW_MAX || f >= HIGH_GAIN_RAW_MAX)) DIFF_NONE
        else DIFF_LUT[(127.5f + (h - f) * k).toInt().coerceIn(0, 255)]
    }
}
