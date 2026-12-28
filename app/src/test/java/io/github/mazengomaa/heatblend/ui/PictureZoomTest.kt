package io.github.mazengomaa.heatblend.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.core.FitRect
import io.github.mazengomaa.heatblend.core.MeasureTool
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.zoomRect
import io.github.mazengomaa.heatblend.live.DrawKind
import io.github.mazengomaa.heatblend.live.EmsMethod
import io.github.mazengomaa.heatblend.live.LiveViewModel
import io.github.mazengomaa.heatblend.live.MeasureTab
import io.github.mazengomaa.heatblend.live.Panel
import io.github.mazengomaa.heatblend.render.OverlayPainter
import io.github.mazengomaa.heatblend.sim.SimCamera
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Draw switch (a touch on the live picture places nothing until it is on) and the pinch zoom. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class PictureZoomTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            CameraRuntime.installForTest(
                ApplicationProvider.getApplicationContext(),
                CameraRuntime.TestLink(SimCamera(), FakeUsbHost(), FileCaptureStore(Files.createTempDirectory("captures").toFile())),
            )
        }

        override fun after() = CameraRuntime.uninstallForTest()
    }).around(compose)

    private val vm get() = ViewModelProvider(compose.activity)[LiveViewModel::class.java]
    private val shapes get() = vm.tools.value.map { it.shape }

    private fun ui(f: () -> Unit) {
        compose.runOnUiThread(f)
        compose.waitForIdle()
    }

    private fun touch(f: TouchInjectionScope.() -> Unit) {
        compose.onNodeWithTag(PICTURE_TAG).performTouchInput(f)
        compose.waitForIdle()
    }

    private fun TouchInjectionScope.drag(from: Offset, by: Offset) {
        down(from)
        repeat(10) { moveBy(by / 10f) }
        up()
    }

    /** Two fingers either side of the middle, [from] then [to] pixels from it. */
    private fun TouchInjectionScope.pinch(from: Float, to: Float) {
        down(0, center - Offset(from, 0f)); down(1, center + Offset(from, 0f))
        for (i in 1..20) {
            val d = from + (to - from) * i / 20
            updatePointerTo(0, center - Offset(d, 0f)); updatePointerTo(1, center + Offset(d, 0f)); move()
        }
        up(0); up(1)
    }

    private fun zoomShown() = runCatching { compose.onNodeWithText("✕", substring = true).fetchSemanticsNode() }.isSuccess

    @Test
    fun touchesPlaceMoveAndRemoveNothingUntilDrawIsOn() {
        touch { click(center) }
        touch { drag(center, Offset(150f, 100f)) }
        assertEquals(emptyList<Shape>(), shapes)
        ui { vm.addTool(Shape.Spot(128, 96)) }
        val before = shapes
        touch { drag(center, Offset(150f, 100f)) }
        touch { longClick(center) }
        assertEquals("not moved, not removed", before, shapes)
        ui { vm.panel = Panel.Measure; vm.measureTab = MeasureTab.Tools }
        compose.onNodeWithContentDescription("Draw").performClick()
        compose.waitForIdle()
        touch { click(Offset(width * 0.25f, height * 0.25f)) }
        assertEquals(2, shapes.size)
        compose.onNodeWithContentDescription("Draw").performClick()
        compose.waitForIdle()
        touch { click(Offset(width * 0.75f, height * 0.25f)) }
        assertEquals("off again", 2, shapes.size)
        compose.onNodeWithText("Box").performClick()
        compose.waitForIdle()
        assertTrue("picking a kind turns it on", vm.drawTools && vm.drawKind == DrawKind.Box)
    }

    /** Find emissivity > Tape asks for two spots on the picture: they can be placed there without Draw. */
    @Test
    fun theTapePageTakesTapsWithDrawOff() {
        ui { vm.panel = Panel.Emissivity; vm.work.emissivity.method = EmsMethod.Thermocouple }
        touch { click(center) }
        assertEquals(0, shapes.size)
        ui { vm.work.emissivity.method = EmsMethod.Tape }
        touch { click(center) }
        assertEquals(1, shapes.size)
        ui { vm.panel = Panel.None }
        touch { click(Offset(width * 0.25f, height * 0.25f)) }
        assertEquals("off again with the page closed", 1, shapes.size)
    }

    @Test
    fun aPinchZoomsAndTheChipShowsAllAgain() {
        touch { pinch(100f, 300f) }
        assertTrue(zoomShown())
        assertEquals("a pinch draws nothing", emptyList<Shape>(), shapes)
        compose.onNodeWithContentDescription("Zoom", substring = true).performClick()
        compose.waitForIdle()
        assertFalse(zoomShown())
        touch { pinch(300f, 100f) }
        assertFalse("never smaller than the whole picture", zoomShown())
    }

    @Test
    fun aPinchWhileDrawingAddsNothingAndADrawnSpotLandsUnderTheFinger() {
        ui { vm.drawTools = true; vm.drawKind = DrawKind.Box; vm.updateSettings { it.copy(orientation = Orientation(0, false)) } }
        touch { pinch(100f, 300f) }
        assertEquals(emptyList<Shape>(), shapes)
        // Zoomed around the middle: a tap a quarter in from the left is nearer the middle on the sensor than 64.
        touch { click(Offset(width * 0.25f, center.y)) }
        val x = (shapes.single() as Shape.Spot).x
        assertTrue("$x", x in 90..115)
        touch { drag(Offset(width * 0.6f, height * 0.6f), Offset(200f, 100f)) }
        assertTrue("one finger draws, it does not move the picture", shapes.last() is Shape.Box)
        touch { click(Offset(width * 0.25f, center.y)) }
        assertEquals("the spot is still under the same place", 2, shapes.size)
    }

    @Test
    fun oneFingerMovesTheZoomedPictureWhileDrawIsOff() {
        ui { vm.updateSettings { it.copy(orientation = Orientation(0, false)) } }
        touch { pinch(100f, 300f) }
        touch { drag(center, Offset(-400f, 0f)) } // the picture goes left: more of its right side shows
        assertEquals(emptyList<Shape>(), shapes)
        ui { vm.drawTools = true }
        touch { click(center) }
        assertTrue("${shapes.single()}", (shapes.single() as Shape.Spot).x > 140)
    }

    private val fit = FitRect(10f, 20f, 256f, 192f)

    @Test
    fun thePointUnderTheFingersStaysThere() {
        val z = PictureZoom()
        fun under(x: Float, y: Float) = zoomRect(fit, z.scale, z.cx, z.cy).let { (x - it.left) / it.width to (y - it.top) / it.height }
        val (u, v) = under(100f, 80f)
        z.change(fit, 100f, 80f, 0f, 0f, 3f)
        assertEquals(3f, z.scale, 1e-4f)
        assertEquals(u, under(100f, 80f).first, 1e-4f); assertEquals(v, under(100f, 80f).second, 1e-4f)
        z.change(fit, 110f, 85f, 10f, 5f, 1.1f) // moved and spread
        assertEquals(u, under(110f, 85f).first, 1e-4f); assertEquals(v, under(110f, 85f).second, 1e-4f)
    }

    @Test
    fun theViewNeverLeavesThePictureAndZoomIsLimited() {
        val z = PictureZoom()
        fun covers() = zoomRect(fit, z.scale, z.cx, z.cy).let {
            it.left <= fit.left + 0.01f && it.top <= fit.top + 0.01f &&
                it.left + it.width >= fit.left + fit.width - 0.01f && it.top + it.height >= fit.top + fit.height - 0.01f
        }
        z.change(fit, 138f, 116f, 0f, 0f, 100f)
        assertEquals(MAX_ZOOM, z.scale, 0f)
        z.change(fit, 138f, 116f, 5000f, -5000f, 1f)
        assertTrue(covers())
        z.change(fit, 20f, 30f, 0f, 0f, 0.3f)
        assertTrue(covers())
        z.change(fit, 20f, 30f, 0f, 0f, 0.01f)
        assertFalse(z.zoomed)
        assertEquals(fit, zoomRect(fit, z.scale, z.cx, z.cy))
    }

    /** Nothing of a tool or marker outside the zoomed view: its label must not stick to the edge. */
    @Test
    fun aToolOutsideTheZoomedViewHasNoLabel() {
        val o = Orientation(0, false)
        fun drawn(zoom: Float, f: (OverlayPainter, Canvas) -> Unit): Boolean {
            val b = Bitmap.createBitmap(256, 192, Bitmap.Config.ARGB_8888)
            f(OverlayPainter(1f).apply { layout(256f, 192f, o, zoom, 0.5f, 0.5f) }, Canvas(b))
            return (0 until 192).any { y -> (0 until 256).any { x -> b.getPixel(x, y) != 0 } }
        }
        val tool: (OverlayPainter, Canvas) -> Unit = { p, c -> p.drawTool(c, o, MeasureTool(1, "S1", Shape.Spot(20, 20)), null) }
        val marker: (OverlayPainter, Canvas) -> Unit = { p, c -> p.drawMarker(c, o, 20, 20, "23.4 C", -1) }
        for (f in listOf(tool, marker)) {
            assertTrue(drawn(1f, f))
            assertFalse(drawn(4f, f))
        }
    }
}
