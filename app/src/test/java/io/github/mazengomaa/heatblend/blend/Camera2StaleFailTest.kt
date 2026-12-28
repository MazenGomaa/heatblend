package io.github.mazengomaa.heatblend.blend

import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.usb.RecordingLog
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A late error from an older start must not tear down the current one. */
@RunWith(RobolectricTestRunner::class)
class Camera2StaleFailTest {
    @Test fun anErrorFromAnOlderStartIsIgnored() {
        val log = RecordingLog()
        val src = Camera2FrameSource(ApplicationProvider.getApplicationContext(), log)
        var failed = 0
        src.onFailed = { failed++ }
        val stale = src.currentGenerationForTest()
        src.stop() // a stop (and the next start) moves the generation on
        src.fail(stale, "session configuration failed")
        assertEquals(0, failed)
        assertEquals(emptyList<String>(), log.names())
        src.fail(src.currentGenerationForTest(), "camera error 4")
        assertEquals(1, failed)
        assertEquals(listOf("phonecam_error"), log.names())
    }
}
