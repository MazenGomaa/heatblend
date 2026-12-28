package io.github.mazengomaa.heatblend.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import io.github.mazengomaa.heatblend.core.FitRect
import io.github.mazengomaa.heatblend.core.FocusScore
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.MeasureTool
import io.github.mazengomaa.heatblend.core.REC_DOT
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.core.clampLabelInto
import io.github.mazengomaa.heatblend.core.displayHeight
import io.github.mazengomaa.heatblend.core.displayWidth
import io.github.mazengomaa.heatblend.core.fitRect
import io.github.mazengomaa.heatblend.core.markerLabelInto
import io.github.mazengomaa.heatblend.core.toDisplay
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.live.Readings
import io.github.mazengomaa.heatblend.live.ToolRow
import io.github.mazengomaa.heatblend.core.zoomRect

internal const val HOT = 0xFFFF453A.toInt()
internal const val COLD = 0xFF40A8FF.toInt()
internal const val CENTRE = 0xFFFFFFFF.toInt()
internal const val TOOL = 0xFFFFFFFF.toInt()
internal const val RECORDING = 0xFFFF3B30.toInt()
/** The dark box behind every label: 88 % black, so even red text reads 4.8:1 over white (G4; 63 % gave 1.9:1). */
internal const val LABEL_BG = 0xE0000000.toInt()
private const val MAX_PLACED = 5 // hot, cold, centre, rise, fall

/** The row of tool [id] in [r], or null (readings from before the tool existed). No allocation. */
private fun rowOf(r: Readings?, id: Int): ToolRow? {
    val rows = r?.toolRows ?: return null
    for (i in rows.indices) if (rows[i].id == id) return rows[i]
    return null
}

/**
 * Native-canvas drawing of the picture and its overlays (markers, tools, rubber band), with reused objects. Shared by the
 * live view ([io.github.mazengomaa.heatblend.ui.ThermalImage], [density] = the screen's) and the capture composer (a density
 * proportional to the output size), so a photo looks like the screen. Not thread safe: one instance per drawing thread.
 */
class OverlayPainter(private val density: Float) {
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG) // bilinear: smoother than blocky 256 x 192 pixels
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3.5f * density; color = 0xC0000000.toInt()
    }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.6f * density }
    private val labelBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = LABEL_BG }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f * density; color = CENTRE }
    private val placeholderBg = Paint().apply { color = 0xFF16181C.toInt() }
    private val textAscent = -text.fontMetrics.ascent
    private val textHeight = text.fontMetrics.let { it.descent - it.ascent }
    private val pad = 3f * density
    private val arm = 9f * density
    private val gap = 3f * density
    private val matrix = Matrix()
    private val values = FloatArray(9)
    private val px = IntArray(2)
    private val labelAt = FloatArray(2)
    private val pa = FloatArray(2)
    private val pb = FloatArray(2)
    private val toolOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 4f * density; color = 0xC0000000.toInt()
    }
    private val toolStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.8f * density; color = TOOL
    }
    private val dotFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dotOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0xC0000000.toInt() }
    private val spotRadius = 7f * density
    private val dotRadius = 3f * density

    private var lastW = -1f
    private var lastH = -1f
    private var lastO: Orientation? = null
    private var lastZoom = 1f
    private var lastCx = 0.5f
    private var lastCy = 0.5f
    private var seen = FitRect(0f, 0f, 0f, 0f) // the letterbox: labels stay on it

    /** Where the whole picture lies: the letterbox, or larger while zoomed (the caller clips to the letterbox). */
    var fit = FitRect(0f, 0f, 0f, 0f)
        private set
    private var scale = 1f

    /**
     * Returns the letterbox rectangle; it and the matrix are recomputed only when the view size, the orientation or the
     * zoom ([zoom] times larger around the picture's point [cx], [cy]; live view only) changes.
     */
    fun layout(w: Float, h: Float, o: Orientation, zoom: Float = 1f, cx: Float = 0.5f, cy: Float = 0.5f): FitRect {
        if (w == lastW && h == lastH && o == lastO && zoom == lastZoom && cx == lastCx && cy == lastCy) return seen
        lastW = w; lastH = h; lastO = o; lastZoom = zoom; lastCx = cx; lastCy = cy
        seen = fitRect(w, h, o.displayWidth(), o.displayHeight())
        fit = zoomRect(seen, zoom, cx, cy)
        scale = fit.width / o.displayWidth()
        val m = sensorToView(o, fit)
        values[0] = m[0]; values[1] = m[1]; values[2] = m[2]
        values[3] = m[3]; values[4] = m[4]; values[5] = m[5]
        values[6] = 0f; values[7] = 0f; values[8] = 1f
        matrix.setValues(values)
        return seen
    }

    /** The picture [b]: sensor size, or (Smooth picture) a whole multiple of it, scaled down onto the sensor matrix. */
    fun drawPicture(c: Canvas, b: Bitmap) = c.drawBitmap(b, matrixFor(b), bitmapPaint)

    /** [drawPicture] at [alpha] (0..255), for the thermal picture over the phone photo in Blend Mix. */
    fun drawPicture(c: Canvas, b: Bitmap, alpha: Int) {
        bitmapPaint.alpha = alpha
        c.drawBitmap(b, matrixFor(b), bitmapPaint)
        bitmapPaint.alpha = 255
    }

    private val scaledMatrix = Matrix()

    private fun matrixFor(b: Bitmap): Matrix {
        if (b.width == W) return matrix
        scaledMatrix.set(matrix)
        val k = W.toFloat() / b.width
        scaledMatrix.preScale(k, k)
        return scaledMatrix
    }

    fun drawPlaceholder(c: Canvas, fit: FitRect, message: String) {
        c.drawRect(fit.left, fit.top, fit.left + fit.width, fit.top + fit.height, placeholderBg)
        val w = text.measureText(message)
        c.drawText(message, fit.left + (fit.width - w) / 2f, fit.top + fit.height / 2f, text)
    }

    /**
     * Crosshair on sensor pixel ([x], [y]) mapped through [Orientation.toDisplay]; label beside it, on the side with
     * room ([markerLabelInto]), kept on the image. Nothing when the pixel is outside the zoomed view.
     */
    fun drawMarker(c: Canvas, o: Orientation, x: Int, y: Int, label: String, color: Int) {
        o.toDisplay(x, y, px)
        val cx = fit.left + (px[0] + 0.5f) * scale
        val cy = fit.top + (px[1] + 0.5f) * scale
        if (!isSeen(cx, cy, cx, cy)) return
        stroke.color = color
        cross(c, cx, cy, outline) // dark outline keeps the marker visible on any colour
        cross(c, cx, cy, stroke)
        val w = text.measureText(label) + 2 * pad
        val h = textHeight + 2 * pad
        markerLabelInto(cx, cy, arm, w, h, seen, labelAt, placed, placedCount)
        drawLabel(c, labelAt[0], labelAt[1], label, color)
        if (placedCount < MAX_PLACED) { // the drawn box, for the next marker to keep off
            val j = placedCount * 4
            placed[j] = labelAt[0]; placed[j + 1] = labelAt[1]; placed[j + 2] = labelAt[0] + w; placed[j + 3] = labelAt[1] + h
            placedCount++
        }
    }

    // Marker labels drawn so far in this [drawOverlays] (left, top, right, bottom), so the next one avoids them (G1).
    private val placed = FloatArray(MAX_PLACED * 4)
    private var placedCount = 0

    /** Some of the rectangle is on the visible part of the picture. */
    private fun isSeen(l: Float, t: Float, r: Float, b: Float) =
        r >= seen.left && l <= seen.left + seen.width && b >= seen.top && t <= seen.top + seen.height

    /** Centre of sensor pixel ([x], [y]) in view coordinates, into [out]. */
    private fun centre(o: Orientation, x: Int, y: Int, out: FloatArray) {
        o.toDisplay(x.coerceIn(0, W - 1), y.coerceIn(0, H - 1), px)
        out[0] = fit.left + (px[0] + 0.5f) * scale
        out[1] = fit.top + (px[1] + 0.5f) * scale
    }

    /**
     * [shape]'s outline (outline paint, then the white stroke). Leaves the label anchor (top-right) in [labelAt]. False:
     * all of it is outside the zoomed view, so it needs no label.
     */
    fun drawShape(c: Canvas, o: Orientation, shape: Shape): Boolean {
        var on = false
        for (pass in 0..1) {
            val p = if (pass == 0) toolOutline else toolStroke
            when (shape) {
                is Shape.Spot -> {
                    centre(o, shape.x, shape.y, pa)
                    val rr = maxOf(spotRadius, 1.5f * scale) // never smaller than the 3 x 3 pixels it averages
                    c.drawCircle(pa[0], pa[1], rr, p)
                    c.drawPoint(pa[0], pa[1], p)
                    on = isSeen(pa[0] - rr, pa[1] - rr, pa[0] + rr, pa[1] + rr)
                    labelAt[0] = pa[0] + rr + gap; labelAt[1] = pa[1] - textHeight / 2f - pad
                }
                is Shape.Line -> {
                    centre(o, shape.x0, shape.y0, pa); centre(o, shape.x1, shape.y1, pb)
                    c.drawLine(pa[0], pa[1], pb[0], pb[1], p)
                    on = isSeen(minOf(pa[0], pb[0]), minOf(pa[1], pb[1]), maxOf(pa[0], pb[0]), maxOf(pa[1], pb[1]))
                    labelAt[0] = pb[0] + gap; labelAt[1] = pb[1] + gap
                }
                is Shape.Box -> {
                    centre(o, shape.x0, shape.y0, pa); centre(o, shape.x1, shape.y1, pb)
                    val h = scale / 2f // outer edges of the corner pixels
                    val l = minOf(pa[0], pb[0]) - h; val r = maxOf(pa[0], pb[0]) + h
                    val t = minOf(pa[1], pb[1]) - h; val b = maxOf(pa[1], pb[1]) + h
                    c.drawRect(l, t, r, b, p)
                    on = isSeen(l, t, r, b)
                    labelAt[0] = r + gap; labelAt[1] = t
                }
                is Shape.Circle -> {
                    centre(o, shape.cx, shape.cy, pa)
                    val rr = (maxOf(shape.r, 0) + 0.5f) * scale
                    c.save() // it may hang over the picture's edge
                    c.clipRect(fit.left, fit.top, fit.left + fit.width, fit.top + fit.height)
                    c.drawCircle(pa[0], pa[1], rr, p)
                    c.restore()
                    on = isSeen(pa[0] - rr, pa[1] - rr, pa[0] + rr, pa[1] + rr)
                    labelAt[0] = pa[0] + rr * 0.72f + gap; labelAt[1] = pa[1] - rr * 0.72f - textHeight
                }
            }
        }
        return on
    }

    /** One user tool: outline, hottest / coldest dots for a line or area, then its compact label ("S1 23.4"). */
    fun drawTool(c: Canvas, o: Orientation, t: MeasureTool, r: Readings?) {
        if (!drawShape(c, o, t.shape)) return
        val lx = labelAt[0]
        val ly = labelAt[1]
        val row = rowOf(r, t.id)
        if (row == null) {
            drawLabel(c, lx, ly, t.label, TOOL)
            return
        }
        if (row.area) {
            dot(c, o, row.minX, row.minY, COLD)
            dot(c, o, row.maxX, row.maxY, HOT)
        }
        drawLabel(c, lx, ly, row.short, TOOL)
    }

    private fun dot(c: Canvas, o: Orientation, x: Int, y: Int, color: Int) {
        centre(o, x, y, pa)
        c.drawCircle(pa[0], pa[1], dotRadius + 1.2f * density, dotOutline)
        dotFill.color = color
        c.drawCircle(pa[0], pa[1], dotRadius, dotFill)
    }

    private fun cross(c: Canvas, cx: Float, cy: Float, p: Paint) {
        c.drawLine(cx - arm, cy, cx - gap, cy, p)
        c.drawLine(cx + gap, cy, cx + arm, cy, p)
        c.drawLine(cx, cy - arm, cx, cy - gap, p)
        c.drawLine(cx, cy + gap, cx, cy + arm, p)
    }

    /**
     * Tools, the rubber band [preview] and the hot / cold / centre markers that [settings] enables, in the order the
     * live view has always drawn them (markers on top); in difference mode the largest rise and fall ("▲+2.3", "▼−1.1"). The picture and the status line are drawn by the caller.
     */
    fun drawOverlays(
        c: Canvas, o: Orientation, r: Readings?, settings: LiveSettings, tools: List<MeasureTool>, preview: Shape? = null,
    ) {
        for (i in tools.indices) drawTool(c, o, tools[i], r)
        if (preview != null) drawShape(c, o, preview)
        placedCount = 0
        if (r != null) {
            if (settings.showCold) drawMarker(c, o, r.coldX, r.coldY, r.coldText, COLD)
            if (settings.showHot) drawMarker(c, o, r.hotX, r.hotY, r.hotText, HOT)
            if (settings.showCentre) drawMarker(c, o, W / 2, H / 2, r.centreText, CENTRE)
            val d = r.diff
            if (d != null) { // difference mode: the largest fall and rise since the reference
                if (d.fallText != null) drawMarker(c, o, d.fallX, d.fallY, d.fallText, COLD)
                if (d.riseText != null) drawMarker(c, o, d.riseX, d.riseY, d.riseText, HOT)
            }
        }
    }

    private val focusOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2.5f * density; color = 0xA0000000.toInt()
        pathEffect = DashPathEffect(floatArrayOf(6f * density, 4f * density), 0f)
    }
    private val focusStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1f * density; color = TOOL
        pathEffect = DashPathEffect(floatArrayOf(6f * density, 4f * density), 0f)
    }

    /**
     * The focus aid's scored area ([FocusScore]'s middle third), a thin dashed box mapped through [o] like the tools.
     * Live view only: photos and videos never show it.
     */
    fun drawFocusArea(c: Canvas, o: Orientation) {
        centre(o, FocusScore.AREA_X0, FocusScore.AREA_Y0, pa)
        centre(o, FocusScore.AREA_X0 + FocusScore.AREA_W - 1, FocusScore.AREA_Y0 + FocusScore.AREA_H - 1, pb)
        val h = scale / 2f // outer edges of the corner pixels
        val l = minOf(pa[0], pb[0]) - h; val r = maxOf(pa[0], pb[0]) + h
        val t = minOf(pa[1], pb[1]) - h; val b = maxOf(pa[1], pb[1]) + h
        c.drawRect(l, t, r, b, focusOutline)
        c.drawRect(l, t, r, b, focusStroke)
    }

    private val focusEdgePoints = FloatArray(2 * FocusScore.AREA_W * FocusScore.AREA_H)
    private val focusEdgePaint = Paint().apply { strokeCap = Paint.Cap.SQUARE; color = 0xFF00FF5A.toInt() }

    /** The focus aid's sharp [edges] (sensor indices), one green sensor pixel each. Live view only, like the box. */
    fun drawFocusEdges(c: Canvas, o: Orientation, edges: IntArray) {
        var n = 0
        for (i in edges) {
            centre(o, i % W, i / W, pa)
            focusEdgePoints[n++] = pa[0]; focusEdgePoints[n++] = pa[1]
        }
        focusEdgePaint.strokeWidth = scale
        c.drawPoints(focusEdgePoints, 0, n, focusEdgePaint)
    }

    /** The status line, top left; a leading [REC_DOT] (recording) is drawn red. */
    fun drawStatus(c: Canvas, status: String) =
        drawLabel(c, seen.left + pad * 2, seen.top + pad * 2, status, CENTRE, redFirst = status.startsWith(REC_DOT))

    private fun drawLabel(c: Canvas, x: Float, y: Float, label: String, color: Int, redFirst: Boolean = false) {
        val w = text.measureText(label) + 2 * pad
        val h = textHeight + 2 * pad
        clampLabelInto(x, y, w, h, seen, labelAt)
        val lx = labelAt[0]
        val ly = labelAt[1]
        c.drawRoundRect(lx, ly, lx + w, ly + h, pad, pad, labelBg)
        val base = ly + pad + textAscent
        if (redFirst) {
            text.color = RECORDING
            c.drawText(label, 0, 1, lx + pad, base, text)
            text.color = color
            c.drawText(label, 1, label.length, lx + pad + text.measureText(label, 0, 1), base, text)
        } else {
            text.color = color
            c.drawText(label, lx + pad, base, text)
        }
        text.color = CENTRE
    }
}
