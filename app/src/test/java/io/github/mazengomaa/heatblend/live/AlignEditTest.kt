package io.github.mazengomaa.heatblend.live

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.blend.BlendMode
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.core.BlendAlignment
import io.github.mazengomaa.heatblend.sim.FakePhoneFrames
import io.github.mazengomaa.heatblend.sim.SimApp
import io.github.mazengomaa.heatblend.sim.SimCamera
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import io.github.mazengomaa.heatblend.ui.ALIGN_TAG
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Align: what moves the photo, Reset, Save and Cancel do to the settings, through the running app. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class AlignEditTest {
    private val sim = SimCamera()
    private val host = FakeUsbHost()
    private val phone = FakePhoneFrames()
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            CameraRuntime.installForTest(
                ApplicationProvider.getApplicationContext(),
                CameraRuntime.TestLink(sim, host, FileCaptureStore(Files.createTempDirectory("captures").toFile()), phone = phone, phoneRetryMs = 20),
            )
        }

        override fun after() = CameraRuntime.uninstallForTest()
    }).around(compose)

    private val app by lazy { SimApp(compose, sim, host) }

    private fun ui(f: () -> Unit) {
        compose.runOnUiThread(f)
        app.idle()
        compose.waitForIdle()
    }

    private fun events(ev: String): List<String> {
        app.rt.log.flush()
        val text = ByteArrayOutputStream().also { app.rt.log.copyTo(it) }.toString(Charsets.UTF_8)
        return text.lines().filter { it.contains("\"ev\":\"$ev\"") }
    }

    private val a = BlendAlignment(scale = 0.8, dx = 0.2, dy = 0.0)
    private val blend get() = app.vm.settings.value.blend

    /** The Align screen over Mix, with [saved] as the alignment in use. */
    private fun openAlign(saved: BlendAlignment? = null) =
        ui { app.vm.setBlend { it.copy(mode = BlendMode.Mix, alignment = saved, syncMs = 90) }; app.vm.screen = Screen.Align }

    /** The same with a phone picture on screen, without which nothing can be moved. */
    private fun openAlignReady(saved: BlendAlignment? = null) {
        app.startStreaming()
        openAlign(saved)
        frameWithPhone()
        app.waitUntil("ready") { app.vm.alignReady }
        compose.waitForIdle()
    }

    private fun drag(dx: Float, dy: Float) {
        compose.onNodeWithTag(ALIGN_TAG).performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(dx / 10, dy / 10)) }
            up()
        }
        compose.waitForIdle()
    }

    private fun turn(qualifiers: String) {
        RuntimeEnvironment.setQualifiers(qualifiers)
        app.idle()
        compose.waitForIdle()
    }

    private fun tap(text: String) {
        app.tap(text)
        app.idle()
    }

    private fun back() = ui { compose.activity.onBackPressedDispatcher.onBackPressed() }

    private fun saved(): BlendAlignment? {
        tap("Save")
        assertEquals(Screen.Live, app.vm.screen)
        return blend.alignment
    }

    @Test
    fun resetThenCancelKeepsTheSavedOne() {
        for (leave in listOf({ tap("Cancel") }, ::back)) {
            openAlign(a)
            tap("Reset")
            assertEquals("shown: the default", 0.0, app.vm.alignNow.dx, 1e-9)
            assertEquals("nothing deleted yet", a, blend.alignment)
            leave()
            assertEquals(Screen.Live, app.vm.screen)
            assertEquals(a, blend.alignment)
        }
        assertTrue(events("align_saved").isEmpty())
    }

    @Test
    fun resetThenSaveIsTheDefault() {
        openAlign(a)
        tap("Reset")
        assertNull(saved())
        assertTrue("\"source\":\"reset\"" in events("align_saved").last())
    }

    /** The drags after Reset edited a state no longer shown, so Save stored the default without them. */
    @Test
    fun resetThenMoveIsSaved() {
        openAlignReady(a)
        tap("Reset")
        drag(200f, 0f)
        val s = saved()!!
        assertTrue("moved from the default's 0 by the drag: $s", s.dx < -0.02)
        assertTrue("\"source\":\"manual\"" in events("align_saved").last())
    }

    /** With nothing saved, Reset left the dragged photo where it was, and Save stored it. */
    @Test
    fun resetWithNothingSavedDropsTheDrags() {
        openAlignReady()
        drag(200f, 0f)
        tap("Reset")
        assertEquals(0.0, app.vm.alignNow.dx, 1e-9)
        assertNull(saved())
    }

    /** No phone picture comes in this test: Save must not replace the saved alignment then either. */
    @Test
    fun saveWithoutAChangeChangesNothing() {
        for (before in listOf(a, null)) {
            openAlign(before)
            assertFalse(app.vm.alignReady)
            assertEquals(before, saved())
        }
        assertTrue(events("align_saved").isEmpty())
    }

    @Test
    fun cancelledDragsAreGone() {
        openAlignReady(a)
        drag(200f, 0f)
        assertTrue(app.vm.alignNow != a)
        tap("Cancel")
        assertEquals(a, blend.alignment)
        ui { app.vm.screen = Screen.Align }
        assertEquals(a, app.vm.alignNow)
    }

    @Test
    fun cancelPutsTheSyncBack() {
        val bySlider = { app.vm.previewBlend { it.copy(syncMs = 150) } }
        val byApply = { app.vm.syncMeasure = SyncMeasure.Measured(150, 0.9); app.vm.finishSync(true) }
        for (change in listOf(bySlider, byApply)) for ((button, sync) in listOf("Cancel" to 90, "Save" to 150)) {
            openAlign()
            ui { app.vm.setBlend { it.copy(opacity = 0.5) } }
            ui { change(); app.vm.previewBlend { it.copy(opacity = 0.8) } }
            assertEquals(150, blend.syncMs)
            tap(button)
            assertEquals(button, sync, blend.syncMs)
            assertEquals("the opacity is Blend's", 0.8, blend.opacity, 1e-9)
            val logged = events("blend").last()
            assertTrue("saved too: $logged", "\"syncMs\":$sync" in logged && "\"opacity\":0.8" in logged)
        }
    }

    @Test
    fun cancelEndsASyncMeasurement() {
        app.startStreaming()
        openAlign()
        ui { app.vm.measureSync() }
        assertTrue(app.vm.syncMeasure is SyncMeasure.Recording)
        ui { app.vm.cancelAlign() }
        assertEquals(SyncMeasure.Idle, app.vm.syncMeasure)
        app.idle(20_000) // past the 5 s it measures and its own timeout
        assertEquals("no later result", SyncMeasure.Idle, app.vm.syncMeasure)
    }

    /** One thermal frame, with a phone picture of the same moment. */
    private fun frameWithPhone() {
        phone.shoot(sim.scene, SystemClock.elapsedRealtimeNanos() + 40_000_000L)
        app.frames(1)
    }

    @Test
    fun readyOnlyWithAPhonePicture() {
        app.startStreaming()
        openAlign()
        app.frames(2)
        assertFalse("no phone picture yet", app.vm.alignReady)
        frameWithPhone()
        app.waitUntil("ready") { app.vm.alignReady }
        phone.frames.clear()
        app.frames(1)
        app.waitUntil("a frame without a photo") { app.vm.photo == null }
        assertTrue("one missing photo does not matter", app.vm.alignReady)
        ui { phone.fail() }
        app.waitUntil("not ready after the failure") { !app.vm.alignReady }
        app.waitUntil("tried again") { phone.running }
        frameWithPhone()
        app.waitUntil("ready again") { app.vm.alignReady }
        // Opened again with the photo still on screen: ready at once; with none: not.
        ui { app.vm.cancelAlign() }
        ui { app.vm.screen = Screen.Align }
        assertTrue(app.vm.alignReady)
        phone.frames.clear()
        app.frames(1)
        app.waitUntil("no photo") { app.vm.photo == null }
        ui { app.vm.cancelAlign() }
        ui { app.vm.screen = Screen.Align }
        assertFalse(app.vm.alignReady)
    }

    @Test
    fun turningKeepsTheEdit() {
        openAlignReady(a)
        drag(200f, 0f)
        val moved = app.vm.alignNow
        assertTrue(moved != a)
        ui { app.vm.alignView = AlignView.Thermal; app.vm.previewBlend { it.copy(syncMs = 150) } }
        turn("w843dp-h374dp-land-xxhdpi")
        assertEquals(moved, app.vm.alignNow)
        assertEquals(AlignView.Thermal, app.vm.alignView)
        assertEquals(150, blend.syncMs)
        tap("Cancel")
        assertEquals(a, blend.alignment)
        assertEquals(90, blend.syncMs)
        ui { app.vm.screen = Screen.Align }
        assertEquals("opens on Both", AlignView.Both, app.vm.alignView)
    }

    /** The alignment has no distance any more, so the log has none either. */
    @Test
    fun theLogHasNoDistance() {
        openAlign()
        ui { app.vm.moveAlign(BlendAlignment(0.8, 0.02, 0.0)); app.vm.saveAlign() }
        assertTrue("distance" !in events("blend").last())
        val saved = events("align_saved").last()
        assertTrue(saved, "\"source\":\"manual\"" in saved && "\"dx\":0.02" in saved)
        assertTrue(saved, "arallax" !in saved && "istance" !in saved)
    }

    /** On a flipped picture the photo follows the finger too, so the unmirrored offset goes the other way. */
    @Test
    fun aDragOnAFlippedPictureFollowsTheFinger() {
        ui { app.vm.updateSettings { it.copy(orientation = it.orientation.copy(flipX = true)) } }
        openAlignReady()
        drag(200f, 0f)
        assertTrue(saved()!!.dx > 0.02)
    }
}
