package io.github.mazengomaa.heatblend.blend

import io.github.mazengomaa.heatblend.core.BlendAlignment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.tan

class BlendGeometryTest {
    private val eps = 1e-9
    private fun map(a: BlendAlignment, x: Double, y: Double): DoubleArray {
        val out = DoubleArray(2); BlendGeometry.mapPoint(a, x, y, out); return out
    }

    /**
     * On a phone in landscape (Blend Mix: the photo reached only the left ~80 % of the thermal picture): the default
     * alignment for the Android 14 phone (HFOV 66.27 deg; focal / sensor width from it) on a landscape screen (ROTATION_90, sensor
     * at 90 deg, so the photo needs no turn). Returns the photo's left and right edges on a 1000 px wide thermal fit.
     */
    private fun android14LandscapePhotoEdges(distanceM: Double): Pair<Double, Double> {
        val hfov = 66.27
        val fOverW = 1 / (2 * tan(Math.toRadians(hfov / 2)))
        // The scale of the build that was tested (0.8.1-a6: thermal HFOV 50 deg).
        val d = BlendGeometry.defaultAlignment(hfov, 4.0 * fOverW, 4.0, thermalBelow = true).copy(scale = BlendGeometry.defaultScale(hfov, 50.0))
        val shift = BlendGeometry.parallaxFromOptics(BlendSettings.BASELINE_M, 4.0 * fOverW, 4.0) / distanceM
        val a = BlendGeometry.forDisplay(d.copy(dy = shift), 1)
        val aff = DoubleArray(6).also { BlendGeometry.affine(a, it) }
        val m = FloatArray(9)
        BlendGeometry.photoToScreen(aff, 640, 480, rotationDeg = 0, fitLeft = 0f, fitTop = 0f, fitW = 1000f, fitH = 750f, out = m)
        return m[2].toDouble() to (m[0] * 640 + m[2]).toDouble()
    }

    @Test fun landscapePhotoCoversTheWholeThermalPictureAtAFarDistance() {
        val (l, r) = android14LandscapePhotoEdges(1000.0)
        assertTrue("left $l", l <= 0.0)
        assertTrue("right $r", r >= 1000.0)
    }

    @Test fun landscapePhotoReachesOnlyEightyPercentAtFortyCentimetresByParallax() {
        // 0.15 m baseline along the long axis (horizontal in landscape): at 0.40 m focus the phone camera does not see
        // the right fifth of what the thermal camera sees. What the Android 14 phone showed (laptop at 0.49 m, focus reads low).
        val (l, r) = android14LandscapePhotoEdges(0.40)
        assertTrue("left $l", l <= 0.0)
        assertEquals(800.0, r, 15.0)
    }

    @Test fun identityAlignmentMapsEachPointToItself() {
        for ((x, y) in listOf(0.0 to 0.0, 0.5 to 0.5, 1.0 to 0.25, 0.3 to 0.9)) {
            val p = map(BlendAlignment(), x, y)
            assertEquals(x, p[0], eps); assertEquals(y, p[1], eps)
        }
    }

    @Test fun scaleAndOffsetActAboutTheCentre() {
        val a = BlendAlignment(scale = 0.5, dx = 0.1, dy = -0.05)
        val c = map(a, 0.5, 0.5)
        assertEquals(0.6, c[0], eps); assertEquals(0.45, c[1], eps)
        val tl = map(a, 0.0, 0.0)
        assertEquals(0.35, tl[0], eps); assertEquals(0.2, tl[1], eps)
    }

    @Test fun photoCroppedFromTheSensorRaisesTheNormalisedParallax() {
        assertEquals(0.15 * 6.3 / 9.8 / 0.75, BlendGeometry.parallaxFromOptics(0.15, 6.3, 9.8, 0.75), eps)
    }

    @Test fun affineNumbersMatchMapPoint() {
        val a = BlendAlignment(scale = 1.2, dx = 0.111, dy = 0.178)
        val m = DoubleArray(6); BlendGeometry.affine(a, m)
        val p = map(a, 0.2, 0.7)
        assertEquals(m[0] * 0.2 + m[1] * 0.7 + m[2], p[0], eps)
        assertEquals(m[3] * 0.2 + m[4] * 0.7 + m[5], p[1], eps)
        assertEquals(0.0, m[1], eps); assertEquals(0.0, m[3], eps)
    }

    @Test fun displayRotationTurnsTheAxis() {
        fun axis(r: Int, below: Boolean = true) = BlendGeometry.parallaxAxis(r, below).let { it.first to it.second }
        assertEquals(0.0 to 1.0, axis(0))   // portrait: thermal below the lenses, close things move down in the photo
        assertEquals(1.0 to 0.0, axis(1))   // ROTATION_90: phone bottom on the right
        assertEquals(0.0 to -1.0, axis(2))
        assertEquals(-1.0 to 0.0, axis(3))
        assertEquals(0.0 to -1.0, axis(0, below = false))
        assertEquals(axis(1), axis(5))
    }

    /** Measured on the Android 14 phone against its phone camera (HFOV 66.27 deg): the thermal picture spans 0.660 of the photo. */
    @Test fun thermalFieldOfViewIsTheMeasuredOne() {
        assertEquals(46.6, BlendGeometry.THERMAL_HFOV_DEG, 0.0)
        assertEquals(0.660, BlendGeometry.defaultScale(66.27), 0.002)
    }

    @Test fun defaultScaleFromTheFieldsOfView() {
        val s = BlendGeometry.defaultScale(phoneHfovDeg = 80.0)
        assertEquals(tan(Math.toRadians(BlendGeometry.THERMAL_HFOV_DEG / 2)) / tan(Math.toRadians(40.0)), s, eps)
        assertEquals(1.0, BlendGeometry.defaultScale(BlendGeometry.THERMAL_HFOV_DEG), eps)
    }

    /** A thermal point drawn at screen S must have its photo pixel drawn at S too, for every photo rotation. */
    @Test fun photoToScreenPutsEachPhotoPixelUnderItsThermalPoint() {
        val a = BlendAlignment(scale = 0.7, dx = 0.04, dy = -0.01)
        val aff = DoubleArray(6); BlendGeometry.affine(a, aff)
        val pw = 320; val ph = 240
        val fitL = 10.0; val fitT = 20.0; val fitW = 300.0; val fitH = 400.0
        for (rot in intArrayOf(0, 90, 180, 270)) {
            val m = FloatArray(9); BlendGeometry.photoToScreen(aff, pw, ph, rot, fitL.toFloat(), fitT.toFloat(), fitW.toFloat(), fitH.toFloat(), m)
            val upW = if (rot % 180 == 0) pw else ph; val upH = if (rot % 180 == 0) ph else pw
            for ((tx, ty) in listOf(0.5 to 0.5, 0.1 to 0.2, 0.9 to 0.7)) {
                val p = map(a, tx, ty)
                // upright photo pixel -> sensor photo pixel (undo a clockwise turn of [rot])
                val ux = p[0] * upW; val uy = p[1] * upH
                val (sx, sy) = when (rot) {
                    0 -> ux to uy
                    90 -> uy to (ph - ux)
                    180 -> (pw - ux) to (ph - uy)
                    else -> (pw - uy) to ux
                }
                val screenX = m[0] * sx + m[1] * sy + m[2]; val screenY = m[3] * sx + m[4] * sy + m[5]
                assertEquals("rot $rot x", fitL + tx * fitW, screenX, 1e-3)
                assertEquals("rot $rot y", fitT + ty * fitH, screenY, 1e-3)
            }
            assertEquals(0f, m[6]); assertEquals(0f, m[7]); assertEquals(1f, m[8])
        }
    }

    @Test fun alignmentTurnsWithTheScreen() {
        val a = BlendAlignment(scale = 0.7, dx = 0.05, dy = 0.02)
        val r1 = BlendGeometry.forDisplay(a, 1) // ROTATION_90: the phone's right edge points up, its bottom right
        assertEquals(0.02, r1.dx, eps); assertEquals(-0.05, r1.dy, eps)
        assertEquals(0.7, r1.scale, eps)
        assertEquals(a, BlendGeometry.forDisplay(a, 0))
        for (r in 0..3) { // back to the portrait frame
            val back = BlendGeometry.fromDisplay(BlendGeometry.forDisplay(a, r), r)
            assertEquals(a.dx, back.dx, eps); assertEquals(a.dy, back.dy, eps)
        }
    }

    @Test fun defaultIsLinedUpAtTwoMetres() {
        val d = BlendGeometry.defaultAlignment(80.0, 6.3, 9.8, true)
        assertEquals(BlendGeometry.defaultScale(80.0), d.scale, eps)
        assertEquals(0.0, d.dx, eps); assertEquals(0.15 * 6.3 / 9.8 / 2, d.dy, eps)
        assertEquals(-d.dy, BlendGeometry.defaultAlignment(80.0, 6.3, 9.8, false).dy, eps)
        assertEquals(BlendAlignment(0.6, 0.0, 0.0), BlendGeometry.defaultAlignment(0.0, 0.0, 0.0, true)) // optics not known yet
    }
}
