package io.github.mazengomaa.heatblend.core

import io.github.mazengomaa.heatblend.NativeLib
import kotlin.math.abs

/**
 * Noise filter and Detail boost (display only): cleans the values the picture is coloured from; readings, isotherm,
 * alarms and saved raw data never use [out]. Each frame is filtered alone, so nothing trails or lags.
 *
 * Noise filter: 1. subtract the alternate-column pattern (the sign of every other column flipped, a 7-tap average along
 * the row, flipped back); 2. edge-keeping smoothing, 5 taps along the row and then 5 along the column, where a
 * neighbour counts less the more its 3 x 3 mean differs. Both remove only noise-sized differences, so an edge or a hot
 * spot stays. Detail boost: adds the difference to the 5 x 5 mean once more, up to a limit. Every limit is
 * [HIGH_RANGE_FACTOR] times larger in the High camera range, whose noise is that much stronger. Edges repeat.
 *
 * On the phone [run] is the C++ port (render/picture_filter.cpp, bit-exact; the Kotlin stays for the JVM tests).
 * [run] allocates nothing.
 */
class PictureFilter {
    val out = ShortArray(W * H)

    /** The last [run] used the C++ port. */
    @Volatile var ranNative = false
        private set

    private val v = FloatArray(W * H)
    private val g = FloatArray(W * H) // without the column pattern
    private val m = FloatArray(W * H) // 3 x 3 means of g
    private val h = FloatArray(W * H) // smoothed along the row
    private val pad = FloatArray(W + 6) // one row with its edges extended
    private val padM = FloatArray(W + 4)

    /** Filters [src]; [normalRange]: the camera's Normal range (high gain), else its High range. */
    fun run(src: ShortArray, normalRange: Boolean, noise: Boolean, detail: Boolean) {
        val k = if (normalRange) 1f else HIGH_RANGE_FACTOR
        ranNative = NativeLib.loaded && NativeLib.nativePictureFilter(src, k, noise, detail, out)
        if (!ranNative) runKotlin(src, k, noise, detail)
    }

    internal fun runKotlin(src: ShortArray, k: Float, noise: Boolean, detail: Boolean) {
        for (i in v.indices) v[i] = (src[i].toInt() and 0xFFFF).toFloat()
        if (noise) removeNoise(k)
        if (detail) boost(k)
        for (i in v.indices) out[i] = (minOf(maxOf(v[i], 0f), 65535f) + 0.5f).toInt().toShort()
    }

    private fun removeNoise(k: Float) {
        val limit = PATTERN_LIMIT * k
        for (y in 0 until H) {
            val row = y * W
            for (x in 0 until W) {
                val a = v[row + maxOf(x - 1, 0)]
                val b = v[row + minOf(x + 1, W - 1)]
                val d = minOf(maxOf((v[row + x] * 2f - a - b) * 0.25f, -limit), limit)
                pad[x + 3] = if (x and 1 == 1) -d else d
            }
            for (i in 1..3) { pad[3 - i] = pad[3 + i]; pad[W + 2 + i] = pad[W + 2 - i] } // mirrored
            for (x in 0 until W) {
                val c = x + 3
                val a = Q0 * pad[c] + Q1 * (pad[c - 1] + pad[c + 1]) + Q2 * (pad[c - 2] + pad[c + 2]) + Q3 * (pad[c - 3] + pad[c + 3])
                g[row + x] = v[row + x] - (if (x and 1 == 1) -a else a)
            }
        }
        for (y in 0 until H) {
            val up = maxOf(y - 1, 0) * W
            val row = y * W
            val dn = minOf(y + 1, H - 1) * W
            for (x in 0 until W) pad[x + 1] = g[up + x] + g[row + x] + g[dn + x]
            pad[0] = pad[1]; pad[W + 1] = pad[W]
            for (x in 0 until W) m[row + x] = (pad[x] + pad[x + 1] + pad[x + 2]) / 9f
        }
        val r = 1f / (5f * (EDGE * k) * (EDGE * k))
        for (y in 0 until H) {
            val row = y * W
            for (x in 0 until W) { pad[x + 2] = g[row + x]; padM[x + 2] = m[row + x] }
            extend2(pad)
            extend2(padM)
            for (x in 0 until W) {
                val c = x + 2
                h[row + x] = five(pad[c - 2], pad[c - 1], pad[c], pad[c + 1], pad[c + 2], padM[c - 2], padM[c - 1], padM[c], padM[c + 1], padM[c + 2], r)
            }
        }
        val t = KEEP_LIMIT * k
        for (y in 0 until H) {
            val a = maxOf(y - 2, 0) * W
            val b = maxOf(y - 1, 0) * W
            val row = y * W
            val d = minOf(y + 1, H - 1) * W
            val e = minOf(y + 2, H - 1) * W
            for (x in 0 until W) {
                val s = five(h[a + x], h[b + x], h[row + x], h[d + x], h[e + x], m[a + x], m[b + x], m[row + x], m[d + x], m[e + x], r)
                // Taken away in full up to the limit, fading to nothing at twice it.
                val rest = g[row + x] - s
                v[row + x] = g[row + x] - rest * minOf(maxOf(2f - abs(rest) / t, 0f), 1f)
            }
        }
    }

    private fun extend2(p: FloatArray) { p[0] = p[2]; p[1] = p[2]; p[W + 2] = p[W + 1]; p[W + 3] = p[W + 1] }

    /** The middle one of five neighbours smoothed: weights fall with the distance and with the difference of their means. */
    private fun five(v0: Float, v1: Float, v2: Float, v3: Float, v4: Float, m0: Float, m1: Float, m2: Float, m3: Float, m4: Float, r: Float): Float {
        val w0 = weight(m0 - m2, r) * S2
        val w1 = weight(m1 - m2, r) * S1
        val w3 = weight(m3 - m2, r) * S1
        val w4 = weight(m4 - m2, r) * S2
        return (v2 + w0 * v0 + w1 * v1 + w3 * v3 + w4 * v4) / (1f + w0 + w1 + w3 + w4)
    }

    private fun weight(d: Float, r: Float): Float {
        val a = maxOf(1f - d * d * r, 0f)
        return a * a
    }

    private fun boost(k: Float) {
        val limit = BOOST_LIMIT * k
        for (y in 0 until H) {
            val a = maxOf(y - 2, 0) * W
            val b = maxOf(y - 1, 0) * W
            val row = y * W
            val d = minOf(y + 1, H - 1) * W
            val e = minOf(y + 2, H - 1) * W
            for (x in 0 until W) pad[x + 2] = v[a + x] + v[b + x] + v[row + x] + v[d + x] + v[e + x]
            extend2(pad)
            for (x in 0 until W) {
                val mean = (pad[x] + pad[x + 1] + pad[x + 2] + pad[x + 3] + pad[x + 4]) / 25f
                g[row + x] = v[row + x] + minOf(maxOf(v[row + x] - mean, -limit), limit)
            }
        }
        g.copyInto(v)
    }

    companion object {
        const val HIGH_RANGE_FACTOR = 7f

        // Raw units (64 = 1 C) in the Normal range.
        private const val PATTERN_LIMIT = 10f
        private const val EDGE = 4f
        private const val KEEP_LIMIT = 5f
        private const val BOOST_LIMIT = 40f

        // exp(-i^2 / 4.5), i = 0..3, normalised over the 7 taps; exp(-1 / 2.88) and exp(-4 / 2.88).
        private const val Q0 = 0.270682149f
        private const val Q1 = 0.216745321f
        private const val Q2 = 0.111280758f
        private const val Q3 = 0.0366328454f
        private const val S1 = 0.706648278f
        private const val S2 = 0.249352209f
    }
}
