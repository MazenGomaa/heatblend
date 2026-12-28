package io.github.mazengomaa.heatblend.sim

import android.os.SystemClock
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.blend.BlendGeometry
import io.github.mazengomaa.heatblend.blend.BlendMode
import io.github.mazengomaa.heatblend.blend.EdgeAlign
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.RangeLock
import io.github.mazengomaa.heatblend.live.DIFF_CLEARED_CONNECT
import io.github.mazengomaa.heatblend.live.Panel
import io.github.mazengomaa.heatblend.live.Screen
import io.github.mazengomaa.heatblend.live.SyncMeasure
import io.github.mazengomaa.heatblend.usb.ConnState
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What stays with a frozen picture, what follows the camera, and when Measure sync ends. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class HeldPictureTest {
    private val sim = SimCamera(shutterRefusedFrames = 0)
    private val host = FakeUsbHost()
    private val phone = FakePhoneFrames(scale = 0.75, dx = 0.05, dy = -0.03)
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            CameraRuntime.installForTest(
                ApplicationProvider.getApplicationContext(),
                CameraRuntime.TestLink(sim, host, FileCaptureStore(Files.createTempDirectory("captures").toFile()), phone = phone),
            )
        }

        override fun after() = CameraRuntime.uninstallForTest()
    }).around(compose)

    private val app by lazy { SimApp(compose, sim, host) }
    private val vm get() = app.vm

    private fun ui(f: () -> Unit) {
        compose.runOnUiThread(f)
        app.idle()
        compose.waitForIdle()
    }

    private fun unplug() {
        sim.unplug()
        app.waitUntil("unplugged") { vm.connState.value is ConnState.Disconnected }
    }

    private fun replug() {
        sim.replug()
        ui { vm.connect() }
        app.waitUntil("connecting") { vm.connState.value == ConnState.Connecting }
        app.idle(40)
        sim.emit()
        app.waitUntil("streaming again") { vm.connState.value == ConnState.Streaming }
    }

    private fun flatten() {
        ui { app.rt.flatten.flatten(Gain.HIGH, ShortArray(256 * 192) { ((22 + 273.15) * 64).toInt().toShort() }) }
        app.frames(2)
        assertTrue("flat", vm.status.flat)
    }

    @Test
    fun aFrozenPictureKeepsItsFlattenAndReferenceThroughAReconnect() {
        app.startStreaming()
        flatten()
        ui { vm.setReference() }
        app.waitUntil("reference") { vm.diffRef != null }
        ui { vm.frozen = true }
        unplug()
        replug()
        app.frames(3)
        ui { vm.updateSettings { it.copy(showHot = !it.showHot) } } // draws the frozen picture again
        app.idle(40)
        app.waitUntil("drawn again with both") { vm.status.flat && vm.status.diff }
        assertNotNull(vm.diffRef)
        ui { vm.frozen = false }
        assertNull("the reference goes on unfreeze", vm.diffRef)
        assertEquals(DIFF_CLEARED_CONNECT, vm.captureMessage)
        app.frames(26)
        app.shutter()
        app.frames(5)
        assertFalse("the new stream is not flat", vm.status.flat)
    }

    @Test
    fun aFrozenPictureKeepsItsReferenceThroughARangeSwitch() {
        app.startStreaming()
        ui { vm.setReference() }
        app.waitUntil("reference") { vm.diffRef != null }
        ui { vm.frozen = true }
        ui { vm.setRangeLock(RangeLock.High) }
        app.waitUntil("LOW gain") { app.rt.connection.gain.value == Gain.LOW }
        app.frames(3)
        assertNotNull(vm.diffRef)
        ui { vm.frozen = false }
        assertNull(vm.diffRef)
    }

    @Test
    fun theUsersClearStillTakesTheFlattenFromAFrozenPicture() {
        app.startStreaming()
        flatten()
        ui { vm.frozen = true }
        ui { vm.clearFlatten() }
        app.waitUntil("not flat") { !vm.status.flat }
    }

    @Test
    fun theShutterHoldFollowsTheCameraWhileFrozen() {
        app.startStreaming()
        ui { vm.frozen = true }
        ui { vm.setShutterHold(true) }
        app.waitUntil("held") { sim.autoShutter == 0 }
        app.frames(2)
        app.waitUntil("shown") { vm.status.shutterHeldS != null }
        val first = vm.status.shutterHeldS!!
        app.waitUntil("counts down") { app.frames(1); vm.status.shutterHeldS!! < first } // the hold runs on real time
        ui { vm.setShutterHold(false) }
        app.waitUntil("released") { sim.autoShutter == 1 }
        app.frames(2)
        app.waitUntil("gone") { vm.status.shutterHeldS == null }
        assertTrue(vm.status.frozen)
    }

    @Test
    fun calibrateCanUnfreezeThePicture() {
        app.startStreaming()
        ui { vm.frozen = true; vm.panel = Panel.Calibrate }
        app.tap("Unfreeze")
        assertFalse(vm.frozen)
    }

    private val room = SimCamera.Scene { x, y ->
        val dx = x - 150; val dy = y - 90
        when {
            dx * dx + dy * dy <= 28 * 28 -> 48.0 to 0.95
            x in 20..90 && y in 120..175 -> 36.0 to 0.95
            x in 180..240 && y in 15..60 -> 12.0 to 0.95
            x in 40..70 && y in 20..50 -> 41.0 to 0.95
            else -> 21.0 to 0.95
        }
    }

    private fun framesWithPhone(n: Int) = repeat(n) {
        if (phone.running) phone.shoot(sim.scene, SystemClock.elapsedRealtimeNanos() + 40_000_000L)
        app.frames(1)
    }

    private fun startBlend() {
        sim.scene = room
        app.startStreaming()
        ui { vm.setBlend { it.copy(mode = BlendMode.Mix) } }
        framesWithPhone(5)
        assertNotNull(vm.photo)
    }

    @Test
    fun autoAlignUsesTheFrozenFrame() {
        startBlend()
        ui { vm.frozen = true }
        sim.scene = SimCamera.Scene { _, _ -> 22.0 to 0.95 } // the camera looks at a wall now
        app.frames(5)
        val start = BlendGeometry.forDisplay(vm.alignmentOf(vm.settings.value.blend, vm.phoneInfo.value), 0)
        val model = vm // the test rule's activity can only be asked for on this thread
        val found = CoroutineScope(Dispatchers.Default).async { model.autoAlign(Orientation.DEFAULT, 0, start) }
        app.waitUntil("aligned", 20_000) { found.isCompleted }
        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        val r = found.getCompleted()
        assertTrue("got $r", r is EdgeAlign.Result.Ok)
        assertEquals(phone.scale, (r as EdgeAlign.Result.Ok).alignment.scale, 0.03)
    }

    private fun failed() = (vm.syncMeasure as? SyncMeasure.Failed)?.reason

    @Test
    fun measureSyncEndsOnFreezeUnplugAndCancel() {
        startBlend()
        ui { vm.measureSync() }
        framesWithPhone(3)
        assertTrue(vm.syncMeasure is SyncMeasure.Recording)
        ui { vm.frozen = true }
        assertEquals(SyncMeasure.FROZEN, failed())
        ui { vm.measureSync() } // cannot start while frozen
        assertEquals(SyncMeasure.FROZEN, failed())
        ui { vm.frozen = false }

        ui { vm.measureSync() }
        framesWithPhone(3)
        ui { vm.finishSync(false) }
        assertEquals(SyncMeasure.Idle, vm.syncMeasure)
        app.idle(8_000)
        assertEquals("no late message", SyncMeasure.Idle, vm.syncMeasure)

        framesWithPhone(2)
        ui { vm.measureSync() }
        assertTrue(vm.syncMeasure is SyncMeasure.Recording)
        unplug()
        app.idle()
        assertEquals(SyncMeasure.NO_CAMERA, failed())
    }

    @Test
    fun measureSyncGivesUpWhenNoPictureIsDrawn() {
        startBlend()
        ui { vm.measureSync() }
        ui { vm.screen = Screen.Settings } // nothing is drawn there
        app.idle(6_900)
        assertTrue(vm.syncMeasure is SyncMeasure.Recording)
        app.idle(200)
        assertEquals(SyncMeasure.TIMEOUT, failed())
    }

    @Test
    fun theSettlingClockRunsBehindSettings() {
        app.startStreaming()
        ui { vm.screen = Screen.Settings }
        unplug()
        replug()
        app.frames(3)
        app.idle(46_000) // longer than the 45 s of settling, all behind Settings
        ui { vm.screen = Screen.Live }
        app.frames(3)
        app.waitUntil("a live picture") { !vm.status.blank }
        assertFalse(vm.status.settling)
    }
}
