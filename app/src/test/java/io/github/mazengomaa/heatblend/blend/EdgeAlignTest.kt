package io.github.mazengomaa.heatblend.blend

import io.github.mazengomaa.heatblend.core.BlendAlignment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.random.Random

class EdgeAlignTest {
    private val tw = 192
    private val th = 256

    /** The scene in thermal display coordinates (normalised): rectangles and a circle on a 20 C wall. */
    private fun sceneC(u: Double, v: Double): Double {
        val du = u - 0.62; val dv = v - 0.35
        return when {
            du * du + dv * dv < 0.012 -> 45.0
            u in 0.15..0.40 && v in 0.55..0.85 -> 32.0
            u in 0.55..0.90 && v in 0.62..0.72 -> 12.0
            u in 0.10..0.30 && v in 0.10..0.25 -> 38.0
            else -> 20.0
        }
    }

    private fun thermal(noise: Double = 0.05, flat: Boolean = false): FloatArray {
        val r = Random(5)
        return FloatArray(tw * th) { i ->
            val u = (i % tw + 0.5) / tw; val v = (i / tw + 0.5) / th
            ((if (flat) 21.0 else sceneC(u, v)) + r.nextDouble(-noise, noise)).toFloat()
        }
    }

    /** Upright photo luminance (0..255) of the scene seen through [truth]; outside the thermal view the wall goes on. */
    private fun photo(truth: BlendAlignment, pw: Int = 360, ph: Int = 480, noise: Double = 4.0, flat: Boolean = false): FloatArray {
        val r = Random(9)
        return FloatArray(pw * ph) { i ->
            val pu = (i % pw + 0.5) / pw; val pv = (i / pw + 0.5) / ph
            val u = 0.5 + (pu - 0.5 - truth.dx) / truth.scale
            val v = 0.5 + (pv - 0.5 - truth.dy) / truth.scale
            val c = if (flat) 21.0 else sceneC(u, v)
            ((c - 10.0) * 5.0 + 40.0 + r.nextDouble(-noise, noise)).toFloat().coerceIn(0f, 255f)
        }
    }

    private val start = BlendAlignment(scale = 0.6)

    @Test fun recoversAKnownShiftAndScale() {
        // Shifted by (12, -7) thermal pixels and scaled 1.1 from the starting alignment.
        val s = start.scale * 1.1
        val truth = start.copy(scale = s, dx = 12.0 / tw * s, dy = -7.0 / th * s)
        val r = EdgeAlign.align(thermal(), tw, th, photo(truth), 360, 480, start)
        assertTrue("got $r", r is EdgeAlign.Result.Ok)
        val a = (r as EdgeAlign.Result.Ok).alignment
        assertTrue("scale ${a.scale} vs $s", abs(a.scale / s - 1) <= 0.02)
        assertTrue("dx ${a.dx * tw / s} px vs 12", abs(a.dx - truth.dx) * tw / s <= 2.0)
        assertTrue("dy ${a.dy * th / s} px vs -7", abs(a.dy - truth.dy) * th / s <= 2.0)
        assertTrue(r.confidence > 0.0 && r.score > 0.0)
    }

    @Test fun aFlatWallRefusesTooFewEdges() {
        val r = EdgeAlign.align(thermal(flat = true), tw, th, photo(start, flat = true), 360, 480, start)
        assertEquals(EdgeAlign.Result.Refused(EdgeAlign.TOO_FEW_EDGES), r)
    }

    @Test fun aRepeatingPatternRefusesAmbiguous() {
        // Vertical stripes 0.1 apart: a shift by one period fits as well as the true one.
        val stripes = FloatArray(tw * th) { i -> if (((i % tw) * 10 / tw) % 2 == 0) 30f else 20f }
        val pw = 360; val ph = 480
        val lum = FloatArray(pw * ph) { i ->
            val u = 0.5 + ((i % pw + 0.5) / pw - 0.5) / start.scale
            if ((Math.floor(u * 10).toInt() and 1) == 0) 140f else 90f
        }
        val r = EdgeAlign.align(stripes, tw, th, lum, pw, ph, start)
        assertAmbiguous(r)
    }

    /** A picture of [w] x [h] from values at its normalised coordinates, seen by the phone through [start]. */
    private fun photoOf(w: Int = 360, h: Int = 480, lum: (Double, Double) -> Double): FloatArray {
        val r = Random(9)
        return FloatArray(w * h) { i ->
            val u = 0.5 + ((i % w + 0.5) / w - 0.5) / start.scale; val v = 0.5 + ((i / w + 0.5) / h - 0.5) / start.scale
            (lum(u, v) + r.nextDouble(-4.0, 4.0)).toFloat().coerceIn(0f, 255f)
        }
    }

    private fun thermalOf(c: (Double, Double) -> Double): FloatArray {
        val r = Random(5)
        return FloatArray(tw * th) { i -> (c((i % tw + 0.5) / tw, (i / tw + 0.5) / th) + r.nextDouble(-0.05, 0.05)).toFloat() }
    }

    @Test fun aHotGlowDoesNotPullTheMatch() {
        // A warm body with a clear outline, and a soft glow, far hotter, that the photo does not show. The photo has clutter elsewhere.
        fun body(u: Double, v: Double) = (u in 0.12..0.42 && v in 0.10..0.38) || (u in 0.22..0.32 && v in 0.38..0.60)
        val c = thermalOf { u, v ->
            val d = ((u - 0.68) * (u - 0.68) + (v - 0.72) * (v - 0.72)) / (2 * 0.09 * 0.09)
            20.0 + (if (body(u, v)) 8.0 else 0.0) + 90.0 * Math.exp(-d)
        }
        val lum = photoOf { u, v ->
            val clutter = u in 0.75..1.15 && v in 0.35..0.75 && (Math.floor(u * 23).toInt() * 7 + Math.floor(v * 31).toInt() * 5) % 3 == 0
            if (body(u, v)) 130.0 else if (clutter) 230.0 else 70.0
        }
        val r = EdgeAlign.align(c, tw, th, lum, 360, 480, start)
        assertTrue("got $r", r is EdgeAlign.Result.Ok)
        assertTrue("off by ${offBy((r as EdgeAlign.Result.Ok).alignment, start, tw, th)} px", offBy(r.alignment, start, tw, th) <= 2.0)
    }

    @Test fun unrelatedPicturesAreRefused() {
        // A hot round thing against a shelf of boxes: one busy area each, nothing in common.
        val c = thermalOf { u, v ->
            val d = (u - 0.35) * (u - 0.35) + (v - 0.4) * (v - 0.4)
            if (d < 0.02) 60.0 else if (u + v > 1.5) 26.0 else 20.0
        }
        val lum = photoOf { u, v -> if (u in 0.5..0.9 && v in 0.5..0.8 && (u * 20).toInt() % 3 != 0) 200.0 else 80.0 }
        assertAmbiguous(EdgeAlign.align(c, tw, th, lum, 360, 480, start))
    }

    /** Refused as ambiguous, with the score that was not enough. */
    private fun assertAmbiguous(r: EdgeAlign.Result) {
        assertTrue("got $r", r is EdgeAlign.Result.Refused)
        assertEquals(EdgeAlign.AMBIGUOUS, (r as EdgeAlign.Result.Refused).reason)
        assertNotNull(r.score)
    }

    @Test fun aNearMatchNeedsLessOfALead() {
        assertTrue(EdgeAlign.accepted(0.17, 1.53, 6.3, 0.06)) // the laptop on the desk
        assertTrue(EdgeAlign.accepted(0.17, 1.30, 12.0, 0.12)) // on the limits
        assertFalse(EdgeAlign.accepted(0.17, 1.29, 6.0, 0.06))
        assertFalse(EdgeAlign.accepted(0.17, 1.53, 12.1, 0.06)) // too far
        assertFalse(EdgeAlign.accepted(0.17, 1.53, 6.0, 0.13)) // too much resizing
        assertFalse(EdgeAlign.accepted(0.16, 2.0, 0.0, 0.0)) // weak score
        assertTrue(EdgeAlign.accepted(0.17, 1.65, 60.0, 0.3)) // far: the old rule
        assertFalse(EdgeAlign.accepted(0.18, 1.63, 60.0, 0.3)) // the worst wrong pair
        assertTrue(EdgeAlign.accepted(0.17, null, 60.0, 0.3)) // no runner-up
    }

    /** Distance between two alignments in thermal pixels. */
    private fun offBy(a: BlendAlignment, truth: BlendAlignment, w: Int, h: Int) =
        hypot((a.dx - truth.dx) * w / truth.scale, (a.dy - truth.dy) * h / truth.scale)
}
