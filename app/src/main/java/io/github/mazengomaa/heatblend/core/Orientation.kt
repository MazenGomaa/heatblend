package io.github.mazengomaa.heatblend.core

data class Orientation(val quarterTurnsCw: Int, val flipX: Boolean) {
    companion object { val DEFAULT = Orientation(1, false) }
}

private fun Orientation.odd() = Math.floorMod(quarterTurnsCw, 2) == 1

fun Orientation.displayWidth(): Int = if (odd()) H else W
fun Orientation.displayHeight(): Int = if (odd()) W else H

/** Sensor pixel to display pixel: rotate clockwise, then mirror on the display x axis if [Orientation.flipX]. */
fun Orientation.toDisplay(x: Int, y: Int, out: IntArray) {
    var dx: Int
    var dy: Int
    when (Math.floorMod(quarterTurnsCw, 4)) {
        0 -> { dx = x; dy = y }
        1 -> { dx = H - 1 - y; dy = x }
        2 -> { dx = W - 1 - x; dy = H - 1 - y }
        else -> { dx = y; dy = W - 1 - x }
    }
    if (flipX) dx = displayWidth() - 1 - dx
    out[0] = dx
    out[1] = dy
}

/**
 * Display pixel to sensor pixel, the exact inverse of [toDisplay]. Coordinates are pixel indices, so an integer
 * input (a pixel centre) gives that pixel's integer sensor coordinates; fractions stay continuous. [out] has size 2.
 */
fun Orientation.toSensor(dx: Float, dy: Float, out: FloatArray) {
    val ux = if (flipX) displayWidth() - 1 - dx else dx
    when (Math.floorMod(quarterTurnsCw, 4)) {
        0 -> { out[0] = ux; out[1] = dy }
        1 -> { out[0] = dy; out[1] = H - 1 - ux }
        2 -> { out[0] = W - 1 - ux; out[1] = H - 1 - dy }
        else -> { out[0] = W - 1 - dy; out[1] = ux }
    }
}

data class FitRect(val left: Float, val top: Float, val width: Float, val height: Float)

/** Largest centred rectangle with the image aspect ratio that fits inside the view (never cropped). */
fun fitRect(viewW: Float, viewH: Float, imgW: Int, imgH: Int): FitRect {
    val s = minOf(viewW / imgW, viewH / imgH)
    val w = imgW * s
    val h = imgH * s
    return FitRect((viewW - w) / 2f, (viewH - h) / 2f, w, h)
}

/** Where the whole picture lies when [fit] shows it [scale] times larger around its point ([cx], [cy]; fractions). */
fun zoomRect(fit: FitRect, scale: Float, cx: Float, cy: Float): FitRect {
    if (scale == 1f) return fit
    val w = fit.width * scale
    val h = fit.height * scale
    return FitRect(fit.left + fit.width / 2f - cx * w, fit.top + fit.height / 2f - cy * h, w, h)
}

/** Top-left of a w x h label, moved so it stays inside [bounds]. */
fun clampLabel(x: Float, y: Float, w: Float, h: Float, bounds: FitRect): Pair<Float, Float> {
    val maxX = maxOf(bounds.left, bounds.left + bounds.width - w)
    val maxY = maxOf(bounds.top, bounds.top + bounds.height - h)
    return x.coerceIn(bounds.left, maxX) to y.coerceIn(bounds.top, maxY)
}

/**
 * Top-left of a [w] x [h] label for a crosshair at ([cx], [cy]) with arms [arm] long, into [out] (size 2): right of and
 * just below the centre; on the left where the right side has no room, above where the bottom has none, so it never
 * sits on its own crosshair at an edge. [avoid] holds [avoidCount] labels already drawn (left, top, right,
 * bottom each): when that spot overlaps one, the other corners are tried (other side vertically, then horizontally, then
 * both) and the first one inside [bounds] and clear is taken (G1: hot and centre labels lay on top of each other). Then
 * kept inside [bounds]. No allocation.
 */
fun markerLabelInto(
    cx: Float, cy: Float, arm: Float, w: Float, h: Float, bounds: FitRect, out: FloatArray,
    avoid: FloatArray = NO_RECTS, avoidCount: Int = 0,
) {
    val drop = arm * 0.4f
    val r = bounds.left + bounds.width
    val b = bounds.top + bounds.height
    val right = cx + arm; val left = cx - arm - w
    val below = cy + drop; val above = cy - drop - h
    val x0 = if (right + w <= r) right else left
    val y0 = if (below + h <= b) below else above
    val x1 = if (x0 == right) left else right
    val y1 = if (y0 == below) above else below
    for (i in 0..3) {
        val x = if (i < 2) x0 else x1
        val y = if (i % 2 == 0) y0 else y1
        if (x < bounds.left || x + w > r || y < bounds.top || y + h > b) continue
        if (overlapsAny(x, y, w, h, avoid, avoidCount)) continue
        out[0] = x; out[1] = y
        return
    }
    clampLabelInto(x0, y0, w, h, bounds, out)
}

private fun overlapsAny(x: Float, y: Float, w: Float, h: Float, rects: FloatArray, n: Int): Boolean {
    for (k in 0 until n) {
        val j = k * 4
        if (x < rects[j + 2] && x + w > rects[j] && y < rects[j + 3] && y + h > rects[j + 1]) return true
    }
    return false
}

private val NO_RECTS = FloatArray(0)

/** [clampLabel] without the Pair: writes the label's top-left into [out] (size 2). For the per-frame draw path. */
fun clampLabelInto(x: Float, y: Float, w: Float, h: Float, bounds: FitRect, out: FloatArray) {
    val maxX = maxOf(bounds.left, bounds.left + bounds.width - w)
    val maxY = maxOf(bounds.top, bounds.top + bounds.height - h)
    out[0] = x.coerceIn(bounds.left, maxX)
    out[1] = y.coerceIn(bounds.top, maxY)
}
