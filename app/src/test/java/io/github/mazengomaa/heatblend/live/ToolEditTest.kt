package io.github.mazengomaa.heatblend.live

import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.MAX_TOOLS
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.W
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolEditTest {
    @Test fun addStopsAtSix() {
        var l = ToolList()
        repeat(MAX_TOOLS) { l = l.add(Shape.Spot(10 + it, 10)) ?: error("add $it refused") }
        assertEquals(6, l.tools.size)
        assertEquals(listOf("S1", "S2", "S3", "S4", "S5", "S6"), l.tools.map { it.label })
        assertNull(l.add(Shape.Box(0, 0, 5, 5)))
    }

    @Test fun removeClearsDeltaPair() {
        var l = ToolList().add(Shape.Spot(1, 1))!!.add(Shape.Spot(2, 2))!!.add(Shape.Box(0, 0, 9, 9))!!
        val (a, b, c) = l.tools.map { it.id }
        l = l.withDelta(a to b)
        assertEquals(a to b, l.deltaPair)
        assertEquals(a to b, l.remove(c).deltaPair) // removing a third tool keeps the pair
        l = l.remove(b)
        assertNull(l.deltaPair)
        assertEquals(listOf(a, c), l.tools.map { it.id })
        assertNull(ToolList().add(Shape.Spot(1, 1))!!.let { it.withDelta(it.tools[0].id to 99) }.deltaPair)
        assertNull(l.withDelta(a to a).deltaPair)
    }

    @Test fun moveKeepsInside() {
        var l = ToolList().add(Shape.Box(10, 10, 30, 20))!!.add(Shape.Spot(5, 5))!!
        val box = l.tools[0].id
        l = l.move(box, 1000, -1000)
        assertEquals(Shape.Box(W - 1 - 20, 0, W - 1, 10), l.tools[0].shape)
        assertEquals(Shape.Spot(5, 5), l.tools[1].shape) // others untouched
        l = l.move(l.tools[1].id, -3, H * 2)
        assertEquals(Shape.Spot(2, H - 1), l.tools[1].shape)
        assertEquals(l, l.move(99, 1, 1)) // unknown id: no change
    }

    @Test fun clearEmpties() {
        val l = ToolList().add(Shape.Spot(1, 1))!!.add(Shape.Spot(2, 2))!!
        val cleared = l.withDelta(l.tools[0].id to l.tools[1].id).clear()
        assertTrue(cleared.tools.isEmpty())
        assertNull(cleared.deltaPair)
        assertNotNull(cleared.add(Shape.Spot(3, 3)))
        assertEquals("S1", cleared.add(Shape.Spot(3, 3))!!.tools[0].label)
    }

    /** C2: a log column or a pick follows a tool by id, so a new tool never gets the id of a removed one. */
    @Test fun idsAreNeverReused() {
        var l = ToolList().add(Shape.Spot(1, 1))!!.add(Shape.Spot(2, 2))!!
        val old = l.tools.map { it.id }
        l = l.remove(old[1]).add(Shape.Box(0, 0, 9, 9))!!
        assertTrue("${l.tools}", l.tools.last().id !in old)
        val seen = old + l.tools.last().id
        l = l.clear().add(Shape.Spot(3, 3))!!
        assertTrue("${l.tools}", l.tools.last().id !in seen)
        assertEquals("S1", l.tools.single().label) // labels do start over
    }

    @Test fun summaryNamesCountAndKinds() {
        val l = ToolList().add(Shape.Spot(1, 1))!!.add(Shape.Box(0, 0, 4, 4))!!.add(Shape.Line(0, 0, 9, 9))!!
        assertEquals("Spot,Box,Line", l.kinds())
    }
}
