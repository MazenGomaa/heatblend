package io.github.mazengomaa.heatblend.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtremesTest {
    private fun base() = ShortArray(W * H) { 20000 }

    @Test fun `finds hottest and coldest with coordinates`() {
        val a = base()
        a[10 * W + 30] = 25000
        a[100 * W + 200] = 15000
        val e = Extremes(); e.compute(a, a, false)
        assertEquals(30, e.hotX); assertEquals(10, e.hotY); assertEquals(25000, e.hotRaw)
        assertEquals(200, e.coldX); assertEquals(100, e.coldY); assertEquals(15000, e.coldRaw)
    }

    @Test fun centreIsBoxMean() {
        val a = base()
        val e = Extremes(); e.compute(a, a, false)
        assertEquals(20000.0, e.centreRaw, 1e-9)
        assertEquals(spotMean(a, W / 2, H / 2), e.centreRaw, 1e-9)
    }

    @Test fun hotMarkerOverRangeIsFlagged() {
        val a = base(); a[5] = HIGH_GAIN_RAW_MAX.toShort()
        val e = Extremes(); e.compute(a, a, true)
        assertTrue(e.hotOverRange)
        assertEquals(">185 C", TempScale(Gain.HIGH, TempUnit.C).text(e.hotRaw.toDouble(), e.hotOverRange))
        e.compute(a, a, false)
        assertFalse(e.hotOverRange)
    }

    @Test fun allEqualFrameDoesNotCrash() {
        val e = Extremes(); val b = base(); e.compute(b, b, true)
        assertEquals(0, e.hotX); assertEquals(0, e.coldY)
        assertEquals(e.hotRaw, e.coldRaw)
    }

    private val c20 = Math.round((20.0 + 273.15) * 64).toInt()

    private fun frameWithBlob(size: Int): ShortArray {
        val a = ShortArray(W * H) { c20.toShort() }
        val x0 = 100; val y0 = 80
        for (y in y0 until y0 + size) for (x in x0 until x0 + size) a[y * W + x] = (c20 + 20 * 64).toShort()
        return a
    }

    @Test fun smallHotTargetDetected() {
        val a = frameWithBlob(3)
        val e = Extremes(); e.compute(a, a, true)
        assertEquals(9, e.hotRegionPixels)
        assertTrue(e.smallHotTarget())
    }

    @Test fun largeHotTargetNotSmall() {
        val a = frameWithBlob(15)
        val e = Extremes(); e.compute(a, a, true)
        assertEquals(121, e.hotRegionPixels) // the marker is the blob's top-left pixel: 11 x 11 of it is in the 21 x 21 box
        assertFalse(e.smallHotTarget())
    }

    @Test fun uniformFrameNotSmall() {
        val a = ShortArray(W * H) { c20.toShort() }
        val e = Extremes(); e.compute(a, a, true)
        assertFalse(e.smallHotTarget())
    }

    @Test fun smallBlobBelowFiveDegreesNotSmall() {
        val a = ShortArray(W * H) { c20.toShort() }
        a[50 * W + 50] = (c20 + 319).toShort()
        val e = Extremes(); e.compute(a, a, true)
        assertFalse(e.smallHotTarget())
        a[50 * W + 50] = (c20 + 320).toShort()
        e.compute(a, a, true)
        assertTrue(e.smallHotTarget())
    }

    @Test fun overRangeDecidedOnOriginal() {
        val orig = base(); orig[7] = 29_400.toShort(); orig[9] = 29_000.toShort()
        val work = orig.copyOf(); work[7] = 29_000.toShort(); work[9] = 29_400.toShort()
        val e = Extremes(); e.compute(work, orig, true)
        assertTrue(e.hotOverRange)
        assertEquals(7, e.hotX) // the saturated pixel carries the hot marker
        e.compute(work, orig, false)
        assertFalse(e.hotOverRange)
        assertEquals(9, e.hotX)
    }

    @Test fun centreOverRangeOnAnySaturatedOriginalPixelInTheBox() {
        val cx = W / 2; val cy = H / 2
        val a = base(); a[(cy + 2) * W + cx - 2] = 30_000.toShort() // a corner of the 5x5
        val e = Extremes(); e.compute(a, a, true)
        assertTrue(e.centreOverRange)
        e.compute(a, a, false)
        assertFalse(e.centreOverRange) // LOW gain: no over-range
        val outside = base(); outside[(cy + 3) * W + cx] = 30_000.toShort()
        e.compute(outside, outside, true)
        assertFalse(e.centreOverRange)
        val orig = base(); orig[cy * W + cx] = 30_000.toShort()
        val work = base() // flatten pulled it down: still over range, decided on the original
        e.compute(work, orig, true)
        assertTrue(e.centreOverRange)
    }
}
