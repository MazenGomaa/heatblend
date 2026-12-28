package io.github.mazengomaa.heatblend.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import io.github.mazengomaa.heatblend.blend.BlendGeometry
import io.github.mazengomaa.heatblend.blend.BlendMode
import io.github.mazengomaa.heatblend.core.BlendAlignment
import io.github.mazengomaa.heatblend.core.FitRect

/**
 * How the phone picture is laid with the thermal one, for one screen rotation: [alignment] already turned to the screen
 * ([BlendGeometry.forDisplay]); [rotationDeg] turns the phone picture (sensor orientation) upright. Immutable; made
 * when the settings, the rotation or the phone camera change, never per frame.
 */
class BlendView(
    val mode: BlendMode,
    val opacity: Double,
    val alignment: BlendAlignment,
    val rotationDeg: Int,
    val pipCorner: Int,
    /**
     * "Flip left-right": the photo, laid by the unmirrored [alignment], is mirrored with the thermal picture. ("Turn 180° in
     * the camera" is no mirror image: the photo stays as it is.)
     */
    val mirrored: Boolean = false,
)

/**
 * Draws the phone picture for Blend: under the thermal picture through the alignment (Mix, Photo), or as a corner inset
 * (PiP). The thermal picture itself is drawn by [OverlayPainter] (Mix: with [thermalAlpha]). Paints, matrix and
 * arrays are reused: nothing is allocated per frame.
 */
class BlendPainter(private val density: Float) {
    private val photoPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * density; color = 0xFFFFFFFF.toInt() }
    private val shade = Paint().apply { color = 0xFF000000.toInt() }
    private val matrix = Matrix()
    private val values = FloatArray(9)
    private val affine = DoubleArray(6)
    private val inset = FloatArray(4)
    private val rect = RectF()

    /** Thermal picture alpha (0..255) over the photo in Mix. */
    fun thermalAlpha(v: BlendView): Int = (v.opacity.coerceIn(0.0, 1.0) * 255).toInt()

    /** The photo under the thermal picture, clipped to the picture rectangle [fit]; black where the photo does not reach. */
    fun drawUnder(c: Canvas, fit: FitRect, photo: Bitmap, v: BlendView) {
        BlendGeometry.affine(v.alignment, affine)
        BlendGeometry.photoToScreen(affine, photo.width, photo.height, v.rotationDeg, fit.left, fit.top, fit.width, fit.height, values)
        matrix.setValues(values)
        if (v.mirrored) matrix.postScale(-1f, 1f, fit.left + fit.width / 2, 0f)
        c.save()
        c.clipRect(fit.left, fit.top, fit.left + fit.width, fit.top + fit.height)
        c.drawRect(fit.left, fit.top, fit.left + fit.width, fit.top + fit.height, shade)
        c.drawBitmap(photo, matrix, photoPaint)
        c.restore()
    }

    /** PiP: the whole photo, upright, in corner [BlendView.pipCorner] of [fit], with a thin white frame. */
    fun drawInset(c: Canvas, fit: FitRect, photo: Bitmap, v: BlendView) {
        insetRect(fit, photo, v, inset)
        val upW = if (v.rotationDeg % 180 == 0) photo.width else photo.height
        val k = inset[2] / upW
        // sensor picture -> upright (turn about the origin, then shift into the positive quadrant) -> inset rectangle
        matrix.setRotate(v.rotationDeg.toFloat())
        when (Math.floorMod(v.rotationDeg / 90, 4)) {
            1 -> matrix.postTranslate(photo.height.toFloat(), 0f)
            2 -> matrix.postTranslate(photo.width.toFloat(), photo.height.toFloat())
            3 -> matrix.postTranslate(0f, photo.width.toFloat())
        }
        matrix.postScale(k, k)
        matrix.postTranslate(inset[0], inset[1])
        if (v.mirrored) matrix.postScale(-1f, 1f, inset[0] + inset[2] / 2, 0f)
        c.drawBitmap(photo, matrix, photoPaint)
        rect.set(inset[0], inset[1], inset[0] + inset[2], inset[1] + inset[3])
        c.drawRect(rect, border)
    }

    /** The PiP inset's left, top, width, height in [out]: a third of the picture width, 8 dp in from the corner. */
    fun insetRect(fit: FitRect, photo: Bitmap, v: BlendView, out: FloatArray) {
        val upW = if (v.rotationDeg % 180 == 0) photo.width else photo.height
        val upH = if (v.rotationDeg % 180 == 0) photo.height else photo.width
        val w = fit.width * INSET_FRACTION
        val h = w * upH / upW
        val m = 8f * density
        val corner = Math.floorMod(v.pipCorner, 4)
        out[0] = if (corner == 0 || corner == 3) fit.left + m else fit.left + fit.width - m - w
        out[1] = if (corner == 0 || corner == 1) fit.top + m else fit.top + fit.height - m - h
        out[2] = w
        out[3] = h
    }

    private companion object {
        const val INSET_FRACTION = 0.34f
    }
}
