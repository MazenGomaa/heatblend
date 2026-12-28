package io.github.mazengomaa.heatblend.blend

import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.sim.FakePhoneFrames
import io.github.mazengomaa.heatblend.sim.SimCamera
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import io.github.mazengomaa.heatblend.usb.waitFor
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A phone camera that stopped itself (Camera2 error) must start again on the next chance. */
@RunWith(RobolectricTestRunner::class)
class PhoneCamRestartTest {
    @After fun after() = CameraRuntime.uninstallForTest()

    @Test fun aFailedPhoneCameraStartsAgain() {
        val fake = FakePhoneFrames()
        val rt = CameraRuntime.installForTest(
            ApplicationProvider.getApplicationContext(), CameraRuntime.TestLink(SimCamera(), FakeUsbHost(), phone = fake),
        )
        rt.updateSettings { it.copy(blend = it.blend.copy(mode = BlendMode.Mix)) }
        rt.setPhoneVisible(true)
        assertTrue(fake.running)
        fake.fail()
        assertFalse(fake.running)
        rt.setPhoneVisible(true) // back on the Live screen (or the app back in front)
        assertTrue("restarted after the failure", fake.running)
    }

    private fun mixOn(phone: PhoneFrameSource): CameraRuntime {
        val rt = CameraRuntime.installForTest(
            ApplicationProvider.getApplicationContext(),
            CameraRuntime.TestLink(SimCamera(), FakeUsbHost(), phone = phone, phoneRetryMs = 30),
        )
        rt.updateSettings { it.copy(blend = it.blend.copy(mode = BlendMode.Mix)) }
        rt.setPhoneVisible(true)
        return rt
    }

    /** Nothing else happens on the screen; the camera comes back by itself, and the app says so meanwhile. */
    @Test fun aFailedPhoneCameraIsTriedAgainByItself() {
        val fake = FakePhoneFrames()
        val rt = mixOn(fake)
        repeat(3) {
            fake.fail()
            assertTrue("said on screen", rt.phoneCamFailed.value)
            waitFor { fake.running }
        }
        assertTrue("until a picture comes", rt.phoneCamFailed.value)
        rt.onPhonePicture()
        assertFalse(rt.phoneCamFailed.value)
    }

    @Test fun noRetryOnceBlendIsOff() {
        val fake = FakePhoneFrames()
        val rt = mixOn(fake)
        fake.fail()
        rt.updateSettings { it.copy(blend = it.blend.copy(mode = BlendMode.Thermal)) }
        assertFalse(rt.phoneCamFailed.value)
        Thread.sleep(150)
        assertFalse(fake.running)
    }

    /** B-M5: the news of an old error comes after a new start: that camera still runs, so it must still be stopped. */
    @Test fun aLateErrorDoesNotHideARunningCamera() {
        val fake = FakePhoneFrames()
        val rt = mixOn(fake)
        rt.setPhoneVisible(false)
        rt.setPhoneVisible(true)
        fake.onFailed!!.invoke()
        assertFalse(rt.phoneCamFailed.value)
        rt.setPhoneVisible(false)
        assertFalse("left running", fake.running)
    }
}
