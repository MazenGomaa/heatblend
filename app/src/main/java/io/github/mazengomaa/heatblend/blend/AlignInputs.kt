package io.github.mazengomaa.heatblend.blend

import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.core.displayWidth
import io.github.mazengomaa.heatblend.core.toDisplay

/** Turns the pictures into what [EdgeAlign] reads. One-off work per auto-align: allocates. */
object AlignInputs {
    class Lum(val values: FloatArray, val width: Int, val height: Int)

    /** Camera °C (raw/64 − 273.15) of each pixel, in display orientation [o] (displayWidth x displayHeight). */
    fun thermalC(raw: ShortArray, o: Orientation): FloatArray {
        val out = FloatArray(W * H)
        val d = IntArray(2)
        val dw = o.displayWidth()
        for (y in 0 until H) for (x in 0 until W) {
            o.toDisplay(x, y, d)
            out[d[1] * dw + d[0]] = ((raw[y * W + x].toInt() and 0xFFFF) / 64.0 - 273.15).toFloat()
        }
        return out
    }

    /** Luminance (0..255) of an ARGB picture [w] x [h], turned [rotationDeg] clockwise to upright. */
    fun photoLum(argb: IntArray, w: Int, h: Int, rotationDeg: Int): Lum {
        val r = Math.floorMod(rotationDeg / 90, 4)
        val uw = if (r % 2 == 0) w else h
        val uh = if (r % 2 == 0) h else w
        val out = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val c = argb[y * w + x]
            val l = (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) / 256f
            val (ux, uy) = when (r) {
                0 -> x to y
                1 -> (h - 1 - y) to x
                2 -> (w - 1 - x) to (h - 1 - y)
                else -> y to (w - 1 - x)
            }
            out[uy * uw + ux] = l
        }
        return Lum(out, uw, uh)
    }
}
