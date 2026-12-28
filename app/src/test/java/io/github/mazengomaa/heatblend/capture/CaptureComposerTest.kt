package io.github.mazengomaa.heatblend.capture

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.PaletteId
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.core.lut
import io.github.mazengomaa.heatblend.core.toDisplay
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.live.Readings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class CaptureComposerTest {
    private val portrait = Orientation(1, false)
    private val landscape = Orientation(0, false)
    private val footer = FooterInfo(PaletteId.IRON, "20.1 C", "35.7 C", "12:00:01", "ε 0.95", "Cal", "Normal")
    private val readings = Readings(0, 0, "h", 0, 0, "c", "m", "20.1", "35.7")
    private val markersOnlyCentre = LiveSettings(showHot = false, showCold = false, showCentre = true)

    private fun black(): Bitmap = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888).also { Canvas(it).drawColor(Color.BLACK) }

    @Test
    fun sizesAreEvenAndPictureIsFourTimesTheDisplayImage() {
        val c = CaptureComposer()
        val (pw, ph) = c.videoSize(portrait)
        val (lw, lh) = c.videoSize(landscape)
        assertEquals(768, pw); assertEquals(1024, lw)
        assertEquals(0, ph % 2); assertEquals(0, lh % 2)
        assertEquals(1024, c.pictureHeight(portrait)); assertEquals(768, c.pictureHeight(landscape))
        val fp = ph - 1024
        val fl = lh - 768
        assertEquals(0.12 * 768, fp.toDouble(), 2.0)
        assertEquals(0.12 * 1024, fl.toDouble(), 2.0)
        val out = c.compose(black(), landscape, readings, markersOnlyCentre, emptyList(), footer)
        assertEquals(lw, out.width); assertEquals(lh, out.height)
    }

    @Test
    fun centreMarkerIsAtTheImageCentre() {
        val c = CaptureComposer()
        for (o in listOf(portrait, landscape)) {
            val out = c.compose(black(), o, readings, markersOnlyCentre, emptyList(), footer)
            // sensor pixel (W/2, H/2) is the marker's anchor: half a sensor pixel from the exact centre, 4 output px per pixel
            val d = IntArray(2)
            o.toDisplay(W / 2, H / 2, d)
            val cx = d[0] * 4 + 2
            val cy = d[1] * 4 + 2
            assertEquals(c.pictureWidth(o) / 2.0, cx.toDouble(), 4.0)
            assertEquals(c.pictureHeight(o) / 2.0, cy.toDouble(), 4.0)
            // the crosshair has a gap in the middle: arms are white on both sides, the centre stays picture-black
            val probe = 12
            assertNotEquals(Color.BLACK, out.getPixel(cx + probe, cy))
            assertNotEquals(Color.BLACK, out.getPixel(cx - probe, cy))
            assertNotEquals(Color.BLACK, out.getPixel(cx, cy + probe))
            assertNotEquals(Color.BLACK, out.getPixel(cx, cy - probe))
            assertEquals(Color.BLACK, out.getPixel(cx, cy))
        }
    }

    @Test
    fun footerBarEndsMatchThePaletteAndFooterHasText() {
        val c = CaptureComposer()
        for (id in listOf(PaletteId.IRON, PaletteId.RAINBOW)) {
            val out = c.compose(black(), portrait, readings, markersOnlyCentre, emptyList(), footer.copy(palette = id))
            val top = c.pictureHeight(portrait)
            val barY = top + 5 * 768 / 360 + 3 // inside the bar
            val l = lut(id)
            val x0 = Math.round(8 * 768 / 360f)
            assertEquals(l[0], out.getPixel(x0, barY))
            assertEquals(l[255], out.getPixel(768 - x0 - 1, barY))
        }
        // text: some bright pixel below the bar within the left half (range text and time live there)
        val out = c.compose(black(), portrait, readings, markersOnlyCentre, emptyList(), footer)
        val top = c.pictureHeight(portrait)
        var bright = 0
        for (y in top + 30 until out.height) for (x in 0 until 768) if (out.getPixel(x, y) == Color.WHITE) bright++
        assert(bright > 50) { "footer text pixels=$bright" }
    }
}
