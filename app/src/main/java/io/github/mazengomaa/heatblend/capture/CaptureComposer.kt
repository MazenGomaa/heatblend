package io.github.mazengomaa.heatblend.capture

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import io.github.mazengomaa.heatblend.core.MeasureTool
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.PaletteId
import io.github.mazengomaa.heatblend.core.displayHeight
import io.github.mazengomaa.heatblend.core.displayWidth
import io.github.mazengomaa.heatblend.core.DIFF_LUT
import io.github.mazengomaa.heatblend.core.lut
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.live.Readings
import io.github.mazengomaa.heatblend.blend.BlendMode
import io.github.mazengomaa.heatblend.render.BlendPainter
import io.github.mazengomaa.heatblend.render.BlendView
import io.github.mazengomaa.heatblend.render.OverlayPainter
import kotlin.math.roundToInt

/**
 * What the footer under a capture says. All texts are already formatted in the user's unit; [calText] is null when no
 * calibration is applied; [rangeLabel] is the gain range ("Normal" / "High").
 */
data class FooterInfo(
    val palette: PaletteId,
    val loText: String,
    val hiText: String,
    val timeText: String,
    val emissivityText: String,
    val calText: String?,
    val rangeLabel: String,
    /** Difference mode: the bar is blue-white-red and the range ends are −range / +range. */
    val difference: Boolean = false,
)

/**
 * Draws the saved photo / video frame: the whole thermal picture (display-oriented, [pxPerSensorPixel] output pixels per
 * sensor pixel, never cropped) with the same overlays as the live view (via [OverlayPainter]), and a footer below it with
 * the palette bar, its range ends, the time, emissivity, calibration badge and gain range. The status line is not drawn.
 *
 * Text and strokes scale with the output width (density = width / 360) so labels look as they do on the phone.
 * Blend ([blend] and [photo] given): drawn as on screen by [BlendPainter] (Mix: photo under, picture at the opacity;
 * Photo: the photo only; PiP: the photo as a corner inset). Markers and tools always come from the thermal frame.
 * Not thread safe.
 */
class CaptureComposer(private val pxPerSensorPixel: Int = 4) {
    private var painter: OverlayPainter? = null
    private var blendPainter: BlendPainter? = null
    private var painterDensity = 0f
    private val bg = Paint().apply { color = FOOTER_BG }
    private val barPaint = Paint() // no filtering: the bar's end pixels stay the palette's ends
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = FOOTER_TEXT }
    private var textAscent = 0f
    private var textDescent = 0f
    private var strip: Bitmap? = null // the palette bar, one pixel high; rebuilt only when palette or width changes
    private var stripPalette: PaletteId? = null
    private var stripDiff = false
    private val stripSrc = Rect()
    private val stripDst = Rect()

    /** Width of the picture area in output pixels. */
    fun pictureWidth(o: Orientation): Int = o.displayWidth() * pxPerSensorPixel

    /** Height of the picture area in output pixels. */
    fun pictureHeight(o: Orientation): Int = o.displayHeight() * pxPerSensorPixel

    private fun footerHeight(o: Orientation): Int {
        val raw = (pictureWidth(o) * FOOTER_RATIO).roundToInt()
        return if ((pictureHeight(o) + raw) % 2 == 0) raw else raw + 1 // even total: video encoders need it
    }

    /** Output size of a video frame / photo: (width, height), both even. */
    fun videoSize(o: Orientation): Pair<Int, Int> = pictureWidth(o) to pictureHeight(o) + footerHeight(o)

    /** A new bitmap of [videoSize] with [picture] (sensor orientation, as the live view's bitmap) and the overlays. For photos. */
    fun compose(
        picture: Bitmap, orientation: Orientation, readings: Readings?, settings: LiveSettings,
        tools: List<MeasureTool>, footer: FooterInfo, blend: BlendView? = null, photo: Bitmap? = null,
    ): Bitmap {
        val (w, h) = videoSize(orientation)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        composeInto(Canvas(out), picture, orientation, readings, settings, tools, footer, blend, photo)
        return out
    }

    /** [compose] onto [canvas] (top-left at 0,0, size [videoSize]) without allocating a bitmap. For video frames. */
    fun composeInto(
        canvas: Canvas, picture: Bitmap, orientation: Orientation, readings: Readings?, settings: LiveSettings,
        tools: List<MeasureTool>, footer: FooterInfo, blend: BlendView? = null, photo: Bitmap? = null,
    ) {
        val pw = pictureWidth(orientation)
        val ph = pictureHeight(orientation)
        val h = ph + footerHeight(orientation) // no Pair: this runs per video frame
        val density = pw / 360f
        val p = painterFor(density)
        canvas.save()
        canvas.clipRect(0, 0, pw, ph)
        val fit = p.layout(pw.toFloat(), ph.toFloat(), orientation)
        val bp = if (blend != null && photo != null) blendPainterFor(density) else null
        when {
            bp == null || blend == null || photo == null || blend.mode == BlendMode.PiP -> p.drawPicture(canvas, picture)
            blend.mode == BlendMode.Mix -> {
                bp.drawUnder(canvas, fit, photo, blend)
                p.drawPicture(canvas, picture, bp.thermalAlpha(blend))
            }
            else -> bp.drawUnder(canvas, fit, photo, blend)
        }
        p.drawOverlays(canvas, orientation, readings, settings, tools)
        if (bp != null && blend != null && photo != null && blend.mode == BlendMode.PiP) bp.drawInset(canvas, fit, photo, blend)
        canvas.restore()
        drawFooter(canvas, footer, density, ph, pw, h)
    }

    private fun blendPainterFor(density: Float): BlendPainter {
        val cur = blendPainter
        if (cur != null && painterDensity == density) return cur
        return BlendPainter(density).also { blendPainter = it }
    }

    private fun painterFor(density: Float): OverlayPainter {
        val cur = painter
        if (cur != null && painterDensity == density) return cur
        text.textSize = 11f * density // footer text metrics change only with the density
        val fm = text.fontMetrics
        textAscent = -fm.ascent
        textDescent = fm.descent
        blendPainter = null // made again at the new density
        return OverlayPainter(density).also { painter = it; painterDensity = density }
    }

    /** Footer layout in units of [d] (density): bar 6 high, then a range line, then an info line; fits 43 d. */
    private fun drawFooter(c: Canvas, f: FooterInfo, d: Float, top: Int, w: Int, h: Int) {
        c.drawRect(0f, top.toFloat(), w.toFloat(), h.toFloat(), bg)
        val x0 = (8 * d).roundToInt()
        val x1 = w - x0
        val barTop = top + (5 * d).roundToInt()
        val barBottom = barTop + (6 * d).roundToInt()
        val n = x1 - x0
        val st = stripFor(f.palette, f.difference, n)
        stripSrc.set(0, 0, n, 1)
        stripDst.set(x0, barTop, x1, barBottom)
        c.drawBitmap(st, stripSrc, stripDst, barPaint)
        val line1 = barBottom + 3 * d + textAscent
        text.textAlign = Paint.Align.LEFT
        c.drawText(f.loText, x0.toFloat(), line1, text)
        text.textAlign = Paint.Align.RIGHT
        c.drawText(f.hiText, x1.toFloat(), line1, text)
        text.textAlign = Paint.Align.CENTER
        c.drawText(f.rangeLabel, w / 2f, line1, text)
        val line2 = line1 + textDescent + 3 * d + textAscent
        text.textAlign = Paint.Align.LEFT
        c.drawText(f.timeText, x0.toFloat(), line2, text)
        text.textAlign = Paint.Align.CENTER
        c.drawText(f.emissivityText, w / 2f, line2, text)
        if (f.calText != null) {
            text.textAlign = Paint.Align.RIGHT
            c.drawText(f.calText, x1.toFloat(), line2, text)
        }
    }

    /** The [palette] (or difference mode's colours) as an [n] x 1 bitmap (column i = lut[i * 255 / (n - 1)]), cached. */
    private fun stripFor(palette: PaletteId, difference: Boolean, n: Int): Bitmap {
        val cur = strip
        if (cur != null && stripPalette == palette && stripDiff == difference && cur.width == n) return cur
        val l = if (difference) DIFF_LUT else lut(palette)
        val px = IntArray(n) { l[it * 255 / (n - 1)] }
        val b = Bitmap.createBitmap(n, 1, Bitmap.Config.ARGB_8888)
        b.setPixels(px, 0, n, 0, 0, n, 1)
        strip = b; stripPalette = palette; stripDiff = difference
        return b
    }

    private companion object {
        const val FOOTER_RATIO = 0.12f
        const val FOOTER_BG = 0xFF101215.toInt()
        const val FOOTER_TEXT = 0xFFFFFFFF.toInt()
    }
}
