package io.github.mazengomaa.heatblend.render

import io.github.mazengomaa.heatblend.core.FitRect
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.core.displayWidth

/**
 * Affine transform from continuous sensor coordinates (u in 0..W, v in 0..H) to view coordinates inside [fit]:
 * `X = m[0]*u + m[1]*v + m[2]`, `Y = m[3]*u + m[4]*v + m[5]`. Rotation and flip follow [Orientation.toDisplay], so the
 * drawn picture and the markers agree. The six values go straight into an android.graphics.Matrix (row-major, last row 0 0 1).
 */
fun sensorToView(o: Orientation, fit: FitRect): FloatArray {
    // Rotation clockwise in display units: X = a*u + b*v + c, Y = d*u + e*v + f
    val r = when (Math.floorMod(o.quarterTurnsCw, 4)) {
        0 -> floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f)
        1 -> floatArrayOf(0f, -1f, H.toFloat(), 1f, 0f, 0f)
        2 -> floatArrayOf(-1f, 0f, W.toFloat(), 0f, -1f, H.toFloat())
        else -> floatArrayOf(0f, 1f, 0f, -1f, 0f, W.toFloat())
    }
    if (o.flipX) {
        r[0] = -r[0]; r[1] = -r[1]; r[2] = o.displayWidth() - r[2]
    }
    val s = fit.width / o.displayWidth()
    return floatArrayOf(r[0] * s, r[1] * s, fit.left + r[2] * s, r[3] * s, r[4] * s, fit.top + r[5] * s)
}
