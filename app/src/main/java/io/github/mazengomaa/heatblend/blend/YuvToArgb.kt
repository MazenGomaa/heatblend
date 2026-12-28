package io.github.mazengomaa.heatblend.blend

import java.nio.ByteBuffer

/** YUV_420_888 to ARGB, full-range BT.601 (what Camera2 YUV carries), integer maths, no allocation. */
object YuvToArgb {
    /**
     * [y] with [yRow] bytes per row; [u], [v] at half resolution with [uvRow] bytes per row and [uvPixel] bytes between
     * samples (1 planar, 2 interleaved). Writes [width] x [height] opaque pixels into [out], stride [width].
     * Reads by absolute index, so the buffers' positions are untouched.
     */
    fun convert(
        y: ByteBuffer, yRow: Int, u: ByteBuffer, v: ByteBuffer, uvRow: Int, uvPixel: Int,
        width: Int, height: Int, out: IntArray,
    ) {
        var o = 0
        for (row in 0 until height) {
            val yBase = row * yRow
            val cBase = (row shr 1) * uvRow
            for (col in 0 until width) {
                val yy = (y.get(yBase + col).toInt() and 0xFF) shl 10
                val ci = cBase + (col shr 1) * uvPixel
                val cb = (u.get(ci).toInt() and 0xFF) - 128
                val cr = (v.get(ci).toInt() and 0xFF) - 128
                // 1.402, 0.344136, 0.714136, 1.772 in 1/1024 steps, rounded
                val r = (yy + 1436 * cr + 512) shr 10
                val g = (yy - 352 * cb - 731 * cr + 512) shr 10
                val b = (yy + 1815 * cb + 512) shr 10
                out[o++] = (0xFF shl 24) or (clamp(r) shl 16) or (clamp(g) shl 8) or clamp(b)
            }
        }
    }

    /**
     * [convert] on plain arrays (the camera's planes copied once per frame): the chroma terms are worked out once per
     * 2 x 2 block. Same results as the ByteBuffer version, several times faster on the phone's camera thread.
     */
    fun convert(
        y: ByteArray, yRow: Int, u: ByteArray, v: ByteArray, uvRow: Int, uvPixel: Int,
        width: Int, height: Int, out: IntArray,
    ) {
        var row = 0
        while (row < height) {
            val rows = if (row + 1 < height) 2 else 1
            val cBase = (row shr 1) * uvRow
            var col = 0
            while (col < width) {
                val ci = cBase + (col shr 1) * uvPixel
                val cb = (u[ci].toInt() and 0xFF) - 128
                val cr = (v[ci].toInt() and 0xFF) - 128
                val rd = 1436 * cr + 512
                val gd = -352 * cb - 731 * cr + 512
                val bd = 1815 * cb + 512
                val cols = if (col + 1 < width) 2 else 1
                for (dy in 0 until rows) {
                    val yb = (row + dy) * yRow + col
                    val ob = (row + dy) * width + col
                    for (dx in 0 until cols) {
                        val yy = (y[yb + dx].toInt() and 0xFF) shl 10
                        out[ob + dx] = (0xFF shl 24) or (clamp((yy + rd) shr 10) shl 16) or (clamp((yy + gd) shr 10) shl 8) or clamp((yy + bd) shr 10)
                    }
                }
                col += 2
            }
            row += 2
        }
    }

    private fun clamp(c: Int) = if (c < 0) 0 else if (c > 255) 255 else c
}
