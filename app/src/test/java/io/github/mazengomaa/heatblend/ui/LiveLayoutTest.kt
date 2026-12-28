package io.github.mazengomaa.heatblend.ui

import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.core.displayHeight
import io.github.mazengomaa.heatblend.core.displayWidth
import io.github.mazengomaa.heatblend.core.fitRect
import io.github.mazengomaa.heatblend.core.toDisplay
import io.github.mazengomaa.heatblend.usb.ConnState
import io.github.mazengomaa.heatblend.render.sensorToView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveLayoutTest {
    @Test
    fun fullScreenWinsInAnyOrientation() {
        assertEquals(LiveMode.Full, chooseLayout(900f, 400f, fullScreen = true))
        assertEquals(LiveMode.Full, chooseLayout(400f, 900f, fullScreen = true))
        assertEquals(LiveMode.Full, chooseLayout(500f, 500f, fullScreen = true))
    }

    @Test
    fun landscapeWhenWider() {
        assertEquals(LiveMode.LandscapeNormal, chooseLayout(900f, 400f, fullScreen = false))
    }

    @Test
    fun portraitWhenTaller() {
        assertEquals(LiveMode.PortraitNormal, chooseLayout(400f, 900f, fullScreen = false))
    }

    @Test
    fun squareIsPortrait() {
        assertEquals(LiveMode.PortraitNormal, chooseLayout(500f, 500f, fullScreen = false))
    }

    /** Half a split screen, wider than tall but too narrow for the picture beside the controls. */
    @Test
    fun aNarrowWindowIsPortraitEvenWhenWider() {
        assertEquals(LiveMode.PortraitNormal, chooseLayout(411f, 400f, fullScreen = false))
        assertEquals(LiveMode.PortraitNormal, chooseLayout(415f, 374f, fullScreen = false))
        assertEquals(LiveMode.LandscapeNormal, chooseLayout(592f, 336f, fullScreen = false)) // a small phone, whole screen
    }

    /** The drawn image (affine transform) and the markers (Orientation.toDisplay) must agree for every orientation. */
    @Test
    fun imageTransformMatchesMarkerMapping() {
        val out = IntArray(2)
        for (turns in 0..3) for (flip in listOf(false, true)) {
            val o = Orientation(turns, flip)
            val fit = fitRect(1000f, 700f, o.displayWidth(), o.displayHeight())
            val m = sensorToView(o, fit)
            val s = fit.width / o.displayWidth()
            for ((x, y) in listOf(0 to 0, W - 1 to 0, 0 to H - 1, 37 to 151, W - 1 to H - 1)) {
                o.toDisplay(x, y, out)
                val vx = m[0] * (x + 0.5f) + m[1] * (y + 0.5f) + m[2]
                val vy = m[3] * (x + 0.5f) + m[4] * (y + 0.5f) + m[5]
                assertEquals("turns $turns flip $flip x", fit.left + (out[0] + 0.5f) * s, vx, 1e-3f)
                assertEquals("turns $turns flip $flip y", fit.top + (out[1] + 0.5f) * s, vy, 1e-3f)
            }
        }
    }

    @Test
    fun bannerTextOnlyWhenNotStreaming() {
        assertNull(connBannerText(ConnState.Streaming))
        assertEquals("No camera. Plug in the thermal camera.", connBannerText(ConnState.NoCamera))
        assertEquals("USB permission needed", connBannerText(ConnState.NeedPermission))
        assertEquals("Allow Camera to open the USB camera", connBannerText(ConnState.NeedCameraPermission))
        assertEquals("Connecting...", connBannerText(ConnState.Connecting))
        assertEquals("Disconnected: camera unplugged", connBannerText(ConnState.Disconnected("camera unplugged")))
        assertEquals("Failed: start failed: x", connBannerText(ConnState.Failed("start failed: x")))
    }
    /**
     * The rotation setting is for the phone held upright. Turning the phone (display rotation r, quarter turns as
     * Display.getRotation) must keep the picture upright (q - r), and a flip stays left-right on the screen.
     */
    @Test
    fun effectiveOrientationFollowsDisplayRotation() {
        assertEquals(Orientation(1, false), effectiveOrientation(Orientation(1, false), 0))
        assertEquals(Orientation(0, false), effectiveOrientation(Orientation(1, false), 1))
        assertEquals(Orientation(2, false), effectiveOrientation(Orientation(1, false), 3))
        assertEquals(Orientation(0, true), effectiveOrientation(Orientation(1, true), 1))
        assertEquals(Orientation(2, true), effectiveOrientation(Orientation(1, true), 3))
    }

    /** Checked numerically: the effective orientation equals "unflipped upright transform, undo the screen turn, then flip left-right". */
    @Test
    fun effectiveOrientationMatchesRotatingTheUprightPicture() {
        val a = IntArray(2)
        val b = IntArray(2)
        for (q in 0..3) for (flip in listOf(false, true)) for (r in 0..3) {
            val upright = Orientation(q, false)
            val eff = effectiveOrientation(Orientation(q, flip), r)
            for ((x, y) in listOf(0 to 0, 10 to 3, W - 1 to 50)) {
                upright.toDisplay(x, y, a)
                // the screen is turned by r: a point of the upright picture moves r quarter turns counter-clockwise
                var px = a[0]; var py = a[1]; var w = upright.displayWidth(); var h = upright.displayHeight()
                repeat(r) { val nx = py; val ny = w - 1 - px; px = nx; py = ny; val t = w; w = h; h = t }
                if (flip) px = w - 1 - px
                eff.toDisplay(x, y, b)
                assertEquals("q $q flip $flip r $r", px to py, b[0] to b[1])
            }
        }
    }

    @Test fun pictureFillsTheMainPhoneUnchanged() {
        // portrait 411 x 806 dp window, picture 3:4: full width, 548 tall, 258 left for the controls
        val (pw, ph) = pictureSizeDp(411f, 806f, 0.75f, landscape = false, reserve = PORTRAIT_RESERVE_DP)
        assertEquals(411f, pw, 0.01f); assertEquals(548f, ph, 0.01f)
        // landscape 843 x 374: full height
        val (lw, lh) = pictureSizeDp(843f, 374f, 4f / 3f, landscape = true, reserve = LANDSCAPE_RESERVE_DP)
        assertEquals(374f, lh, 0.01f); assertEquals(498.67f, lw, 0.01f)
    }

    @Test fun pictureLeavesTheReserveOnASmallPhone() {
        val (pw, ph) = pictureSizeDp(360f, 568f, 0.75f, landscape = false, reserve = PORTRAIT_RESERVE_DP)
        assertEquals(318f, ph, 0.01f); assertEquals(238.5f, pw, 0.01f) // whole picture, smaller, same shape
        val (lw, lh) = pictureSizeDp(592f, 336f, 4f / 3f, landscape = true, reserve = LANDSCAPE_RESERVE_DP)
        assertEquals(248f, lw, 0.01f); assertEquals(186f, lh, 0.01f)
    }

    @Test fun fullScreenReserveGrowsWithTheFont() {
        assertEquals(276f, fullPortraitReserveDp(1.0f), 0.01f)
        assertEquals(276f, fullPortraitReserveDp(0.85f), 0.01f) // a small font never takes room from the picture
        assertEquals(359f, fullPortraitReserveDp(1.5f), 0.01f)
        // a phone in full screen (no bars, the camera cut-out on top: 411 x 854) at 1.2x: almost full width
        val (w, _) = pictureSizeDp(411f, 854f, 0.75f, false, fullPortraitReserveDp(1.2f))
        assertEquals(408.6f, w, 0.1f)
    }

    /** Split screen: the picture keeps a usable size, whole and inside the window. */
    @Test fun pictureKeepsAMinimumInASmallWindow() {
        val (pw, ph) = pictureSizeDp(411f, 400f, 0.75f, landscape = false, reserve = PORTRAIT_RESERVE_DP)
        assertEquals(150f, pw, 0.01f); assertEquals(200f, ph, 0.01f)
        val (qw, qh) = pictureSizeDp(415f, 374f, 4f / 3f, landscape = false, reserve = PORTRAIT_RESERVE_DP)
        assertEquals(200f, qw, 0.01f); assertEquals(150f, qh, 0.01f)
        val (sw, sh) = pictureSizeDp(300f, 120f, 0.75f, landscape = false, reserve = PORTRAIT_RESERVE_DP)
        assertEquals(90f, sw, 0.01f); assertEquals(120f, sh, 0.01f) // the window itself is smaller
        val (lw, lh) = pictureSizeDp(411f, 280f, 4f / 3f, landscape = true, reserve = 300f)
        assertEquals(200f, lw, 0.01f); assertEquals(150f, lh, 0.01f)
    }

    @Test fun pictureNeverNegative() {
        val (pw, ph) = pictureSizeDp(300f, 200f, 0.75f, landscape = false, reserve = PORTRAIT_RESERVE_DP, minShort = 0f)
        assertEquals(0f, pw, 0f); assertEquals(0f, ph, 0f)
    }
}
