package io.github.mazengomaa.heatblend.phonecam

import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.usb.RecordingLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** B-M6: a late error of an older start must not stop the console's current focus meter. */
@RunWith(RobolectricTestRunner::class)
class FocusMeterStaleFailTest {
    @Test fun anErrorFromAnOlderStartIsIgnored() {
        val log = RecordingLog()
        val meter = FocusDistanceMeter(ApplicationProvider.getApplicationContext(), log)
        val stale = meter.currentGenerationForTest()
        meter.stop() // a stop (and the next start) moves the generation on
        meter.fail(stale, "session configuration failed")
        assertNull(meter.reading.value)
        assertEquals(emptyList<String>(), log.names())
        meter.fail(meter.currentGenerationForTest(), "camera error 4")
        assertEquals("camera error 4", meter.reading.value?.error)
        assertEquals(listOf("focus_error"), log.names())
    }
}
