package io.github.mazengomaa.heatblend.blend

import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.sim.FakePhoneFrames
import io.github.mazengomaa.heatblend.sim.SimCamera
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Start and stop must run in the order they were decided, even from two threads. */
@RunWith(RobolectricTestRunner::class)
class PhoneCamOrderTest {
    @After fun after() = CameraRuntime.uninstallForTest()

    /** A phone camera whose start() takes until [go], as opening a real one takes a while. */
    private class SlowStart(val inner: FakePhoneFrames) : PhoneFrameSource by inner {
        @Volatile override var running = false
        val starting = CountDownLatch(1)
        val go = CountDownLatch(1)
        override fun start() { starting.countDown(); go.await(); inner.start(); running = true }
        override fun stop() { inner.stop(); running = false }
    }

    @Test fun aStopDecidedAfterAStartRunsAfterIt() {
        val slow = SlowStart(FakePhoneFrames())
        val rt = CameraRuntime.installForTest(
            ApplicationProvider.getApplicationContext(), CameraRuntime.TestLink(SimCamera(), FakeUsbHost(), phone = slow),
        )
        rt.updateSettings { it.copy(blend = it.blend.copy(mode = BlendMode.Mix)) }
        val starter = Thread { rt.setPhoneVisible(true) }.also { it.start() }
        try {
            assertTrue("the start never came", slow.starting.await(30, TimeUnit.SECONDS)) // decided and under way
            val stopper = Thread { rt.setPhoneVisible(false) }.also { it.start() } // decides stop
            // The stop either waits for the start (right) or has already run (wrong): only then does the start go on.
            while (stopper.state != Thread.State.BLOCKED && stopper.isAlive) Thread.sleep(1)
            slow.go.countDown()
            stopper.join()
            starter.join()
        } finally {
            slow.go.countDown()
        }
        assertFalse("phone camera left running after the stop was decided", slow.running)
    }
}
