package io.github.mazengomaa.heatblend.blend

import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.W
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class AlignInputsTest {
    @Test fun thermalCelsiusInDisplayOrientation() {
        val raw = ShortArray(W * H) { ((273.15 + 20.0) * 64).toInt().toShort() }
        raw[0] = ((273.15 + 40.0) * 64).toInt().toShort() // sensor (0, 0)
        val o = Orientation(1, false) // one turn clockwise: sensor (0, 0) -> display (H - 1, 0)
        val c = AlignInputs.thermalC(raw, o)
        assertEquals(40.0, c[H - 1].toDouble(), 0.01)
        assertEquals(20.0, c[0].toDouble(), 0.01)
        assertEquals(W * H, c.size)
    }

    @Test fun photoLuminanceTurnedUpright() {
        // 3 x 2 picture: white at (0, 0), black elsewhere; a 90-degree turn puts it at upright (1, 0) of a 2 x 3 picture.
        val argb = IntArray(6) { 0xFF000000.toInt() }
        argb[0] = 0xFFFFFFFF.toInt()
        val lum = AlignInputs.photoLum(argb, 3, 2, 90)
        assertArrayEquals(floatArrayOf(0f, 255f, 0f, 0f, 0f, 0f), lum.values, 0.6f)
        assertEquals(2, lum.width); assertEquals(3, lum.height)
        assertEquals(255f, AlignInputs.photoLum(argb, 3, 2, 0).values[0], 0.6f)
        assertEquals(255f, AlignInputs.photoLum(argb, 3, 2, 180).values[5], 0.6f)
        assertEquals(255f, AlignInputs.photoLum(argb, 3, 2, 270).values[4], 0.6f)
    }
}
