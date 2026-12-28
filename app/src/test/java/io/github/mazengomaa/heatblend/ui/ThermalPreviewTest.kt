package io.github.mazengomaa.heatblend.ui

import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.TestFrames
import io.github.mazengomaa.heatblend.core.W
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThermalPreviewTest {
    @Test
    fun hottestPixelIsWhiteAndColdestIsBlack() {
        val raw = TestFrames.raw("iron_01.bin")
        val out = IntArray(W * H)
        grayPreview(raw, out)
        var hot = 0
        var cold = 0
        for (i in raw.indices) {
            if ((raw[i].toInt() and 0xFFFF) > (raw[hot].toInt() and 0xFFFF)) hot = i
            if ((raw[i].toInt() and 0xFFFF) < (raw[cold].toInt() and 0xFFFF)) cold = i
        }
        assertEquals(0xFFFFFFFF.toInt(), out[hot])
        assertEquals(0xFF000000.toInt(), out[cold])
    }

    @Test
    fun uniformFrameGivesOneMidGrey() {
        val raw = ShortArray(W * H) { 19_000.toShort() }
        val out = IntArray(W * H)
        grayPreview(raw, out)
        assertEquals(1, out.toSet().size)
        val grey = out[0] and 0xFF
        assertTrue("grey=$grey", grey in 120..135)
        assertEquals(0xFF, out[0] ushr 24)
    }

    @Test
    fun oneHotPixelDoesNotFlattenTheScene() {
        val raw = ShortArray(W * H) { (19_000 + (it % 50)).toShort() }
        raw[0] = 40_000.toShort() // a single 1000 degree pixel
        val out = IntArray(W * H)
        grayPreview(raw, out)
        val distinct = out.drop(1).map { it and 0xFF }.toSet().size
        assertTrue("distinct greys=$distinct", distinct > 20)
    }

    @Test
    fun alphaIsAlwaysOpaque() {
        val raw = TestFrames.raw("iron_01.bin")
        val out = IntArray(W * H)
        grayPreview(raw, out)
        assertTrue(out.all { (it ushr 24) == 0xFF })
    }
}
