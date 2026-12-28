package io.github.mazengomaa.heatblend.usb

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DetachFilterTest {
    private val old = "/dev/bus/usb/001/002"
    private val new = "/dev/bus/usb/001/003"
    private val f = DetachFilter()

    @Test
    fun theOldCamerasLateDetachLeavesTheNewOneOpen() {
        f.found(old); f.opened(old); f.closed(old)
        f.found(new); f.opened(new)
        assertFalse(f.isOurs(old, isCamera = true))
        assertTrue(f.isOurs(new, isCamera = true))
    }

    @Test
    fun theOpenCameraCountsNotTheOneFoundSince() {
        f.found(old); f.opened(old); f.found(new)
        assertTrue(f.isOurs(old, isCamera = true))
    }

    @Test
    fun aDetachWithoutANameIsOurs() {
        f.found(new); f.opened(new)
        assertTrue(f.isOurs(null, isCamera = false))
    }

    @Test
    fun withNothingOpenAnyCameraCountsAndOtherDevicesDoNot() {
        assertTrue(f.isOurs(old, isCamera = true))
        assertFalse(f.isOurs("/dev/bus/usb/001/009", isCamera = false))
        f.found(old); f.opened(old); f.closed(old)
        assertTrue(f.isOurs(old, isCamera = true))
    }

    @Test
    fun closingTheOldOneLateKeepsTheNewName() {
        f.opened(old); f.opened(new); f.closed(old)
        assertFalse(f.isOurs(old, isCamera = true))
    }
}
