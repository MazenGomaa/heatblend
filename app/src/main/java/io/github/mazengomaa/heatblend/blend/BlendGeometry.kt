package io.github.mazengomaa.heatblend.blend

import io.github.mazengomaa.heatblend.core.BlendAlignment
import kotlin.math.tan

/**
 * Where a point of the thermal picture lies in the phone photo. Both pictures are normalised to [0,1]² after their
 * display orientation (both are 4:3, so one scale serves both axes):
 *
 *     photo = c + scale·(thermal − c) + (dx, dy),   c = (0.5, 0.5)
 *
 * The subject distance is not part of it: an alignment fits things at the distance it was made at.
 * Pure maths: the UI turns [affine] into an android.graphics.Matrix.
 */
object BlendGeometry {
    /**
     * Thermal camera horizontal field of view: 46.6 deg ± 3 %, measured on 2026-11-12 against the Android 14 phone's camera (a 38 cm
     * display at 1.36 m). The maker does not publish it.
     */
    const val THERMAL_HFOV_DEG = 46.6

    /** Thermal picture width as a fraction of the photo width, from the two fields of view. */
    fun defaultScale(phoneHfovDeg: Double, thermalHfovDeg: Double = THERMAL_HFOV_DEG): Double =
        tan(Math.toRadians(thermalHfovDeg / 2)) / tan(Math.toRadians(phoneHfovDeg / 2))

    /**
     * Normalised photo shift per 1/m for lenses [baselineM] apart: baseline·focal/sensorWidth, divided by
     * [photoWidthNorm], the fraction of the sensor width (along the parallax axis) the photo covers.
     */
    fun parallaxFromOptics(baselineM: Double, focalMm: Double, sensorWidthMm: Double, photoWidthNorm: Double = 1.0): Double =
        baselineM * focalMm / sensorWidthMm / photoWidthNorm

    /**
     * Unit parallax axis in display coordinates (y down) for display rotation [quarterTurns] (Surface.ROTATION_*):
     * the direction of the phone's bottom edge. With the thermal camera below the lenses ([thermalBelow], default),
     * near things sit higher in the thermal picture than in the photo, so the photo point lies further along this axis.
     * **Sign to verify on the phone.**
     */
    fun parallaxAxis(quarterTurns: Int, thermalBelow: Boolean = true): Pair<Double, Double> {
        val (x, y) = when (Math.floorMod(quarterTurns, 4)) {
            0 -> 0.0 to 1.0
            1 -> 1.0 to 0.0
            2 -> 0.0 to -1.0
            else -> -1.0 to 0.0
        }
        return if (thermalBelow) x to y else (0.0 - x) to (0.0 - y) // 0.0 - x: never -0.0
    }

    /** The default alignment is lined up for things this far away. */
    const val DEFAULT_DISTANCE_M = 2.0

    /** Thermal width / photo width when the phone's field of view is not known yet. */
    private const val FALLBACK_SCALE = 0.6

    /**
     * Before any manual alignment: scale from the fields of view, offset along the phone's long axis (portrait frame)
     * from the optics and [BlendSettings.BASELINE_M] at [DEFAULT_DISTANCE_M]. Unknown optics (0) give [FALLBACK_SCALE]
     * and no offset.
     */
    fun defaultAlignment(phoneHfovDeg: Double, focalMm: Double, sensorWidthMm: Double, thermalBelow: Boolean): BlendAlignment {
        val scale = if (phoneHfovDeg > 0) defaultScale(phoneHfovDeg) else FALLBACK_SCALE
        if (focalMm <= 0 || sensorWidthMm <= 0) return BlendAlignment(scale)
        val (x, y) = parallaxAxis(0, thermalBelow)
        val shift = parallaxFromOptics(BlendSettings.BASELINE_M, focalMm, sensorWidthMm) / DEFAULT_DISTANCE_M
        return BlendAlignment(scale, x * shift, y * shift)
    }

    /**
     * Saved alignments live in the portrait frame (display rotation 0); both pictures turn with the screen, so the
     * offset turns too: one quarter turn maps (x, y) to (y, −x) (ROTATION_90: the phone's bottom edge is on the right).
     */
    fun forDisplay(a: BlendAlignment, quarterTurns: Int): BlendAlignment {
        var dx = a.dx; var dy = a.dy
        repeat(Math.floorMod(quarterTurns, 4)) {
            val t = dx; dx = dy; dy = 0.0 - t
        }
        return if (dx == a.dx && dy == a.dy) a else a.copy(dx = dx, dy = dy)
    }

    /** The inverse of [forDisplay]: an alignment made on a screen at [quarterTurns] back to the portrait frame. */
    fun fromDisplay(a: BlendAlignment, quarterTurns: Int): BlendAlignment = forDisplay(a, 4 - Math.floorMod(quarterTurns, 4))

    /**
     * The six affine numbers thermal → photo (normalised) in android.graphics.Matrix order:
     * [scaleX, skewX, transX, skewY, scaleY, transY]. [out] has size 6.
     */
    fun affine(a: BlendAlignment, out: DoubleArray) {
        val t = 0.5 - 0.5 * a.scale
        out[0] = a.scale; out[1] = 0.0; out[2] = t + a.dx
        out[3] = 0.0; out[4] = a.scale; out[5] = t + a.dy
    }

    /** Photo point (normalised) of thermal point ([x], [y]); [out] has size 2. */
    fun mapPoint(a: BlendAlignment, x: Double, y: Double, out: DoubleArray) {
        out[0] = 0.5 + a.scale * (x - 0.5) + a.dx
        out[1] = 0.5 + a.scale * (y - 0.5) + a.dy
    }

    /**
     * The 3x3 matrix (android.graphics.Matrix.setValues order) that draws a photo of [photoW] x [photoH] pixels, in its
     * sensor orientation and turned [rotationDeg] clockwise to upright, so that each photo point lands on the thermal
     * point that [affine] (thermal → photo, normalised; from [affine]) maps to it. The thermal picture fills the screen
     * rectangle ([fitLeft], [fitTop], [fitW], [fitH]). [out] has size 9.
     */
    fun photoToScreen(
        affine: DoubleArray, photoW: Int, photoH: Int, rotationDeg: Int,
        fitLeft: Float, fitTop: Float, fitW: Float, fitH: Float, out: FloatArray,
    ) {
        // sensor pixel (x, y) -> upright pixel (ux, uy) = (a·x + b·y + c, d·x + e·y + f)
        val r = Math.floorMod(rotationDeg / 90, 4)
        val upW = if (r % 2 == 0) photoW else photoH
        val upH = if (r % 2 == 0) photoH else photoW
        val a: Double; val b: Double; val c: Double; val d: Double; val e: Double; val f: Double
        when (r) {
            0 -> { a = 1.0; b = 0.0; c = 0.0; d = 0.0; e = 1.0; f = 0.0 }
            1 -> { a = 0.0; b = -1.0; c = photoH.toDouble(); d = 1.0; e = 0.0; f = 0.0 }
            2 -> { a = -1.0; b = 0.0; c = photoW.toDouble(); d = 0.0; e = -1.0; f = photoH.toDouble() }
            else -> { a = 0.0; b = 1.0; c = 0.0; d = -1.0; e = 0.0; f = photoW.toDouble() }
        }
        // upright pixel -> photo normalised p -> thermal normalised t = (p − trans) / scale -> screen
        val s = affine[0]
        val kx = fitW / (upW * s); val ky = fitH / (upH * s)
        val ox = fitLeft - fitW * affine[2] / s; val oy = fitTop - fitH * affine[5] / s
        out[0] = (kx * a).toFloat(); out[1] = (kx * b).toFloat(); out[2] = (kx * c + ox).toFloat()
        out[3] = (ky * d).toFloat(); out[4] = (ky * e).toFloat(); out[5] = (ky * f + oy).toFloat()
        out[6] = 0f; out[7] = 0f; out[8] = 1f
    }
}
