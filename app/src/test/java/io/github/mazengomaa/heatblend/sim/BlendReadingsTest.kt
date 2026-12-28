package io.github.mazengomaa.heatblend.sim

import android.os.SystemClock
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.blend.BlendMode
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import java.nio.file.Files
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

/**
 * Blend on the real app with a [SimCamera] and [FakePhoneFrames]: the blend modes never change a reading (the panel
 * readings of the same frozen frame are identical in Thermal, Mix, Photo and PiP), the phone camera runs only in a
 * blend mode, every fresh picture gets the phone frame taken syncMs before it, and the Raw switch is hidden in Mix
 * and Photo.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class BlendReadingsTest {
    private val sim = SimCamera()
    private val host = FakeUsbHost()
    private val dir = Files.createTempDirectory("captures").toFile()
    private val phone = FakePhoneFrames(scale = 0.8, dx = 0.03, dy = -0.02)
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            CameraRuntime.installForTest(
                ApplicationProvider.getApplicationContext(),
                CameraRuntime.TestLink(sim, host, FileCaptureStore(dir), phone = phone),
            )
        }

        override fun after() = CameraRuntime.uninstallForTest()
    }).around(compose)

    private val app by lazy { SimApp(compose, sim, host) }

    /** A warm round object on a room wall, with a cold corner: hot, cold and centre all differ. */
    private val scene = SimCamera.Scene { x, y ->
        val dx = x - 128; val dy = y - 96
        when {
            dx * dx + dy * dy <= 30 * 30 -> 45.0 to 0.95
            x < 30 && y < 30 -> 12.0 to 0.95
            else -> 22.0 to 0.95
        }
    }

    /** [n] frames, each with a phone picture of the same scene taken [FakePhoneFrames.latencyNs] before it arrives. */
    private fun framesWithPhone(n: Int) = repeat(n) {
        if (phone.running) phone.shoot(scene, SystemClock.elapsedRealtimeNanos() + 40_000_000L) // arrival: after SimApp's 40 ms
        app.frames(1)
    }

    private fun setMode(m: BlendMode) {
        compose.runOnUiThread { app.vm.setBlend { it.copy(mode = m) } }
        app.idle()
        compose.waitForIdle()
    }

    @Test
    fun blendModesGiveTheSameReadingsAsThermal() {
        sim.scene = scene
        app.startStreaming()
        assertFalse("no phone camera in Thermal", phone.running)
        setMode(BlendMode.Mix)
        assertTrue("phone camera on in Mix", phone.running)
        framesWithPhone(3)
        compose.runOnUiThread { app.vm.frozen = true }
        app.idle()
        val tick0 = app.vm.frameTick.value
        setMode(BlendMode.Thermal)
        app.waitUntil("thermal re-render") { app.vm.frameTick.value != tick0 }
        val thermal = app.vm.panelReadings
        assertNotNull(thermal)
        for (m in listOf(BlendMode.Mix, BlendMode.Photo, BlendMode.PiP)) {
            val tick = app.vm.frameTick.value
            setMode(m)
            app.waitUntil("re-render in $m") { app.vm.frameTick.value != tick }
            assertEquals("readings in $m", thermal, app.vm.panelReadings)
            assertNotNull("photo in $m", app.vm.photo)
        }
    }

    @Test
    fun everyFreshPictureGetsItsPhoneFrame() {
        sim.scene = scene
        app.startStreaming()
        setMode(BlendMode.Mix)
        framesWithPhone(5)
        assertNotNull(app.vm.photo)
        assertEquals(phone.width, app.vm.photo!!.width)
        // The pair is the phone frame taken syncMs (90 ms, the fake's latency) before the thermal frame arrived.
        assertEquals(app.rt.session.let { s -> val t = LongArray(1); s.snapshotThermalTimed(ShortArray(256 * 192), t); t[0] } - 90_000_000L,
            app.vm.photoTimeForTest())
        setMode(BlendMode.Thermal)
        assertFalse("phone camera off in Thermal", phone.running)
    }

    /** B-M9: Mix without a phone picture draws the thermal picture alone, and the sidecar must say the same. */
    @Test
    fun theSidecarNamesABlendOnlyWhenAPhotoWasDrawn() {
        sim.scene = scene
        app.startStreaming()
        setMode(BlendMode.Mix)
        app.frames(3) // the phone camera gives nothing
        assertEquals(null, app.vm.photo)
        assertEquals(null, photoMeta().blend)
        framesWithPhone(3)
        assertEquals("Mix", photoMeta().blend?.mode)
    }

    private fun photoMeta(): io.github.mazengomaa.heatblend.core.CaptureMeta {
        app.vm.captureMessage = null
        compose.runOnUiThread { app.vm.takePhoto(io.github.mazengomaa.heatblend.core.Orientation.DEFAULT) }
        app.waitUntil("photo saved") { app.vm.captureMessage?.startsWith("Saved ") == true }
        val stem = app.vm.captureMessage!!.removePrefix("Saved ")
        return io.github.mazengomaa.heatblend.core.parseCaptureMeta(java.io.File(dir, "$stem.json").readText())
    }

    @Test
    fun rawSwitchHiddenInMixAndPhoto() {
        assertTrue(app.vm.rawAllowed)
        setMode(BlendMode.Mix); assertFalse(app.vm.rawAllowed)
        setMode(BlendMode.Photo); assertFalse(app.vm.rawAllowed)
        setMode(BlendMode.PiP); assertTrue(app.vm.rawAllowed)
        setMode(BlendMode.Thermal); assertTrue(app.vm.rawAllowed)
        assertNull(app.vm.photo)
    }

    /** The alignment is fixed: what the phone focuses on does not move the photo. */
    @Test
    fun theFocusDistanceDoesNotMoveThePhoto() {
        sim.scene = scene
        app.startStreaming()
        setMode(BlendMode.Mix)
        phone.focusDistanceM.value = 1.5
        framesWithPhone(3)
        fun alignment() = app.vm.alignmentOf(app.vm.settings.value.blend, app.vm.phoneInfo.value)
        val before = alignment()
        phone.focusDistanceM.value = 0.3
        framesWithPhone(2)
        assertEquals(before, alignment())
    }
}
