package io.github.mazengomaa.heatblend.core

/**
 * Percentile (1/99) palette range in raw units, widened to [minSpanRaw] and smoothed over frames.
 * Callers must not call [update] for blank or FFC frames.
 */
class AutoRange(val minSpanRaw: Int = 192, val smoothing: Float = 0.15f) {
    private val hist = IntArray(65536)
    private var fLo = 0f
    private var fHi = 0f
    /** False until the first [update] after construction or [reset]. */
    var primed = false
        private set

    val lo: Int get() = Math.round(fLo)
    val hi: Int get() = Math.round(fHi)

    fun reset() { primed = false }

    fun update(raw: ShortArray) {
        var mn = 65535
        var mx = 0
        for (s in raw) {
            val v = s.toInt() and 0xFFFF
            hist[v]++
            if (v < mn) mn = v
            if (v > mx) mx = v
        }
        val n = raw.size
        val pLo = pick(mn, mx, (n - 1) * 0.01)
        val pHi = pick(mn, mx, (n - 1) * 0.99)
        java.util.Arrays.fill(hist, mn, mx + 1, 0)
        var tLo = pLo
        var tHi = pHi
        if (tHi - tLo < minSpanRaw) {
            tLo = (pLo + pHi) / 2 - minSpanRaw / 2
            tHi = tLo + minSpanRaw
        }
        if (!primed) {
            fLo = tLo.toFloat(); fHi = tHi.toFloat(); primed = true
        } else {
            fLo += (tLo - fLo) * smoothing
            fHi += (tHi - fHi) * smoothing
        }
    }

    /** Value at 0-based fractional sorted rank [rank], linearly interpolated (as numpy.percentile). */
    private fun pick(mn: Int, mx: Int, rank: Double): Int {
        val k = rank.toLong()
        val frac = rank - k
        var cum = 0L
        var a = -1
        var v = mn
        while (v <= mx) {
            val c = hist[v]
            if (c > 0) {
                cum += c
                if (a < 0 && cum > k) {
                    a = v
                    if (frac == 0.0 || cum > k + 1) return a
                } else if (a >= 0) {
                    return Math.round(a + (v - a) * frac).toInt()
                }
            }
            v++
        }
        return if (a >= 0) a else mx
    }
}
