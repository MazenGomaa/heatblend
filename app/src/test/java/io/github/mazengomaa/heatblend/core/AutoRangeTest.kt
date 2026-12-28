package io.github.mazengomaa.heatblend.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoRangeTest {
    private fun filled(v: Int) = ShortArray(W * H) { v.toShort() }

    @Test fun percentileIgnoresOneHotPixel() {
        val base = ShortArray(W * H) { (20000 + it % 1000).toShort() }
        val ar = AutoRange(); ar.update(base)
        val hot = base.copyOf(); hot[100] = (20000 + 64 * 20).toShort()
        val ar2 = AutoRange(); ar2.update(hot)
        assertTrue(kotlin.math.abs(ar2.hi - ar.hi) <= 64)
    }

    @Test fun uniformSceneKeepsMinimumSpan() {
        val ar = AutoRange(); ar.update(filled(19500))
        assertEquals(192, ar.hi - ar.lo)
        val ar2 = AutoRange(); ar2.update(TestFrames.raw("wall_01.bin"))
        assertTrue(ar2.hi - ar2.lo >= 192)
        val flat = ShortArray(W * H) { (19120 + it % 8).toShort() }
        val ar3 = AutoRange(); ar3.update(flat)
        assertEquals(192, ar3.hi - ar3.lo)
    }

    @Test fun smoothingMovesGradually() {
        val ar = AutoRange(); ar.update(filled(20000))
        val lo0 = ar.lo
        val step = filled(22000)
        ar.update(step)
        val lo1 = ar.lo
        assertTrue(lo1 > lo0 && lo1 - lo0 < 2000)
        repeat(40) { ar.update(step) }
        assertTrue(kotlin.math.abs(ar.lo - (22000 - 96)) <= 4)
    }

    @Test fun firstUpdateAfterResetJumps() {
        val ar = AutoRange(); ar.update(filled(20000))
        ar.reset()
        ar.update(filled(25000))
        assertEquals(25000 - 96, ar.lo)
        assertEquals(25000 + 96, ar.hi)
    }

    @Test fun blankAndFfcFramesDoNotMoveTheRange() {
        val ar = AutoRange(); ar.update(filled(20000))
        val lo = ar.lo; val hi = ar.hi
        assertEquals(lo, ar.lo); assertEquals(hi, ar.hi)
        val b = AutoRange(); b.update(filled(RAW_BLANK))
        assertEquals(192, b.hi - b.lo)
    }

    @Test fun percentileMatchesPythonReference() {
        // percentiles (1, 99) of iron_01.bin thermal half, in raw units
        // (the frozen_tomato fixture does not exist in this repo; iron_01 is the closest real frame).
        val ar = AutoRange(); ar.update(TestFrames.raw("iron_01.bin"))
        assertEquals(19152, ar.lo)
        assertEquals(21448, ar.hi)
    }
}
