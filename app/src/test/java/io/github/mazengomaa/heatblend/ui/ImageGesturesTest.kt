package io.github.mazengomaa.heatblend.ui

import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.MAX_TOOLS
import io.github.mazengomaa.heatblend.core.MeasureTool
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.core.displayHeight
import io.github.mazengomaa.heatblend.core.displayWidth
import io.github.mazengomaa.heatblend.core.fitRect
import io.github.mazengomaa.heatblend.core.movedBy
import io.github.mazengomaa.heatblend.core.nextTool
import io.github.mazengomaa.heatblend.core.toDisplay
import io.github.mazengomaa.heatblend.live.DrawKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageGesturesTest {
    private val orientations = (0..3).flatMap { q -> listOf(Orientation(q, false), Orientation(q, true)) }

    @Test
    fun viewToSensorInvertsLayout() {
        val o = Orientation.DEFAULT
        val fit = fitRect(1080f, 1600f, o.displayWidth(), o.displayHeight()) // 1080 x 1440 image, 80 px bars top and bottom
        assertEquals(1080f, fit.width, 0.01f); assertEquals(1440f, fit.height, 0.01f)
        val centre = viewToSensor(540f, 800f, fit, o)!!
        assertEquals(127.5f, centre.first, 0.5f)
        assertEquals(95.5f, centre.second, 0.5f)
        assertNull(viewToSensor(540f, 40f, fit, o)) // in the letterbox bar
        assertNull(viewToSensor(540f, 1560f, fit, o))
        assertNull(viewToSensor(-1f, 800f, fit, o))
    }

    @Test
    fun viewToSensorAllOrientations() {
        val px = IntArray(2)
        val corners = listOf(0 to 0, W - 1 to 0, 0 to H - 1, W - 1 to H - 1, 37 to 151)
        for (o in orientations) {
            val fit = fitRect(1000f, 700f, o.displayWidth(), o.displayHeight())
            val s = fit.width / o.displayWidth()
            for ((x, y) in corners) {
                o.toDisplay(x, y, px)
                val vx = fit.left + (px[0] + 0.5f) * s
                val vy = fit.top + (px[1] + 0.5f) * s
                val back = viewToSensor(vx, vy, fit, o)
                assertNotNull("$o $x,$y", back)
                assertEquals("$o x of $x,$y", x.toFloat(), back!!.first, 0.01f)
                assertEquals("$o y of $x,$y", y.toFloat(), back.second, 0.01f)
            }
        }
    }

    @Test
    fun toleranceScalesWithZoom() {
        val o = Orientation.DEFAULT
        val fit = fitRect(1080f, 1440f, o.displayWidth(), o.displayHeight()) // 5.625 view px per sensor px
        assertEquals(8f, sensorTolerance(45f, fit, o), 0.01f)
        assertEquals(1f, sensorTolerance(0.1f, fit, o), 0.01f) // never below one pixel
    }

    @Test
    fun dragShapesAreClippedAndRounded() {
        assertEquals(Shape.Line(10, 20, 30, 40), dragShape(DrawKind.Line, 10.2f, 19.8f, 30.4f, 40.4f))
        assertEquals(Shape.Box(50, 60, 20, 10), dragShape(DrawKind.Box, 50f, 60f, 20f, 10f)) // up and left
        assertEquals(Shape.Box(250, 5, 255, 0), dragShape(DrawKind.Box, 250f, 5f, 400f, -30f)) // end clipped
        assertEquals(Shape.Circle(100, 100, 5), dragShape(DrawKind.Circle, 100f, 100f, 103f, 104f))
        assertEquals(Shape.Circle(100, 100, 0), dragShape(DrawKind.Circle, 100f, 100f, 100.2f, 100.1f))
        assertEquals(Shape.Spot(30, 40), dragShape(DrawKind.Spot, 0f, 0f, 30f, 40f)) // a spot lands where released
    }

    /** Fake editor with the same semantics as CameraRuntime / ToolList. */
    private class Editor : ToolEditor {
        override var tools: List<MeasureTool> = emptyList()
        var moves = 0
        override fun add(shape: Shape): Boolean {
            val t = nextTool(tools, shape) ?: return false
            tools = tools + t
            return true
        }
        override fun move(id: Int, dx: Int, dy: Int) {
            moves++
            tools = tools.map { if (it.id == id) it.copy(shape = it.shape.movedBy(dx, dy)) else it }
        }
        override fun remove(id: Int) { tools = tools.filterNot { it.id == id } }
    }

    private class Rig(kind: DrawKind = DrawKind.Spot) {
        val ed = Editor()
        var kind = kind
        var preview: Shape? = null
        var full = 0
        var removed = 0
        val o = Orientation(0, false)
        val fit = fitRect(256f, 192f, W, H) // one view px per sensor px: view = sensor + 0.5
        val h = ImageGestureHandler(ed, { this.kind }, { preview = it }, { full++ }, { removed++ }).also {
            it.setLayout(fit, o, tolerance = 4f)
        }
        fun v(x: Int) = x + 0.5f
    }

    @Test
    fun tapOnEmptyAddsSpotWhateverTheKind() {
        val r = Rig(DrawKind.Box)
        r.h.onTap(r.v(40), r.v(50))
        assertEquals(listOf(Shape.Spot(40, 50)), r.ed.tools.map { it.shape })
        r.h.onTap(r.v(41), r.v(50)) // on the spot: nothing new
        assertEquals(1, r.ed.tools.size)
        r.h.onTap(-5f, 50f) // outside the image
        assertEquals(1, r.ed.tools.size)
    }

    @Test
    fun aTapTheInsetTakesAddsNoSpot() {
        val ed = Editor()
        var taken = 0
        val h = ImageGestureHandler(ed, { DrawKind.Spot }, { }, { }, { }, tapFirst = { x, _ -> (x < 50f).also { if (it) taken++ } })
        h.setLayout(fitRect(256f, 192f, W, H), Orientation(0, false), tolerance = 4f)
        h.onTap(20.5f, 20.5f)
        assertEquals(1, taken); assertTrue(ed.tools.isEmpty())
        h.onTap(100.5f, 20.5f)
        assertEquals(1, ed.tools.size)
    }

    @Test
    fun dragFromEmptyRubberBandsThenAdds() {
        val r = Rig(DrawKind.Box)
        r.h.onDragStart(r.v(10), r.v(10))
        r.h.onDrag(r.v(30), r.v(20))
        assertEquals(Shape.Box(10, 10, 30, 20), r.preview)
        r.h.onDrag(r.v(40), r.v(25))
        assertEquals(Shape.Box(10, 10, 40, 25), r.preview)
        assertTrue(r.ed.tools.isEmpty())
        r.h.onDragEnd()
        assertNull(r.preview)
        assertEquals(listOf(Shape.Box(10, 10, 40, 25)), r.ed.tools.map { it.shape })
    }

    @Test
    fun cancelledRubberBandAddsNothing() {
        val r = Rig(DrawKind.Line)
        r.h.onDragStart(r.v(10), r.v(10)); r.h.onDrag(r.v(50), r.v(50)); r.h.onDragCancel()
        assertNull(r.preview); assertTrue(r.ed.tools.isEmpty())
    }

    @Test
    fun dragOnToolMovesItAndStopsAtTheEdge() {
        val r = Rig(DrawKind.Line)
        r.ed.add(Shape.Spot(100, 100))
        r.h.onDragStart(r.v(101), r.v(100))
        r.h.onDrag(r.v(111), r.v(95))
        assertEquals(Shape.Spot(110, 95), r.ed.tools[0].shape)
        assertNull(r.preview) // a move, not a new tool
        r.h.onDrag(r.v(400), r.v(95)) // past the right edge: clamped
        assertEquals(Shape.Spot(W - 1, 95), r.ed.tools[0].shape)
        r.h.onDrag(r.v(201), r.v(95)) // back: follows the finger again (no drift from the clamp)
        assertEquals(Shape.Spot(200, 95), r.ed.tools[0].shape)
        r.h.onDragEnd()
        assertEquals(1, r.ed.tools.size)
    }

    @Test
    fun longPressRemovesOnlyATool() {
        val r = Rig()
        r.ed.add(Shape.Circle(60, 60, 10))
        r.h.onLongPress(r.v(200), r.v(20)) // empty: nothing
        assertEquals(1, r.ed.tools.size); assertEquals(0, r.removed)
        r.h.onLongPress(r.v(65), r.v(62))
        assertTrue(r.ed.tools.isEmpty()); assertEquals(1, r.removed)
    }

    @Test
    fun fullListShowsTheHint() {
        val r = Rig(DrawKind.Box)
        repeat(MAX_TOOLS) { r.ed.add(Shape.Spot(10 + 20 * it, 10)) }
        r.h.onTap(r.v(100), r.v(150))
        assertEquals(1, r.full)
        r.h.onDragStart(r.v(100), r.v(150)) // no rubber band at six tools
        assertEquals(2, r.full)
        r.h.onDrag(r.v(150), r.v(180))
        assertNull(r.preview)
        r.h.onDragEnd()
        assertEquals(MAX_TOOLS, r.ed.tools.size)
    }
}
