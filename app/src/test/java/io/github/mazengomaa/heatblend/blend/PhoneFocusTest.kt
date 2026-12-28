package io.github.mazengomaa.heatblend.blend

import org.junit.Assert.assertEquals
import org.junit.Test

/** The lens position during an autofocus sweep is no distance. */
class PhoneFocusTest {
    @Test fun aSweepKeepsTheLastDistance() {
        assertEquals(2.0, focusUpdate(2.0, 5f, afState = 1, lensState = 1)!!, 1e-9) // passive scan
        assertEquals(2.0, focusUpdate(2.0, 5f, afState = 2, lensState = 1)!!, 1e-9) // focused, the lens still moves
        assertEquals(0.2, focusUpdate(2.0, 5f, afState = 2, lensState = 0)!!, 1e-6) // rests: the new distance
        assertEquals(0.2, focusUpdate(2.0, 5f, afState = 6, lensState = 0)!!, 1e-6) // gave up, but rests
        assertEquals(0.2, focusUpdate(null, 5f, afState = 1, lensState = 1)!!, 1e-6) // nothing to keep yet
        assertEquals(0.2, focusUpdate(2.0, 5f, afState = null, lensState = null)!!, 1e-6) // a camera that does not say
    }
}
