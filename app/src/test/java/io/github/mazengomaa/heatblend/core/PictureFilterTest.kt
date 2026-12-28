package io.github.mazengomaa.heatblend.core

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PictureFilterTest {
    private fun frame(v: (x: Int, y: Int) -> Int) = ShortArray(W * H) { v(it % W, it / W).toShort() }
    private fun at(a: ShortArray, x: Int, y: Int) = a[y * W + x].toInt() and 0xFFFF
    private fun run(src: ShortArray, normal: Boolean = true, noise: Boolean = false, detail: Boolean = false): ShortArray =
        PictureFilter().also { it.run(src, normal, noise, detail) }.out

    /** Mean difference to the right-hand neighbour: how grainy the picture is. */
    private fun grain(a: ShortArray): Double {
        var s = 0L
        for (y in 0 until H) for (x in 0 until W - 1) s += abs(at(a, x, y) - at(a, x + 1, y))
        return s.toDouble() / (H * (W - 1))
    }

    @Test fun aFlatFrameStaysFlat() {
        val flat = frame { _, _ -> 20000 }
        for (normal in listOf(true, false)) assertTrue(flat.contentEquals(run(flat, normal, noise = true, detail = true)))
    }

    @Test fun noiseFilterRemovesTheAlternateColumnPattern() {
        val out = run(frame { x, _ -> 20000 + if (x % 2 == 0) 3 else -3 }, noise = true)
        for (y in 0 until H) for (x in 0 until W) assertTrue("($x,$y) ${at(out, x, y)}", abs(at(out, x, y) - 20000) <= 1)
    }

    @Test fun noiseFilterRemovesMostGrainOfASensorLikeFrame() {
        val rnd = java.util.Random(3)
        val src = frame { _, _ -> 20000 + Math.round(rnd.nextGaussian() * 4).toInt() }
        assertTrue(grain(run(src, noise = true)) < grain(src) / 3)
    }

    @Test fun noiseFilterKeepsAnEdgeAndASmallHotSpot() {
        val out = run(frame { x, y -> if (x == 60 && y == 60) 20200 else if (x < 128) 20000 else 20400 }, noise = true)
        // The pattern step, limited to 10 raw a pixel, may move an edge pixel by 10 x (Q0 + Q1) = 4.9 raw (0.08 C of 6 C).
        assertTrue(abs(at(out, 127, 100) - 20000) <= 5)
        assertTrue(abs(at(out, 128, 100) - 20400) <= 5)
        assertTrue("spot ${at(out, 60, 60)}", at(out, 60, 60) >= 20180)
    }

    @Test fun highCameraRangeFiltersLargerNoise() {
        val src = frame { x, _ -> 20000 + if (x % 2 == 0) 32 else -32 }
        assertTrue(grain(run(src, normal = false, noise = true)) <= 2.0)
        assertTrue(grain(run(src, normal = true, noise = true)) > 30.0)
    }

    @Test fun detailBoostStrengthensAThinLine() {
        val out = run(frame { x, _ -> if (x == 100) 20020 else 20000 }, detail = true)
        assertTrue("line ${at(out, 100, 50)}", at(out, 100, 50) in 20034..20037) // 20 + 20 x (1 - 5 / 25)
        assertEquals(20000, at(out, 50, 50))
    }

    @Test fun detailBoostIsLimitedAtAStrongEdge() {
        val step = frame { x, _ -> if (x < 128) 20000 else 24000 }
        val out = run(step, detail = true)
        for (i in step.indices) assertTrue(abs(out[i] - step[i]) <= 40)
        assertEquals(24040, at(out, 128, 50))
    }

    @Test fun valuesNeverWrapAtTheEndsOfTheRawRange() {
        val out = run(frame { x, _ -> if (x < 128) 0 else 65535 }, normal = false, noise = true, detail = true)
        assertEquals(0, at(out, 127, 50))
        assertEquals(65535, at(out, 128, 50))
    }
}
