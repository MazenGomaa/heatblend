package io.github.mazengomaa.heatblend.blend

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneCamRuleTest {
    private fun run(mode: BlendMode, visible: Boolean = true, recording: Boolean = false, permission: Boolean = true) =
        PhoneCamRule.shouldRun(mode, visible, recording, permission)

    @Test fun thermalModeNeverRunsTheCamera() {
        assertFalse(run(BlendMode.Thermal)); assertFalse(run(BlendMode.Thermal, recording = true))
    }

    @Test fun blendModesRunWhileTheLiveOrAlignScreenShows() {
        for (m in listOf(BlendMode.Mix, BlendMode.Photo, BlendMode.PiP)) {
            assertTrue(run(m)); assertFalse(run(m, visible = false))
        }
    }

    @Test fun aRecordingInABlendModeKeepsItRunningUnseen() = assertTrue(run(BlendMode.Mix, visible = false, recording = true))

    @Test fun noCameraPermissionNoCamera() = assertFalse(run(BlendMode.Mix, permission = false))
}
