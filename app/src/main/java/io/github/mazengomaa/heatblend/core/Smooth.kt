package io.github.mazengomaa.heatblend.core

import io.github.mazengomaa.heatblend.NativeLib

/**
 * Smooth picture (display only): a Catmull-Rom (bicubic) upscale of a W x H raw frame by [k] into [out]
 * ((W·k) x (H·k), row-major). Output pixel centres map to source coordinates ((o + 0.5) / k − 0.5); edges repeat. Each
 * value is clamped to the min / max of the 2 x 2 source cell around it, so the upscale never invents a hotter or
 * colder spot than its neighbours. Tables are made once per [k]; [run] allocates nothing.
 * On the phone [run] is the C++ port (render/smooth.cpp, bit-exact; the Kotlin below stays for the JVM tests).
 */
class Smoother(val k: Int) {
    val outW = W * k
    val outH = H * k
    val out = ShortArray(outW * outH)

    /** The last [run] used the C++ port (for the `ui` log). */
    @Volatile var ranNative = false
        private set
    private val tmp = FloatArray(outW * H) // after the horizontal pass
    private val cellLo = IntArray(W * H)
    private val cellHi = IntArray(W * H)
    private val xi = IntArray(outW * 4)
    private val xw = FloatArray(outW * 4)
    private val x0 = IntArray(outW)
    private val x1 = IntArray(outW)
    private val yi = IntArray(outH * 4)
    private val yw = FloatArray(outH * 4)
    private val y0 = IntArray(outH)
    private val y1 = IntArray(outH)

    init {
        taps(W, k, xi, xw, x0, x1)
        taps(H, k, yi, yw, y0, y1)
    }

    fun run(src: ShortArray) {
        ranNative = NativeLib.loaded && NativeLib.nativeSmooth(src, k, out)
        if (!ranNative) runKotlin(src)
    }

    internal fun runKotlin(src: ShortArray) {
        // Min / max of the 2 x 2 source cell whose top left is (x, y): once per cell, not once per output pixel.
        for (y in 0 until H) {
            val r0 = y * W
            val r1 = (if (y + 1 < H) y + 1 else y) * W
            for (x in 0 until W) {
                val xb = if (x + 1 < W) x + 1 else x
                val a = src[r0 + x].toInt() and 0xFFFF
                val b = src[r0 + xb].toInt() and 0xFFFF
                val c = src[r1 + x].toInt() and 0xFFFF
                val d = src[r1 + xb].toInt() and 0xFFFF
                cellLo[r0 + x] = minOf(minOf(a, b), minOf(c, d))
                cellHi[r0 + x] = maxOf(maxOf(a, b), maxOf(c, d))
            }
        }
        for (y in 0 until H) {
            val row = y * W
            val trow = y * outW
            for (ox in 0 until outW) {
                val b = ox * 4
                tmp[trow + ox] = xw[b] * (src[row + xi[b]].toInt() and 0xFFFF) +
                    xw[b + 1] * (src[row + xi[b + 1]].toInt() and 0xFFFF) +
                    xw[b + 2] * (src[row + xi[b + 2]].toInt() and 0xFFFF) +
                    xw[b + 3] * (src[row + xi[b + 3]].toInt() and 0xFFFF)
            }
        }
        for (oy in 0 until outH) {
            val b = oy * 4
            val r0 = yi[b] * outW
            val r1 = yi[b + 1] * outW
            val r2 = yi[b + 2] * outW
            val r3 = yi[b + 3] * outW
            val w0 = yw[b]
            val w1 = yw[b + 1]
            val w2 = yw[b + 2]
            val w3 = yw[b + 3]
            val c0 = y0[oy] * W
            val orow = oy * outW
            for (ox in 0 until outW) {
                val v = Math.round(w0 * tmp[r0 + ox] + w1 * tmp[r1 + ox] + w2 * tmp[r2 + ox] + w3 * tmp[r3 + ox])
                val cell = c0 + x0[ox]
                val lo = cellLo[cell]
                val hi = cellHi[cell]
                out[orow + ox] = (if (v < lo) lo else if (v > hi) hi else v).toShort()
            }
        }
    }

    private companion object {
        /** For each of the n·k outputs along an axis of [n] samples: the 4 source taps, their weights and the cell. */
        fun taps(n: Int, k: Int, idx: IntArray, w: FloatArray, c0: IntArray, c1: IntArray) {
            for (o in 0 until n * k) {
                val s = (o + 0.5) / k - 0.5
                val f = Math.floor(s).toInt()
                val t = (s - f).toFloat()
                val t2 = t * t
                val t3 = t2 * t
                val b = o * 4
                w[b] = (-t3 + 2 * t2 - t) / 2
                w[b + 1] = (3 * t3 - 5 * t2 + 2) / 2
                w[b + 2] = (-3 * t3 + 4 * t2 + t) / 2
                w[b + 3] = (t3 - t2) / 2
                for (j in 0 until 4) idx[b + j] = (f - 1 + j).coerceIn(0, n - 1)
                c0[o] = f.coerceIn(0, n - 1)
                c1[o] = (c0[o] + 1).coerceAtMost(n - 1)
            }
        }
    }
}
