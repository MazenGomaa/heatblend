package io.github.mazengomaa.heatblend.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FlattenTest {
    private fun rawOf(c: (Int) -> Double) = ShortArray(W * H) { Math.round((c(it) + 273.15) * 64).toInt().toShort() }

    @Test
    fun radiusGeometryMatchesReference() {
        assertEquals(0.0, RADIUS_SQ[(H / 2) * W + W / 2].toDouble(), 0.01)
        assertEquals(1.0, RADIUS_SQ[0].toDouble(), 1e-6)
        assertEquals(1.0, RADIUS_SQ[W * H - 1].toDouble(), 1e-6)
        // mid of the left edge: x = -1 * W/H, y = 0 -> r^2 = (W/H)^2 / (1 + (W/H)^2)
        val k = (W.toDouble() / H).let { it * it }
        assertEquals(k / (1 + k), RADIUS_SQ[((H - 1) / 2) * W].toDouble(), 0.01)
    }

    @Test
    fun fitRecoversSyntheticRing() {
        val fit = fitFlat(rawOf { 20.0 + 1.0 * RADIUS_SQ[it] })
        assertEquals(1.0, fit.b, 0.01)
        assertEquals(0.0, fit.residualSd, 0.02) // raw quantisation is 1/64 deg
    }

    @Test
    fun noisyUniformStillFits() {
        val fit = fitFlat(rawOf { 20.0 + 1.0 * RADIUS_SQ[it] + (if ((it * 7919) % 2 == 0) 0.1 else -0.1) })
        assertEquals(1.0, fit.b, 0.05)
        assertEquals(0.1, fit.residualSd, 0.03)
        assertTrue(flattenFrom(rawOf { 20.0 + RADIUS_SQ[it] + (if (it % 2 == 0) 0.1 else -0.1) }) is FlattenResult.Ok)
    }

    @Test
    fun nonUniformSceneRefused() {
        val r = flattenFrom(rawOf { i ->
            val x = i % W; val y = i / W
            20.0 + RADIUS_SQ[i] + (if (x in 88..168 && y in 56..136) 15.0 else 0.0)
        })
        assertTrue(r is FlattenResult.NotUniform)
        assertTrue((r as FlattenResult.NotUniform).residualSd > FLATTEN_MAX_RESIDUAL_C)
    }

    @Test
    fun offsetsZeroAtCentreAndBAtCorners() {
        val off = flatOffsets(1.25)
        assertEquals(Math.round(1.25 * 64).toInt(), off[0])
        assertEquals(Math.round(1.25 * 64).toInt(), off[W * H - 1])
        assertEquals(0, off[(H / 2) * W + W / 2])
        assertEquals(W * H, off.size)
    }
}
