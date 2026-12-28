package io.github.mazengomaa.heatblend.blend

import io.github.mazengomaa.heatblend.core.BlendAlignment
import kotlin.math.roundToInt

// The Align screen's small steps, on the alignment as shown on screen ([BlendGeometry.forDisplay]).

/** How far the photo can be sized: thermal width / photo width. */
const val MIN_ALIGN_SCALE = 0.2
const val MAX_ALIGN_SCALE = 3.0

/**
 * The photo moved by [right] and [down] thermal pixels on a picture of [displayW] x [displayH]. The alignment is the
 * unmirrored one, so on a [mirrored] picture right is the other way.
 */
fun moveStep(a: BlendAlignment, right: Int, down: Int, displayW: Int, displayH: Int, mirrored: Boolean): BlendAlignment {
    val x = if (mirrored) -right else right
    return a.copy(dx = a.dx - x * a.scale / displayW, dy = a.dy - down * a.scale / displayH)
}

/** The photo's size against the [default] one: a larger number is a larger photo (a smaller scale). */
fun sizePercent(a: BlendAlignment, default: BlendAlignment): Int = (default.scale / a.scale * 100).roundToInt()

/** The photo sized to the whole percent [by] steps from the one shown; it stays where it is. */
fun sizeStep(a: BlendAlignment, default: BlendAlignment, by: Int): BlendAlignment =
    a.copy(scale = (default.scale * 100 / (sizePercent(a, default) + by)).coerceIn(MIN_ALIGN_SCALE, MAX_ALIGN_SCALE))
