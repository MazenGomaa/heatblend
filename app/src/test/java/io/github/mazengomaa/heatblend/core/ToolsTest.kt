package io.github.mazengomaa.heatblend.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolsTest {
    private fun frame(fill: Int = 20_000): ShortArray = ShortArray(W * H) { fill.toShort() }
    private fun ShortArray.set(x: Int, y: Int, v: Int) { this[y * W + x] = v.toShort() }

    @Test fun spotIsTrimmedMeanInFloat() {
        val raw = frame(0)
        var v = 1
        for (y in 9..11) for (x in 9..11) raw.set(x, y, v++)   // 1..9
        raw.set(10, 10, 1000)                                    // replaces the 5
        val s = ToolStats()
        measure(Shape.Spot(10, 10), raw, true, s)
        val sum = (1 + 2 + 3 + 4 + 6 + 7 + 8 + 9 + 1000).toDouble()
        assertEquals((sum - 1000 - 1) / 7.0, s.avgRaw, 1e-9)
        assertTrue(s.avgRaw != Math.floor(s.avgRaw))
        assertEquals(9, s.count)
        assertEquals(1000, s.maxRaw); assertEquals(1, s.minRaw)
        assertEquals(10, s.maxX); assertEquals(10, s.maxY)
    }

    @Test fun boxMinMaxAvgAndPositions() {
        val raw = frame(100)
        raw.set(12, 7, 50); raw.set(14, 9, 300)
        val s = ToolStats()
        measure(Shape.Box(10, 5, 15, 10), raw, true, s)
        assertEquals(36, s.count)
        assertEquals(50, s.minRaw); assertEquals(12, s.minX); assertEquals(7, s.minY)
        assertEquals(300, s.maxRaw); assertEquals(14, s.maxX); assertEquals(9, s.maxY)
        assertEquals((34 * 100 + 50 + 300) / 36.0, s.avgRaw, 1e-9)
    }

    @Test fun boxCornersInAnyOrder() {
        val raw = ShortArray(W * H) { (it % 1000).toShort() }
        val a = ToolStats(); val b = ToolStats(); val c = ToolStats()
        measure(Shape.Box(10, 5, 20, 15), raw, true, a)
        measure(Shape.Box(20, 15, 10, 5), raw, true, b)
        measure(Shape.Box(20, 5, 10, 15), raw, true, c)
        assertEquals(121, a.count)
        assertEquals(a.count, b.count); assertEquals(a.avgRaw, b.avgRaw, 0.0)
        assertEquals(a.count, c.count); assertEquals(a.avgRaw, c.avgRaw, 0.0)
    }

    @Test fun circleCountsPixelsInsideRadius() {
        val s = ToolStats()
        measure(Shape.Circle(50, 50, 2), frame(), true, s)
        assertEquals(13, s.count)
        assertEquals(20_000.0, s.avgRaw, 1e-9)
    }

    @Test fun lineProfileFollowsBresenham() {
        val raw = ShortArray(W * H) { (it and 0x7FFF).toShort() }
        val out = IntArray(W + H)
        assertEquals(11, lineProfile(Shape.Line(5, 5, 15, 5), raw, out))
        assertEquals(5 * W + 5, out[0]); assertEquals(5 * W + 15, out[10])
        assertEquals(11, lineProfile(Shape.Line(5, 5, 5, 15), raw, out))
        assertEquals(11, lineProfile(Shape.Line(5, 5, 15, 15), raw, out))
        assertEquals(15 * W + 15, out[10])
        assertEquals(11, lineProfile(Shape.Line(15, 15, 5, 5), raw, out))
        val s = ToolStats()
        measure(Shape.Line(5, 5, 15, 15), raw, true, s)
        assertEquals(11, s.count)
    }

    @Test fun degenerateShapesStillMeasure() {
        val raw = frame(777)
        val s = ToolStats()
        val out = IntArray(W + H)
        for (shape in listOf(Shape.Line(30, 30, 30, 30), Shape.Circle(40, 40, 0), Shape.Box(8, 8, 8, 8), Shape.Circle(40, 40, -3))) {
            measure(shape, raw, true, s)
            assertEquals(shape.toString(), 1, s.count)
            assertEquals(777.0, s.avgRaw, 0.0)
            assertFalse(s.avgRaw.isNaN())
        }
        assertEquals(1, lineProfile(Shape.Line(30, 30, 30, 30), raw, out))
    }

    @Test fun shapesClipAtEdges() {
        val raw = frame(500)
        val s = ToolStats()
        measure(Shape.Box(-5, -5, 5, 5), raw, true, s)
        assertEquals(36, s.count)
        measure(Shape.Spot(0, 0), raw, true, s)
        assertEquals(4, s.count)
        assertEquals(500.0, s.avgRaw, 1e-9)
        measure(Shape.Box(-20, -20, -10, -10), raw, true, s)   // fully outside: nearest pixel
        assertEquals(1, s.count)
        measure(Shape.Line(-50, 10, -40, 10), raw, true, s)
        assertEquals(1, s.count); assertFalse(s.avgRaw.isNaN())
        measure(Shape.Circle(-30, -30, 3), raw, true, s)
        assertEquals(1, s.count)
        measure(Shape.Line(-5, 10, 5, 10), raw, true, s)
        assertEquals(6, s.count)
    }

    @Test fun overRangeInsideToolFlagsMaxAndAvg() {
        val raw = frame(20_000)
        raw.set(12, 12, 29_400)
        val s = ToolStats()
        measure(Shape.Box(10, 10, 14, 14), raw, true, s)
        assertTrue(s.overRange); assertEquals(29_400, s.maxRaw)
        assertTrue(s.avgRaw > 20_000.0)
        measure(Shape.Box(10, 10, 14, 14), raw, false, s)
        assertFalse(s.overRange)
        measure(Shape.Box(30, 30, 34, 34), raw, true, s)
        assertFalse(s.overRange)
    }

    @Test fun nextToolNumbersPerKindAndStopsAtSix() {
        val list = ArrayList<MeasureTool>()
        fun add(shape: Shape) = nextTool(list, shape)?.also { list.add(it) }
        assertEquals("S1", add(Shape.Spot(1, 1))!!.label)
        assertEquals("S2", add(Shape.Spot(2, 2))!!.label)
        assertEquals("L1", add(Shape.Line(0, 0, 5, 5))!!.label)
        assertEquals("B1", add(Shape.Box(0, 0, 5, 5))!!.label)
        assertEquals("C1", add(Shape.Circle(9, 9, 3))!!.label)
        list.removeAll { it.label == "S1" }
        assertEquals("S1", add(Shape.Spot(3, 3))!!.label)
        assertEquals("L2", add(Shape.Line(1, 1, 9, 9))!!.label)
        assertEquals(6, list.size)
        assertEquals(6, list.map { it.id }.toSet().size)
        assertNull(nextTool(list, Shape.Spot(4, 4)))
    }

    @Test fun hitToolPicksTopmost() {
        val bottom = MeasureTool(1, "B1", Shape.Box(10, 10, 50, 50))
        val top = MeasureTool(2, "S1", Shape.Spot(30, 30))
        val tools = listOf(bottom, top)
        assertEquals(top, hitTool(tools, 31f, 30f, 3f))
        assertEquals(bottom, hitTool(tools, 15f, 15f, 3f))
        assertEquals(bottom, hitTool(tools, 52f, 30f, 3f))      // within tolerance of the edge
        assertNull(hitTool(tools, 80f, 80f, 3f))
        val line = MeasureTool(3, "L1", Shape.Line(100, 100, 150, 100))
        assertNotNull(hitTool(listOf(line), 125f, 102f, 3f))
        assertNull(hitTool(listOf(line), 125f, 110f, 3f))
        assertNull(hitTool(listOf(line), 160f, 100f, 3f))
        val circle = MeasureTool(4, "C1", Shape.Circle(200, 100, 10))
        assertNotNull(hitTool(listOf(circle), 200f, 100f, 2f))
        assertNotNull(hitTool(listOf(circle), 211f, 100f, 2f))
        assertNull(hitTool(listOf(circle), 215f, 100f, 2f))
    }

    @Test fun movedByKeepsShapeInside() {
        assertEquals(Shape.Spot(W - 1, 0), Shape.Spot(250, 3).movedBy(100, -50))
        assertEquals(Shape.Box(0, 0, 10, 10), Shape.Box(5, 5, 15, 15).movedBy(-100, -100))
        assertEquals(Shape.Box(W - 11, H - 11, W - 1, H - 1), Shape.Box(5, 5, 15, 15).movedBy(1000, 1000))
        assertEquals(Shape.Box(20, 10, 10, 0), Shape.Box(25, 15, 15, 5).movedBy(-5, -5))
        assertEquals(Shape.Line(0, 5, 10, 25), Shape.Line(3, 8, 13, 28).movedBy(-50, -3))
        // A circle: only its centre stays inside, so one drawn over the edge does not jump on its first move.
        assertEquals(Shape.Circle(0, 0, 5), Shape.Circle(20, 20, 5).movedBy(-100, -100))
        assertEquals(Shape.Circle(W - 1, 100, 5), Shape.Circle(200, 90, 5).movedBy(100, 10))
        assertEquals(Shape.Circle(4, 101, 30), Shape.Circle(3, 100, 30).movedBy(1, 1))
        assertEquals(Shape.Circle(101, 91, 150), Shape.Circle(100, 90, 150).movedBy(1, 1)) // larger than the picture
        assertEquals(Shape.Spot(11, 12), Shape.Spot(10, 10).movedBy(1, 2))
    }
}
