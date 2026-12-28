package io.github.mazengomaa.heatblend.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OrientationTest {
    private fun map(o: Orientation, x: Int, y: Int): List<Int> {
        val out = IntArray(2); o.toDisplay(x, y, out); return out.toList()
    }

    @Test fun defaultRotationPutsSensorUpOnTheLeftSideUp() {
        val o = Orientation.DEFAULT
        assertEquals(192, o.displayWidth()); assertEquals(256, o.displayHeight())
        assertEquals(listOf(191, 0), map(o, 0, 0))
        assertEquals(listOf(191, 255), map(o, 255, 0))
    }

    @Test fun fourQuarterTurnsIsIdentity() {
        val o = Orientation(4, false)
        assertEquals(256, o.displayWidth())
        assertEquals(listOf(17, 33), map(o, 17, 33))
        assertEquals(listOf(17, 33), map(Orientation(0, false), 17, 33))
    }

    @Test fun flipXMirrorsDisplayAxis() {
        for (q in 0..3) {
            val a = map(Orientation(q, false), 10, 20)
            val b = map(Orientation(q, true), 10, 20)
            assertEquals(Orientation(q, false).displayWidth() - 1 - a[0], b[0])
            assertEquals(a[1], b[1])
        }
    }

    @Test fun roundTripAllCornersDistinct() {
        for (q in 0..3) for (f in listOf(false, true)) {
            val o = Orientation(q, f)
            val seen = HashSet<List<Int>>()
            for ((x, y) in listOf(0 to 0, 255 to 0, 0 to 191, 255 to 191)) {
                val d = map(o, x, y)
                assertTrue(d[0] in 0 until o.displayWidth() && d[1] in 0 until o.displayHeight())
                seen.add(d)
            }
            assertEquals(4, seen.size)
        }
    }

    @Test fun toSensorInvertsToDisplayForAllOrientations() {
        val d = IntArray(2); val s = FloatArray(2)
        for (q in 0..3) for (f in listOf(false, true)) {
            val o = Orientation(q, f)
            for ((x, y) in listOf(0 to 0, 255 to 0, 0 to 191, 255 to 191, 128 to 96, 17 to 33)) {
                o.toDisplay(x, y, d)
                o.toSensor(d[0].toFloat(), d[1].toFloat(), s)
                assertEquals("q=$q f=$f ($x,$y)", x.toFloat(), s[0], 1e-4f)
                assertEquals("q=$q f=$f ($x,$y)", y.toFloat(), s[1], 1e-4f)
            }
        }
    }

    @Test fun fitRectNeverCropsPortraitAndLandscape() {
        val p = fitRect(1080f, 2000f, 192, 256)
        assertEquals(1080f, p.width, 0.01f); assertEquals(1440f, p.height, 0.01f)
        assertEquals(0f, p.left, 0.01f); assertEquals(280f, p.top, 0.01f)
        val l = fitRect(2000f, 1080f, 256, 192)
        assertEquals(1080f, l.height, 0.01f); assertEquals(1440f, l.width, 0.01f)
        assertEquals(280f, l.left, 0.01f)
    }

    @Test fun fitRectWiderThanTallImage() {
        val r = fitRect(1000f, 1000f, 256, 192)
        assertEquals(1000f, r.width, 0.01f); assertEquals(750f, r.height, 0.01f)
        assertEquals(125f, r.top, 0.01f)
    }

    @Test fun clampLabelKeepsLabelInsideBounds() {
        val b = FitRect(100f, 50f, 400f, 300f)
        assertEquals(100f to 50f, clampLabel(0f, 0f, 80f, 20f, b))
        assertEquals(420f to 330f, clampLabel(1000f, 1000f, 80f, 20f, b))
        assertEquals(200f to 100f, clampLabel(200f, 100f, 80f, 20f, b))
    }

    /** The draw path's allocation-free variant must agree with [clampLabel] (bigger-than-bounds labels too). */
    @Test fun clampLabelIntoMatchesClampLabel() {
        val b = FitRect(100f, 50f, 400f, 300f)
        val out = FloatArray(2)
        for ((x, y) in listOf(0f to 0f, 1000f to 1000f, 200f to 100f, 450f to 40f)) for ((w, h) in listOf(80f to 20f, 500f to 400f)) {
            clampLabelInto(x, y, w, h, b, out)
            assertEquals(clampLabel(x, y, w, h, b), out[0] to out[1])
        }
    }
}
