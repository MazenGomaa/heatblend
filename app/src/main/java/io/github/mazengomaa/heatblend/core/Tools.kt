package io.github.mazengomaa.heatblend.core

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Measurement shapes, in sensor pixels. Box corners may come in any order. */
sealed interface Shape {
    data class Spot(val x: Int, val y: Int) : Shape
    data class Line(val x0: Int, val y0: Int, val x1: Int, val y1: Int) : Shape
    data class Box(val x0: Int, val y0: Int, val x1: Int, val y1: Int) : Shape
    data class Circle(val cx: Int, val cy: Int, val r: Int) : Shape
}

data class MeasureTool(val id: Int, val label: String, val shape: Shape)

const val MAX_TOOLS = 6

/** Reusable result holder for [measure]. */
class ToolStats {
    var minRaw = 0
    var maxRaw = 0
    var minX = 0
    var minY = 0
    var maxX = 0
    var maxY = 0
    var avgRaw = 0.0
    var count = 0
    var overRange = false

    /** The coldest pixel is itself saturated: the minimum is over range too. */
    var minOver = false

    /** The mean ([avgRaw]) is itself at the saturation level: over range, not just a lower bound. */
    var avgOver = false

    internal var sum = 0L
}

private fun clampX(x: Int) = x.coerceIn(0, W - 1)
private fun clampY(y: Int) = y.coerceIn(0, H - 1)

private fun ToolStats.begin() {
    minRaw = Int.MAX_VALUE; maxRaw = Int.MIN_VALUE
    minX = 0; minY = 0; maxX = 0; maxY = 0
    avgRaw = 0.0; count = 0; overRange = false; minOver = false; avgOver = false; sum = 0L
}

private fun ToolStats.add(raw: ShortArray, x: Int, y: Int, highGain: Boolean) {
    val v = raw[y * W + x].toInt() and 0xFFFF
    if (v < minRaw) { minRaw = v; minX = x; minY = y }
    if (v > maxRaw) { maxRaw = v; maxX = x; maxY = y }
    sum += v
    count++
    if (highGain && v >= HIGH_GAIN_RAW_MAX) overRange = true
}

private inline fun forBresenham(x0: Int, y0: Int, x1: Int, y1: Int, f: (Int, Int) -> Unit) {
    var x = x0
    var y = y0
    val dx = abs(x1 - x0)
    val dy = -abs(y1 - y0)
    val sx = if (x0 < x1) 1 else -1
    val sy = if (y0 < y1) 1 else -1
    var err = dx + dy
    while (true) {
        f(x, y)
        if (x == x1 && y == y1) break
        val e2 = 2 * err
        if (e2 >= dy) { err += dy; x += sx }
        if (e2 <= dx) { err += dx; y += sy }
    }
}

/**
 * Statistics of [shape] over the raw thermal half [raw]. Allocation-free. Everything is clipped to the image;
 * a shape with no pixel inside measures the nearest pixel. Spot: 3x3 trimmed mean (sum - max - min) / (n - 2) in
 * floating point (plain mean when n < 3); its min/max are those of the box.
 */
fun measure(shape: Shape, raw: ShortArray, highGain: Boolean, out: ToolStats) {
    out.begin()
    when (shape) {
        is Shape.Spot -> {
            val cx = clampX(shape.x)
            val cy = clampY(shape.y)
            for (yy in max(cy - 1, 0)..min(cy + 1, H - 1)) for (xx in max(cx - 1, 0)..min(cx + 1, W - 1)) {
                out.add(raw, xx, yy, highGain)
            }
            out.avgRaw = if (out.count < 3) out.sum.toDouble() / out.count
            else (out.sum - out.maxRaw - out.minRaw).toDouble() / (out.count - 2)
            out.finish(highGain)
            return
        }
        is Shape.Line -> {
            forBresenham(shape.x0, shape.y0, shape.x1, shape.y1) { x, y ->
                if (x in 0 until W && y in 0 until H) out.add(raw, x, y, highGain)
            }
            if (out.count == 0) out.add(raw, clampX(shape.x0), clampY(shape.y0), highGain)
        }
        is Shape.Box -> {
            val xa = clampX(min(shape.x0, shape.x1)); val xb = clampX(max(shape.x0, shape.x1))
            val ya = clampY(min(shape.y0, shape.y1)); val yb = clampY(max(shape.y0, shape.y1))
            for (yy in ya..yb) for (xx in xa..xb) out.add(raw, xx, yy, highGain)
        }
        is Shape.Circle -> {
            val r = max(shape.r, 0)
            val r2 = r.toLong() * r
            for (yy in max(shape.cy - r, 0)..min(shape.cy + r, H - 1)) {
                for (xx in max(shape.cx - r, 0)..min(shape.cx + r, W - 1)) {
                    val ddx = (xx - shape.cx).toLong()
                    val ddy = (yy - shape.cy).toLong()
                    if (ddx * ddx + ddy * ddy <= r2) out.add(raw, xx, yy, highGain)
                }
            }
            if (out.count == 0) out.add(raw, clampX(shape.cx), clampY(shape.cy), highGain)
        }
    }
    out.avgRaw = out.sum.toDouble() / out.count
    out.finish(highGain)
}

private fun ToolStats.finish(highGain: Boolean) {
    minOver = highGain && minRaw >= HIGH_GAIN_RAW_MAX
    avgOver = highGain && ceil(avgRaw) >= HIGH_GAIN_RAW_MAX
}

/** Raw values along the clipped Bresenham line into [out] (size at least W + H); returns the count (at least 1). */
fun lineProfile(line: Shape.Line, raw: ShortArray, out: IntArray): Int {
    var n = 0
    forBresenham(line.x0, line.y0, line.x1, line.y1) { x, y ->
        if (x in 0 until W && y in 0 until H && n < out.size) out[n++] = raw[y * W + x].toInt() and 0xFFFF
    }
    if (n == 0) out[n++] = raw[clampY(line.y0) * W + clampX(line.x0)].toInt() and 0xFFFF
    return n
}

/** The raw value the delta row compares: the average for every shape (the spot's is its trimmed mean). */
@Suppress("UNUSED_PARAMETER")
fun primaryRaw(shape: Shape, s: ToolStats): Double = s.avgRaw

private fun prefixOf(shape: Shape) = when (shape) {
    is Shape.Spot -> "S"
    is Shape.Line -> "L"
    is Shape.Box -> "B"
    is Shape.Circle -> "C"
}

/** The first id above every id in [tools]. */
fun freeToolId(tools: List<MeasureTool>): Int = (tools.maxOfOrNull { it.id } ?: 0) + 1

/** A new tool for [shape] with the lowest free label number of its kind and the id [id], or null at [MAX_TOOLS]. */
fun nextTool(existing: List<MeasureTool>, shape: Shape, id: Int = freeToolId(existing)): MeasureTool? {
    if (existing.size >= MAX_TOOLS) return null
    val prefix = prefixOf(shape)
    var n = 1
    while (existing.any { it.label == "$prefix$n" }) n++
    return MeasureTool(id, "$prefix$n", shape)
}

private fun distToSegment(px: Float, py: Float, x0: Float, y0: Float, x1: Float, y1: Float): Float {
    val vx = x1 - x0
    val vy = y1 - y0
    val len2 = vx * vx + vy * vy
    val t = if (len2 == 0f) 0f else (((px - x0) * vx + (py - y0) * vy) / len2).coerceIn(0f, 1f)
    return hypot(px - (x0 + t * vx), py - (y0 + t * vy))
}

/** The topmost (last in [tools]) tool whose shape is within [tolerance] of the sensor point (x, y). */
fun hitTool(tools: List<MeasureTool>, x: Float, y: Float, tolerance: Float): MeasureTool? {
    for (i in tools.indices.reversed()) {
        val t = tools[i]
        val hit = when (val s = t.shape) {
            is Shape.Spot -> hypot(x - s.x, y - s.y) <= tolerance
            is Shape.Line -> distToSegment(x, y, s.x0.toFloat(), s.y0.toFloat(), s.x1.toFloat(), s.y1.toFloat()) <= tolerance
            is Shape.Box -> {
                val ox = max(max(min(s.x0, s.x1) - x, x - max(s.x0, s.x1)), 0f)
                val oy = max(max(min(s.y0, s.y1) - y, y - max(s.y0, s.y1)), 0f)
                hypot(ox, oy) <= tolerance
            }
            is Shape.Circle -> hypot(x - s.cx, y - s.cy) <= max(s.r, 0) + tolerance
        }
        if (hit) return t
    }
    return null
}

/** Shift that moves lo..hi by [d] but keeps it within 0..[limit]; 0 if it cannot fit. */
private fun shiftIn(lo: Int, hi: Int, d: Int, limit: Int): Int {
    val minShift = -lo
    val maxShift = limit - hi
    return if (minShift > maxShift) 0 else d.coerceIn(minShift, maxShift)
}

/**
 * The shape moved by (dx, dy), then shifted back so all of it stays inside the image (it never shrinks). Of a circle
 * only the centre stays inside: it may hang over the edge, as when drawn there; [measure] uses the pixels inside.
 */
fun Shape.movedBy(dx: Int, dy: Int): Shape = when (this) {
    is Shape.Spot -> Shape.Spot(x + shiftIn(x, x, dx, W - 1), y + shiftIn(y, y, dy, H - 1))
    is Shape.Line -> {
        val sx = shiftIn(min(x0, x1), max(x0, x1), dx, W - 1)
        val sy = shiftIn(min(y0, y1), max(y0, y1), dy, H - 1)
        Shape.Line(x0 + sx, y0 + sy, x1 + sx, y1 + sy)
    }
    is Shape.Box -> {
        val sx = shiftIn(min(x0, x1), max(x0, x1), dx, W - 1)
        val sy = shiftIn(min(y0, y1), max(y0, y1), dy, H - 1)
        Shape.Box(x0 + sx, y0 + sy, x1 + sx, y1 + sy)
    }
    is Shape.Circle -> Shape.Circle(
        cx + shiftIn(cx, cx, dx, W - 1),
        cy + shiftIn(cy, cy, dy, H - 1),
        r,
    )
}
