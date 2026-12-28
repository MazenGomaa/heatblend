package io.github.mazengomaa.heatblend.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import io.github.mazengomaa.heatblend.core.FitRect
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.MAX_TOOLS
import io.github.mazengomaa.heatblend.core.MeasureTool
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.core.displayHeight
import io.github.mazengomaa.heatblend.core.displayWidth
import io.github.mazengomaa.heatblend.core.fitRect
import io.github.mazengomaa.heatblend.core.hitTool
import io.github.mazengomaa.heatblend.core.toDisplay
import io.github.mazengomaa.heatblend.core.toSensor
import io.github.mazengomaa.heatblend.core.zoomRect
import io.github.mazengomaa.heatblend.live.DrawKind
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * View point to sensor pixel coordinates (pixel centres are integers, as in [toSensor] and [hitTool]), or null when
 * the point is outside the letterboxed image [fit]. The inverse of drawing sensor pixel (x, y) at its display pixel's
 * centre `fit.left + (px + 0.5) * scale`.
 */
fun viewToSensor(x: Float, y: Float, fit: FitRect, o: Orientation): Pair<Float, Float>? {
    if (x < fit.left || x > fit.left + fit.width || y < fit.top || y > fit.top + fit.height) return null
    val out = FloatArray(2)
    viewToSensorInto(x, y, fit, o, out)
    return out[0] to out[1]
}

/** [viewToSensor] without the bounds check or allocation (a drag may leave the image). [out] has size 2. */
fun viewToSensorInto(x: Float, y: Float, fit: FitRect, o: Orientation, out: FloatArray) {
    val scale = fit.width / o.displayWidth()
    o.toSensor((x - fit.left) / scale - 0.5f, (y - fit.top) / scale - 0.5f, out)
}

/** A touch radius in view pixels as a hit tolerance in sensor pixels (at least one pixel). */
fun sensorTolerance(touchRadiusPx: Float, fit: FitRect, o: Orientation): Float =
    maxOf(1f, touchRadiusPx / (fit.width / o.displayWidth()))

private fun cx(x: Float) = x.coerceIn(0f, (W - 1).toFloat()).roundToInt()
private fun cy(y: Float) = y.coerceIn(0f, (H - 1).toFloat()).roundToInt()

/**
 * The shape a drag from sensor point (sx, sy) to (ex, ey) draws, both ends clipped to the image and rounded to
 * pixels. Box corners keep the drag order; a Circle is centred on the start; a Spot lands where the drag ended.
 */
fun dragShape(kind: DrawKind, sx: Float, sy: Float, ex: Float, ey: Float): Shape {
    val x0 = cx(sx); val y0 = cy(sy); val x1 = cx(ex); val y1 = cy(ey)
    return when (kind) {
        DrawKind.Spot -> Shape.Spot(x1, y1)
        DrawKind.Line -> Shape.Line(x0, y0, x1, y1)
        DrawKind.Box -> Shape.Box(x0, y0, x1, y1)
        DrawKind.Circle -> Shape.Circle(x0, y0, hypot((x1 - x0).toFloat(), (y1 - y0).toFloat()).roundToInt())
    }
}

private fun Shape.anchorX() = when (this) {
    is Shape.Spot -> x
    is Shape.Line -> x0
    is Shape.Box -> x0
    is Shape.Circle -> cx
}

private fun Shape.anchorY() = when (this) {
    is Shape.Spot -> y
    is Shape.Line -> y0
    is Shape.Box -> y0
    is Shape.Circle -> cy
}

/** The tool edits the picture's gestures make (CameraRuntime through LiveViewModel; a fake in tests). */
interface ToolEditor {
    val tools: List<MeasureTool>
    fun add(shape: Shape): Boolean
    fun move(id: Int, dx: Int, dy: Int)
    fun remove(id: Int)
}

/**
 * What a gesture on the picture does (view coordinates in, tool edits out). Tap on empty: add a Spot. Drag from
 * empty: rubber band ([onPreview]) of the current [kind], added on release. Drag on a tool: move it with the finger
 * (the tool's position follows the finger's total travel, so a stop at the image edge does not leave it behind).
 * Long-press on a tool: remove it ([onRemoved]). A new tool at [MAX_TOOLS] calls [onFull] instead. [tapFirst] sees
 * every tap (view coordinates) first and takes it by returning true (Blend PiP: a tap on the inset moves it). While not
 * [enabled] only [tapFirst] works: no touch adds, moves or removes a tool. Main thread only.
 */
class ImageGestureHandler(
    private val editor: ToolEditor,
    private val kind: () -> DrawKind,
    private val onPreview: (Shape?) -> Unit,
    private val onFull: () -> Unit,
    private val onRemoved: () -> Unit,
    private val tapFirst: (Float, Float) -> Boolean = { _, _ -> false },
    private val enabled: () -> Boolean = { true },
) {
    private var fit = FitRect(0f, 0f, 0f, 0f)
    private var seen = fit
    private var o = Orientation.DEFAULT
    private var tolerance = 1f
    private val p = FloatArray(2)

    private var mode = IDLE
    private var startX = 0f // sensor coordinates of the drag start
    private var startY = 0f
    private var moveId = 0
    private var anchorX = 0 // the moved tool's anchor at the drag start
    private var anchorY = 0
    private var bandKind = DrawKind.Spot
    private var band: Shape? = null

    /**
     * Where the whole picture lies, its orientation and hit tolerance (sensor pixels); [seen]: the visible part of it
     * while zoomed. Cheap; call before each gesture.
     */
    fun setLayout(fit: FitRect, o: Orientation, tolerance: Float, seen: FitRect = fit) {
        this.fit = fit; this.o = o; this.tolerance = tolerance; this.seen = seen
    }

    private fun inside(x: Float, y: Float) =
        seen.width > 0f && x >= seen.left && x <= seen.left + seen.width && y >= seen.top && y <= seen.top + seen.height

    private fun sensor(x: Float, y: Float) = viewToSensorInto(x, y, fit, o, p)

    fun onTap(x: Float, y: Float) {
        if (tapFirst(x, y)) return
        if (!enabled() || !inside(x, y)) return
        sensor(x, y)
        if (hitTool(editor.tools, p[0], p[1], tolerance) != null) return
        if (!editor.add(Shape.Spot(cx(p[0]), cy(p[1])))) onFull()
    }

    fun onLongPress(x: Float, y: Float) {
        if (!enabled() || !inside(x, y)) return
        sensor(x, y)
        val t = hitTool(editor.tools, p[0], p[1], tolerance) ?: return
        editor.remove(t.id)
        onRemoved()
    }

    fun onDragStart(x: Float, y: Float) {
        mode = IDLE
        if (!enabled() || !inside(x, y)) return
        sensor(x, y)
        startX = p[0]; startY = p[1]
        val t = hitTool(editor.tools, p[0], p[1], tolerance)
        if (t != null) {
            mode = MOVE
            moveId = t.id
            anchorX = t.shape.anchorX(); anchorY = t.shape.anchorY()
            return
        }
        if (editor.tools.size >= MAX_TOOLS) {
            onFull()
            return
        }
        mode = BAND
        bandKind = kind()
        band = null
    }

    fun onDrag(x: Float, y: Float) {
        if (mode == IDLE) return
        sensor(x, y)
        if (mode == MOVE) {
            val t = editor.tools.firstOrNull { it.id == moveId }
            if (t == null) { mode = IDLE; return }
            val tx = anchorX + (p[0] - startX).roundToInt()
            val ty = anchorY + (p[1] - startY).roundToInt()
            val dx = tx - t.shape.anchorX()
            val dy = ty - t.shape.anchorY()
            if (dx != 0 || dy != 0) editor.move(moveId, dx, dy)
            return
        }
        val s = dragShape(bandKind, startX, startY, p[0], p[1])
        if (s != band) { band = s; onPreview(s) }
    }

    fun onDragEnd() {
        val s = band
        val wasBand = mode == BAND
        reset()
        if (wasBand && s != null && !editor.add(s)) onFull()
    }

    fun onDragCancel() = reset()

    private fun reset() {
        if (band != null) onPreview(null)
        band = null
        mode = IDLE
    }

    private companion object {
        const val IDLE = 0
        const val MOVE = 1
        const val BAND = 2
    }
}

/**
 * Feeds the picture's touches to [handler]: tap, long-press (no movement past touch slop within the long-press
 * timeout), or drag (from the down position, so a tool is hit where the finger landed). The layout is taken from
 * this element's size, the same size the picture's Canvas letterboxes into, and [zoom].
 */
fun Modifier.imageGestures(
    handler: ImageGestureHandler, orientation: Orientation, touchRadiusPx: Float, zoom: PictureZoom? = null,
): Modifier =
    pointerInput(handler, orientation, touchRadiusPx, zoom) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val seen = fitRect(size.width.toFloat(), size.height.toFloat(), orientation.displayWidth(), orientation.displayHeight())
            val fit = if (zoom == null) seen else zoomRect(seen, zoom.scale, zoom.cx, zoom.cy)
            handler.setLayout(fit, orientation, sensorTolerance(touchRadiusPx, fit, orientation), seen)
            val start = down.position
            var ended = false // the finger went up (or the gesture was taken) before slop or timeout
            val slop = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                awaitTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }.also { if (it == null) ended = true }
            }
            when {
                slop != null -> {
                    try {
                        handler.onDragStart(start.x, start.y)
                        handler.onDrag(slop.position.x, slop.position.y)
                        val done = drag(slop.id) { c ->
                            handler.onDrag(c.position.x, c.position.y)
                            c.consume()
                        }
                        if (done) handler.onDragEnd()
                    } finally {
                        handler.onDragCancel() // also when the picture turns or goes mid-drag; nothing left after onDragEnd
                    }
                }
                ended -> {
                    val up = currentEvent.changes.firstOrNull { it.id == down.id }
                    if (up != null && !up.pressed && !up.isConsumed) {
                        up.consume()
                        handler.onTap(start.x, start.y)
                    }
                }
                else -> { // held still: long-press, then swallow the rest of the gesture
                    handler.onLongPress(start.x, start.y)
                    do {
                        val e = awaitPointerEvent()
                        e.changes.forEach { it.consume() }
                    } while (e.changes.any { it.pressed })
                }
            }
        }
    }

/**
 * The view rectangle where a touch takes [shape]: its bounds and [touchRadiusPx] around them, within a [w] x [h] view
 * (empty when it is outside the zoomed view).
 */
private fun touchBounds(shape: Shape, w: Float, h: Float, o: Orientation, touchRadiusPx: Float, zoom: Float, zx: Float, zy: Float): Rect {
    val xs: IntRange
    val ys: IntRange
    when (shape) {
        is Shape.Spot -> { xs = shape.x..shape.x; ys = shape.y..shape.y }
        is Shape.Line -> { xs = minOf(shape.x0, shape.x1)..maxOf(shape.x0, shape.x1); ys = minOf(shape.y0, shape.y1)..maxOf(shape.y0, shape.y1) }
        is Shape.Box -> { xs = minOf(shape.x0, shape.x1)..maxOf(shape.x0, shape.x1); ys = minOf(shape.y0, shape.y1)..maxOf(shape.y0, shape.y1) }
        is Shape.Circle -> { xs = shape.cx - shape.r..shape.cx + shape.r; ys = shape.cy - shape.r..shape.cy + shape.r }
    }
    val fit = zoomRect(fitRect(w, h, o.displayWidth(), o.displayHeight()), zoom, zx, zy)
    val scale = fit.width / o.displayWidth()
    val a = IntArray(2)
    val b = IntArray(2)
    o.toDisplay(xs.first.coerceIn(0, W - 1), ys.first.coerceIn(0, H - 1), a)
    o.toDisplay(xs.last.coerceIn(0, W - 1), ys.last.coerceIn(0, H - 1), b)
    val r = Rect(
        maxOf(0f, fit.left + (minOf(a[0], b[0]) + 0.5f) * scale - touchRadiusPx),
        maxOf(0f, fit.top + (minOf(a[1], b[1]) + 0.5f) * scale - touchRadiusPx),
        minOf(w, fit.left + (maxOf(a[0], b[0]) + 0.5f) * scale + touchRadiusPx),
        minOf(h, fit.top + (maxOf(a[1], b[1]) + 0.5f) * scale + touchRadiusPx),
    )
    return if (r.isEmpty) Rect.Zero else r
}

/**
 * Keeps the phone's Back gesture off the tools, so one at the side of the screen can be dragged. Lies over the picture
 * (same size) and takes no touches. Only the tools: Android honours 200 dp per side, and Back must work on the rest.
 * Its own composable, so a drag recomposes only this.
 */
@Composable
fun ToolBackExclusion(tools: () -> List<MeasureTool>, orientation: Orientation, touchRadiusPx: Float, zoom: PictureZoom? = null) {
    val scale = zoom?.scale ?: 1f
    val zx = zoom?.cx ?: 0.5f
    val zy = zoom?.cy ?: 0.5f
    Box(
        tools().fold(Modifier.fillMaxSize()) { m, t ->
            m.systemGestureExclusion { c -> touchBounds(t.shape, c.size.width.toFloat(), c.size.height.toFloat(), orientation, touchRadiusPx, scale, zx, zy) }
        },
    )
}
