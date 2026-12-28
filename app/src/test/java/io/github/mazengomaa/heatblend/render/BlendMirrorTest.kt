package io.github.mazengomaa.heatblend.render

import android.graphics.Bitmap
import android.graphics.Canvas
import io.github.mazengomaa.heatblend.blend.BlendMode
import io.github.mazengomaa.heatblend.core.BlendAlignment
import io.github.mazengomaa.heatblend.core.FitRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** With "Flip left-right" the photo and its offset are the mirror image of the unflipped drawing. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BlendMirrorTest {
    private val photo = Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888).also { b ->
        for (y in 0 until 120) for (x in 0 until 160) b.setPixel(x, y, (0xFF shl 24) or ((x * 255 / 159) shl 16) or ((y * 255 / 119) shl 8))
    }
    private val fit = FitRect(0f, 0f, 120f, 160f)

    private fun draw(mirrored: Boolean, inset: Boolean): Bitmap {
        val out = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888)
        val a = BlendAlignment(scale = 0.6, dx = 0.0925, dy = -0.01)
        val v = BlendView(BlendMode.Mix, 0.5, a, 90, 0, mirrored)
        BlendPainter(1f).run { if (inset) drawInset(Canvas(out), fit, photo, v) else drawUnder(Canvas(out), fit, photo, v) }
        return out
    }

    private fun near(what: String, a: Int, b: Int) {
        for (s in listOf(16, 8)) assertTrue("$what: ${Integer.toHexString(a)} / ${Integer.toHexString(b)}", kotlin.math.abs(((a shr s) and 0xFF) - ((b shr s) and 0xFF)) <= 6)
    }

    @Test fun thePhotoIsMirroredAsAWhole() {
        val plain = draw(false, inset = false)
        val x = draw(true, inset = false)
        for (py in 10..150 step 20) for (px in 10..110 step 20) {
            near("x at $px,$py", plain.getPixel(119 - px, py), x.getPixel(px, py))
        }
        assertTrue("the drawing is not symmetric itself", plain.getPixel(20, 80) != plain.getPixel(99, 80))
    }

    @Test fun theInsetStaysInItsCornerWithItsPhotoMirrored() {
        val plain = draw(false, inset = true)
        val x = draw(true, inset = true)
        assertEquals(0, x.getPixel(100, 100)) // nothing outside the corner
        val l = 8; val w = (120 * 0.34f).toInt() // left margin and width of the inset
        for (dx in 6..34 step 7) near("inset at $dx", plain.getPixel(l + w - dx, 30), x.getPixel(l + dx, 30))
    }
}
