package io.github.mazengomaa.heatblend.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.core.MeasureTool
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.live.DrawKind
import io.github.mazengomaa.heatblend.live.LiveViewModel
import io.github.mazengomaa.heatblend.render.OverlayPainter
import io.github.mazengomaa.heatblend.sim.SimCamera
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Circles over the picture's edge, a cut-off drag, and the phone's Back gesture. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class PictureEdgesTest {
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

    /** The part of a circle that hangs over the edge is not drawn on the bars or panels beside the picture. */
    @Test
    fun aCircleOverTheEdgeIsDrawnOnlyOnThePicture() {
        val b = Bitmap.createBitmap(400, 192, Bitmap.Config.ARGB_8888)
        val painter = OverlayPainter(1f)
        val o = Orientation(0, false)
        val fit = painter.layout(400f, 192f, o) // 256 x 192 in the middle, bars of 72 px at both sides
        painter.drawShape(Canvas(b), o, Shape.Circle(2, 96, 40))
        fun drawn(xs: IntRange) = xs.any { x -> (0 until b.height).any { y -> b.getPixel(x, y) != 0 } }
        assertTrue(drawn(fit.left.toInt() until 400))
        assertTrue("nothing left of the picture", !drawn(0 until fit.left.toInt()))
    }

    /** The picture turns while a finger draws; the gesture is cut off without an up or a cancel. */
    @Test
    fun aDragCutOffByARotationTakesItsRubberBandAway() {
        var orientation by mutableStateOf(Orientation(0, false))
        var band: Shape? = null
        val added = mutableListOf<Shape>()
        val handler = ImageGestureHandler(
            object : ToolEditor {
                override val tools = emptyList<MeasureTool>()
                override fun add(shape: Shape) = added.add(shape)
                override fun move(id: Int, dx: Int, dy: Int) = Unit
                override fun remove(id: Int) = Unit
            },
            { DrawKind.Box }, { band = it }, {}, {},
        )
        compose.runOnUiThread {
            compose.activity.setContent { Box(Modifier.size(256.dp, 192.dp).testTag("p").imageGestures(handler, orientation, 10f)) }
        }
        compose.onNodeWithTag("p").performTouchInput {
            down(center)
            repeat(5) { moveBy(Offset(30f, 20f)) }
        }
        assertNotNull(band)
        compose.runOnUiThread { orientation = Orientation(1, false) }
        compose.waitForIdle()
        assertNull(band)
        assertEquals("a cut-off drag adds nothing", 0, added.size)
    }

    /** A tool at the side of the screen can be dragged; the rest of the edge keeps the Back gesture. */
    @Test
    fun aToolAtTheEdgeKeepsItsTouchesFromTheBackGesture() {
        assertEquals(emptyList<Rect>(), excluded())
        ui { vm.drawTools = true; vm.updateSettings { it.copy(orientation = Orientation(0, false)) }; vm.addTool(Shape.Spot(0, 96)) }
        val picture = compose.onNodeWithTag(PICTURE_TAG).fetchSemanticsNode().boundsInRoot
        val r = excluded().single()
        assertTrue("$r in $picture", r.left <= picture.left + 1 && r.contains(r.left, picture.center.y.toInt()))
        assertTrue("only around the tool: $r", r.height() < picture.height / 2 && r.width() < picture.width / 2)
        ui { vm.moveTool(vm.tools.value[0].id, 0, -60) }
        assertTrue("follows the tool", excluded().single().top < r.top)
        ui { vm.clearTools() }
        assertEquals(emptyList<Rect>(), excluded())
    }

    private fun ui(f: () -> Unit) {
        compose.runOnUiThread(f)
        compose.waitForIdle()
    }

    /** Every rectangle the window's views keep from the Back gesture, without empty ones. */
    private fun excluded(): List<Rect> {
        fun all(v: View): List<Rect> =
            v.systemGestureExclusionRects + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
        return all(compose.activity.window.decorView).filter { !it.isEmpty }
    }
}
