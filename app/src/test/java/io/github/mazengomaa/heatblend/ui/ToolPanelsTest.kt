package io.github.mazengomaa.heatblend.ui

import io.github.mazengomaa.heatblend.core.RangeLock
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.core.manualRange
import io.github.mazengomaa.heatblend.core.parseTemperature
import io.github.mazengomaa.heatblend.live.DeltaPicks
import io.github.mazengomaa.heatblend.usb.ShutterState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ToolPanelsTest {
    @Test
    fun fieldTextIsInTheCurrentUnit() {
        assertEquals("60.0", fieldText(60.0, TempUnit.C))
        assertEquals("140.0", fieldText(60.0, TempUnit.F))
        assertEquals("-4.0", fieldText(-20.0, TempUnit.F))
    }

    @Test
    fun cameraRangeChipsSayWhatEachMeasuresInTheUnit() {
        assertEquals("Normal −20…150 C", rangeLockText(RangeLock.Normal, TempUnit.C))
        assertEquals("High to ~550 C", rangeLockText(RangeLock.High, TempUnit.C))
        assertEquals("Normal −4…302 F", rangeLockText(RangeLock.Normal, TempUnit.F))
        assertEquals("High to ~1020 F", rangeLockText(RangeLock.High, TempUnit.F))
    }

    @Test
    fun autoRangeHintIsInTheUnit() {
        assertEquals("switches by itself above 135 C and back below 125 C", autoRangeHint(TempUnit.C))
        assertEquals("switches by itself above 275 F and back below 257 F", autoRangeHint(TempUnit.F))
    }

    @Test
    fun fieldTextRoundTripsThroughTheParser() {
        for (c in listOf(-20.0, 0.0, 37.5, 60.0, 185.0)) {
            for (u in TempUnit.entries) assertEquals("$c $u", c, parseTemperature(fieldText(c, u), u)!!, 0.06)
        }
    }

    @Test
    fun manualFieldsTypedInFahrenheitAreConverted() {
        val r = manualRange(fieldText(20.0, TempUnit.F), fieldText(40.0, TempUnit.F), TempUnit.F)!!
        assertEquals(20.0, r.loC, 1e-9); assertEquals(40.0, r.hiC, 1e-9)
        assertNull(manualRange("68", "68", TempUnit.F)) // the panel shows RANGE_ERROR
    }

    @Test
    fun deltaPicksDropAToolThatLeftEvenIfItsIdComesBack() {
        var p = DeltaPicks(null, null).pick(first = true, id = 1, ids = setOf(1, 2))
        assertNull(p.commit()) // one side only: no row yet
        p = p.pick(first = false, id = 2, ids = setOf(1, 2))
        assertEquals(1 to 2, p.commit())
        p = p.synced(pair = null, ids = setOf(1)) // S2 removed: the runtime cleared the pair
        assertEquals(DeltaPicks(1, null), p)
        p = p.synced(pair = null, ids = setOf(1, 2)) // a new tool reuses id 2: not picked
        assertEquals(DeltaPicks(1, null), p)
        assertNull(p.commit())
    }

    @Test
    fun deltaPicksFollowThePairAndRejectTheSameToolTwice() {
        assertEquals(DeltaPicks(3, 1), DeltaPicks(null, null).synced(3 to 1, setOf(1, 3)))
        val same = DeltaPicks(1, null).pick(first = false, id = 1, ids = setOf(1))
        assertNull(same.commit())
        val off = DeltaPicks(1, 2).pick(first = true, id = null, ids = setOf(1, 2))
        assertEquals(DeltaPicks(null, 2), off); assertNull(off.commit())
        assertEquals(DeltaPicks(null, null), DeltaPicks(1, 2).pick(first = true, id = 9, ids = setOf(1, 2)).copy(b = null))
    }

    @Test
    fun shutterMessageSaysWhatTheCameraDid() {
        assertNull(shutterMessage(ShutterState.Idle))
        assertEquals("Camera not ready, retrying…", shutterMessage(ShutterState.Waiting(0)))
        assertEquals("Shutter done", shutterMessage(ShutterState.Done))
        assertEquals("Shutter failed: device status 0x0E", shutterMessage(ShutterState.Failed("device status 0x0E")))
        assertEquals("Shutter failed", shutterMessage(ShutterState.Failed(null)))
    }

    @Test
    fun holdLabelShowsTheTimeLeft() {
        assertEquals("Hold shutter (2 min)", holdLabel(null))
        assertEquals("Shutter held 1:42", holdLabel(102))
    }
}
