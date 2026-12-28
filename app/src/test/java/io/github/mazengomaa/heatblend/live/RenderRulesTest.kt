package io.github.mazengomaa.heatblend.live

import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.TempScale
import io.github.mazengomaa.heatblend.core.TempUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderRulesTest {
    private val s = TempScale(Gain.HIGH, TempUnit.C)

    @Test fun alarmThresholdsTripExactlyAtTheValue() {
        assertEquals(19_403, highAlarmRaw(s, 30.01)) // 19,402.24: raw 19,402 is 30.006 C, below the threshold
        assertEquals(17_801, lowAlarmRaw(s, 5.0)) // 17,801.6: raw 17,802 is 5.009 C, above the threshold
        for (c in listOf(-20.0, 5.0, 30.01, 60.0, 60.05, 184.99)) {
            val hi = highAlarmRaw(s, c)
            assertTrue("$c", s.celsius(hi.toDouble()) >= c); assertTrue("$c", s.celsius(hi - 1.0) < c)
            val lo = lowAlarmRaw(s, c)
            assertTrue("$c", s.celsius(lo.toDouble()) <= c); assertTrue("$c", s.celsius(lo + 1.0) > c)
        }
    }

    @Test fun liveRerenderReprocessesTheShownFrame() {
        assertFalse(rerenderFresh(live = true, frameShown = true)) // no second snapshot of the same frame
        assertTrue(rerenderFresh(live = true, frameShown = false)) // nothing shown yet in this stream
        assertFalse(rerenderFresh(live = false, frameShown = true)) // frozen / unplugged: the held frame
        assertFalse(rerenderFresh(live = false, frameShown = false))
    }

    @Test fun panelThrottleHoldsForLiveRerenders() {
        assertFalse(panelDue(forced = true, live = true, sinceLastMs = 50))
        assertTrue(panelDue(forced = true, live = false, sinceLastMs = 50)) // frozen: no frame follows
        assertTrue(panelDue(forced = true, live = true, sinceLastMs = PANEL_INTERVAL_MS))
        assertFalse(panelDue(forced = false, live = true, sinceLastMs = 199))
        assertTrue(panelDue(forced = false, live = true, sinceLastMs = 200))
    }
}
