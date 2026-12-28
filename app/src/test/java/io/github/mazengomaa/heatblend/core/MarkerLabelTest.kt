package io.github.mazengomaa.heatblend.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A hot / cold marker label near the right or bottom edge goes to the other side, never over its own crosshair. */
class MarkerLabelTest {
    private val fit = FitRect(10f, 20f, 400f, 300f) // right 410, bottom 320
    private val arm = 12f
    private val w = 60f
    private val h = 20f
    private val out = FloatArray(2)

    private fun place(cx: Float, cy: Float): Pair<Float, Float> {
        markerLabelInto(cx, cy, arm, w, h, fit, out)
        return out[0] to out[1]
    }

    private fun clearOfCross(cx: Float, cy: Float, x: Float, y: Float) =
        x >= cx + arm || x + w <= cx - arm || y >= cy + arm * 0.4f || y + h <= cy - arm * 0.4f

    @Test fun inTheMiddleTheLabelIsRightOfAndBelowTheMarker() {
        assertEquals(212f to 204.8f, place(200f, 200f))
    }

    @Test fun nearTheRightEdgeTheLabelGoesLeft() {
        val (x, y) = place(400f, 100f)
        assertEquals(400f - arm - w, x)
        assertTrue(clearOfCross(400f, 100f, x, y))
        assertTrue(x + w <= fit.left + fit.width)
    }

    /** G1: the hot marker next to the centre one; its label must not land on the centre label. */
    @Test fun aLabelMovesOffALabelAlreadyDrawn() {
        val placed = FloatArray(4)
        markerLabelInto(200f, 200f, arm, w, h, fit, out)
        placed[0] = out[0]; placed[1] = out[1]; placed[2] = out[0] + w; placed[3] = out[1] + h
        markerLabelInto(204f, 202f, arm, w, h, fit, out, placed, 1)
        val (x, y) = out[0] to out[1]
        val overlaps = x < placed[2] && x + w > placed[0] && y < placed[3] && y + h > placed[1]
        assertTrue("label at $x,$y overlaps ${placed.toList()}", !overlaps)
        assertTrue(clearOfCross(204f, 202f, x, y))
        assertTrue(x >= fit.left && x + w <= fit.left + fit.width && y >= fit.top && y + h <= fit.top + fit.height)
    }

    @Test fun withNothingInTheWayTheAvoidListChangesNothing() {
        val far = floatArrayOf(20f, 30f, 40f, 40f)
        markerLabelInto(200f, 200f, arm, w, h, fit, out, far, 1)
        assertEquals(212f to 204.8f, out[0] to out[1])
    }

    @Test fun inTheBottomRightCornerTheLabelGoesUpAndLeftInsideThePicture() {
        val (x, y) = place(405f, 318f)
        assertTrue(clearOfCross(405f, 318f, x, y))
        assertTrue(x >= fit.left && x + w <= fit.left + fit.width)
        assertTrue(y >= fit.top && y + h <= fit.top + fit.height)
    }
}
