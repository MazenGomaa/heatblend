package io.github.mazengomaa.heatblend.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveStatusTest {
    @Test fun settingsThatDoNotReachTheCameraAreNamedFirst() {
        val s = LiveStatus(25.0, "Normal", calibrating = false, settling = false, blank = false, settingsBlocked = true)
        assertEquals("$SETTINGS_BLOCKED_STATUS - 25 fps - Normal", statusText(s))
    }

    /** U4: said until the camera takes "auto shutter on"; a new hold shows its own time instead. */
    @Test fun aShutterStuckOffIsNamedFirst() {
        val s = LiveStatus(25.0, "Normal", calibrating = false, settling = false, blank = false, shutterStuckOff = true)
        assertEquals("$SHUTTER_STUCK_STATUS - 25 fps - Normal", statusText(s))
        assertEquals("25 fps - Normal - Shutter held 0:05", statusText(s.copy(shutterHeldS = 5)))
    }

    @Test fun notSettlingBeforeFirstFrame() {
        assertFalse(SettleClock().isSettling(1_000_000))
    }

    @Test fun settlesFor45Seconds() {
        val c = SettleClock(); c.onNonBlankFrame(10_000); c.onNonBlankFrame(20_000)
        assertTrue(c.isSettling(10_000)); assertTrue(c.isSettling(54_999))
        assertFalse(c.isSettling(55_000))
    }

    @Test fun resetRestartsTheClock() {
        val c = SettleClock(); c.onNonBlankFrame(0); c.reset()
        assertFalse(c.isSettling(1))
        c.onNonBlankFrame(100_000)
        assertTrue(c.isSettling(100_001))
    }

    @Test fun statusTextCombinesBadges() {
        assertEquals("25 fps - Normal", statusText(LiveStatus(25.0, "Normal", false, false, false)))
        assertEquals("25 fps - High - Calibrating... - Settling",
            statusText(LiveStatus(24.9, "High", true, true, false)))
    }

    @Test fun switchingRangeReplacesCalibrating() {
        val s = LiveStatus(25.0, "High", calibrating = true, settling = false, blank = false, switching = true)
        assertEquals("25 fps - High - Switching range…", statusText(s))
    }

    @Test fun shutterHeldShowsMinutesAndSeconds() {
        val s = LiveStatus(25.0, "Normal", calibrating = false, settling = false, blank = false, shutterHeldS = 102)
        assertEquals("25 fps - Normal - Shutter held 1:42", statusText(s))
        assertEquals("25 fps - Normal - Shutter held 0:05", statusText(s.copy(shutterHeldS = 5)))
    }

    @Test fun shutterHeldTextIsMinutesColonSeconds() {
        assertEquals("Shutter held 2:00", shutterHeldText(120))
        assertEquals("Shutter held 0:00", shutterHeldText(0))
    }

    @Test fun blankShowsWaiting() {
        assertEquals("Waiting for picture...", statusText(LiveStatus(0.0, "Normal", true, true, true)))
    }

    @Test fun gateClosedUntilFirstFfc() {
        val g = FirstFfcGate(); g.onNonBlankFrame(1_000)
        assertFalse(g.isOpen(ffcSeen = false, nowMs = 5_000))
        assertTrue(g.isOpen(ffcSeen = true, nowMs = 5_000))
    }

    @Test fun gateOpensAfterTimeoutWithoutFfc() {
        val g = FirstFfcGate(timeoutMs = 15_000)
        assertFalse(g.isOpen(false, 100_000)) // no picture yet: the timeout has not started
        g.onNonBlankFrame(100_000); g.onNonBlankFrame(110_000)
        assertFalse(g.isOpen(false, 114_999))
        assertTrue(g.isOpen(false, 115_000))
    }

    @Test fun gateResetClosesAgain() {
        val g = FirstFfcGate(); g.onNonBlankFrame(0)
        assertTrue(g.isOpen(false, 20_000))
        g.reset()
        assertFalse(g.isOpen(false, 20_000))
    }

    @Test fun statusTextShowsFrozenAndAlarm() {
        assertEquals("25 fps - Normal - Frozen",
            statusText(LiveStatus(25.0, "Normal", false, false, false, frozen = true)))
        assertEquals("25 fps - Normal - Above 60.0 C",
            statusText(LiveStatus(25.0, "Normal", false, false, false, alarm = "Above 60.0 C")))
        assertEquals("0 fps - Normal - Settling - Frozen - Below 5.0 C",
            statusText(LiveStatus(0.0, "Normal", false, true, false, frozen = true, alarm = "Below 5.0 C")))
    }

    @Test fun frozenBeforeAPictureSaysSo() {
        assertEquals("Waiting for picture... - Frozen",
            statusText(LiveStatus(0.0, "Normal", false, false, true, frozen = true)))
        assertEquals("25 fps - Normal - Calibrating... - Frozen",
            statusText(LiveStatus(25.0, "Normal", true, false, false, frozen = true)))
    }

    @Test fun frozenTickUpdatesTheLivePartsOnly() {
        val s = LiveStatus(25.0, "Normal", false, true, false, frozen = true, alarm = "Above 60.0 C")
        assertSame(s, s.frozenTick(25.0, true, null)) // nothing changed: no new object
        assertEquals(s.copy(fps = 24.0, settling = false), s.frozenTick(24.0, false, null))
        assertEquals(s.copy(shutterHeldS = 90), s.frozenTick(25.0, true, 90))
        val live = LiveStatus(25.0, "Normal", false, false, false)
        assertTrue(live.frozenTick(25.0, false, null).frozen)
    }

    @Test fun smallTargetWarningOnTheStatusLine() {
        val s = LiveStatus(25.0, "Normal", calibrating = false, settling = false, blank = false)
        assertEquals("25 fps - Normal - $SMALL_TARGET_STATUS", statusText(s, smallTarget = true))
        assertEquals("25 fps - Normal", statusText(s))
        assertEquals("Waiting for picture...", statusText(s.copy(blank = true), smallTarget = true))
    }

    @Test fun statusTextShowsCalBadgeAndFlat() {
        val s = LiveStatus(25.0, "Normal", calibrating = false, settling = false, blank = false)
        assertEquals("25 fps - Normal - Cal ✓ - Flat", statusText(s.copy(cal = CalBadge.ACTIVE, flat = true)))
        assertEquals("25 fps - Normal - Cal ⚠ ε changed", statusText(s.copy(cal = CalBadge.PARAMS_CHANGED)))
        assertEquals("25 fps - Normal - Cal ⚠ ambient changed",
            statusText(s.copy(cal = CalBadge.PARAMS_CHANGED, calAmbientOnly = true)))
        assertEquals("25 fps - Normal - Flat", statusText(s.copy(flat = true)))
        assertEquals("25 fps - Normal - Cal ✓ - Flat - Frozen",
            statusText(s.copy(cal = CalBadge.ACTIVE, flat = true, frozen = true)))
        assertEquals("Waiting for picture...", statusText(s.copy(blank = true, cal = CalBadge.ACTIVE, flat = true)))
    }

    @Test fun recordingPrefixShowsTheDotAndMinutesSeconds() {
        assertEquals("● 00:00 - ", recordingPrefix(0))
        assertEquals("● 01:05 - ", recordingPrefix(65_999))
        assertEquals("● 75:02 - ", recordingPrefix(75 * 60_000L + 2_000))
        assertTrue(recordingPrefix(1000).startsWith(REC_DOT))
    }

    /** C12: Western digits whatever the phone's language, like every other number in the app. */
    @Test fun shutterHeldKeepsItsDigits() {
        val old = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.forLanguageTag("ar-EG-u-nu-arab"))
        try { assertEquals("Shutter held 1:42", shutterHeldText(102)) } finally { java.util.Locale.setDefault(old) }
    }
}
