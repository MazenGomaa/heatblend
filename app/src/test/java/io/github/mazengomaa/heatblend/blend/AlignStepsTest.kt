package io.github.mazengomaa.heatblend.blend

import io.github.mazengomaa.heatblend.core.BlendAlignment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Align screen's small steps. */
class AlignStepsTest {
    private val default = BlendAlignment(0.6)

    /** On screen the photo point p sits at thermal t = c + (p - c - offset) / scale. */
    @Test
    fun rightMovesThePhotoRight() {
        assertEquals(-0.6 / 192, moveStep(default, 1, 0, 192, 256, mirrored = false).dx, 1e-12)
        assertEquals(0.6 / 192, moveStep(default, 1, 0, 192, 256, mirrored = true).dx, 1e-12)
        assertEquals(BlendAlignment(0.6, 0.0, -0.6 / 256), moveStep(default, 0, 1, 192, 256, mirrored = false))
        assertEquals(BlendAlignment(0.6, 0.0, -0.6 / 256), moveStep(default, 0, 1, 192, 256, mirrored = true))
    }

    @Test
    fun aStepIsOneThermalPixelInEveryRotation() {
        val saved = BlendAlignment(0.7, 0.04, -0.03)
        val p = DoubleArray(2)
        val q = DoubleArray(2)
        for (r in 0..3) {
            val w = if (r % 2 == 0) 192 else 256
            val h = 448 - w
            val before = BlendGeometry.forDisplay(saved, r)
            BlendGeometry.mapPoint(before, 0.5, 0.5, p)
            val stored = BlendGeometry.fromDisplay(moveStep(before, 1, 0, w, h, mirrored = false), r)
            BlendGeometry.mapPoint(BlendGeometry.forDisplay(stored, r), 0.5 + 1.0 / w, 0.5, q)
            assertEquals("rotation $r, x", p[0], q[0], 1e-9)
            assertEquals("rotation $r, y", p[1], q[1], 1e-9)
        }
    }

    @Test
    fun sizeSteps() {
        assertEquals(100, sizePercent(default, default))
        val up = sizeStep(default.copy(dx = 0.1, dy = 0.2), default, 1)
        assertEquals(101, sizePercent(up, default))
        assertTrue("a larger photo: $up", up.scale < 0.6)
        assertEquals("the offset stays", 0.1 to 0.2, up.dx to up.dy)
        assertEquals(100, sizePercent(sizeStep(up, default, -1), default))
        val pinched = BlendAlignment(0.6 / 1.004)
        assertEquals(101, sizePercent(sizeStep(pinched, default, 1), default))
    }

    @Test
    fun theSizeHasLimits() {
        var a = default
        repeat(1000) { a = sizeStep(a, default, 1) }
        assertEquals(0.2, a.scale, 1e-12)
        repeat(1000) { a = sizeStep(a, default, -1) }
        assertEquals(3.0, a.scale, 1e-12)
        assertTrue("not stuck at the limit", sizeStep(a, default, 1).scale < 3.0)
    }
}
