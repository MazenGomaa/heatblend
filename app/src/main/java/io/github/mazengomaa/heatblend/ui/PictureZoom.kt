package io.github.mazengomaa.heatblend.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import io.github.mazengomaa.heatblend.core.FitRect
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.displayHeight
import io.github.mazengomaa.heatblend.core.displayWidth
import io.github.mazengomaa.heatblend.core.fitRect
import io.github.mazengomaa.heatblend.core.zoomRect
import kotlin.math.abs

/**
 * The live picture's zoom: looks only, readings and saved captures are of the whole picture. [scale] 1 shows it all; the
 * point ([cx], [cy]) of the picture (fractions of its width and height) is in the middle of the view. Main thread.
 */
class PictureZoom {
    var scale by mutableFloatStateOf(1f)
        private set
    var cx by mutableFloatStateOf(0.5f)
        private set
    var cy by mutableFloatStateOf(0.5f)
        private set

    val zoomed: Boolean get() = scale > 1f

    fun reset() { scale = 1f; cx = 0.5f; cy = 0.5f }

    /**
     * One step of a gesture whose fingers' middle is now at ([x], [y]), moved by ([panX], [panY]) and spread by
     * [factor]: the picture point under the fingers stays under them, as far as the picture's edges allow.
     */
    fun change(fit: FitRect, x: Float, y: Float, panX: Float, panY: Float, factor: Float) {
        if (fit.width <= 0f || fit.height <= 0f) return
        val old = zoomRect(fit, scale, cx, cy)
        val u = (x - panX - old.left) / old.width
        val v = (y - panY - old.top) / old.height
        val s = (scale * factor).coerceIn(1f, MAX_ZOOM)
        val half = 0.5f / s
        cx = (u + (fit.left + fit.width / 2f - x) / (fit.width * s)).coerceIn(half, 1f - half)
        cy = (v + (fit.top + fit.height / 2f - y) / (fit.height * s)).coerceIn(half, 1f - half)
        scale = s
    }
}

/** At 8x the view shows 32 x 24 sensor pixels. */
const val MAX_ZOOM = 8f

/**
 * Two fingers zoom and move the picture. One finger moves it while it is zoomed and [oneFinger] is true (drawing is
 * off). Goes before [imageGestures]: it sees each touch first and takes it from the drawing, so a second finger ends a
 * shape being drawn without adding it.
 */
fun Modifier.pictureZoom(zoom: PictureZoom, orientation: Orientation, oneFinger: () -> Boolean): Modifier =
    pointerInput(zoom, orientation) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val fit = fitRect(size.width.toFloat(), size.height.toFloat(), orientation.displayWidth(), orientation.displayHeight())
            var moved = Offset.Zero
            var spread = 1f
            var moving = false // past the touch slop
            var pinched = false // two fingers were down: the rest of the gesture is not a tap or a drag
            do {
                val e = awaitPointerEvent(PointerEventPass.Initial)
                val fingers = e.changes.count { it.pressed }
                if (fingers >= 2) pinched = true
                if (fingers >= 2 || fingers == 1 && zoom.zoomed && oneFinger()) {
                    val pan = e.calculatePan()
                    val factor = e.calculateZoom()
                    if (!moving) {
                        moved += pan
                        spread *= factor
                        moving = moved.getDistance() > viewConfiguration.touchSlop ||
                            abs(1f - spread) * e.calculateCentroidSize(useCurrent = false) > viewConfiguration.touchSlop
                    } else {
                        val c = e.calculateCentroid(useCurrent = true)
                        if (c != Offset.Unspecified) zoom.change(fit, c.x, c.y, pan.x, pan.y, factor)
                    }
                }
                if (pinched || moving) e.changes.forEach { it.consume() }
            } while (e.changes.any { it.pressed })
        }
    }
