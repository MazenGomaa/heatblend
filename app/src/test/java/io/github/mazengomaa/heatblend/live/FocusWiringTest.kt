package io.github.mazengomaa.heatblend.live

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.blend.BlendMode
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.sim.FakePhoneFrames
import io.github.mazengomaa.heatblend.sim.SimApp
import io.github.mazengomaa.heatblend.sim.SimCamera
import io.github.mazengomaa.heatblend.usb.ConnState
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import java.io.ByteArrayOutputStream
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
 * The focus aid on the real app with a [SimCamera] (no sensor noise, so equal frames give equal scores): the tracker
 * runs on the render thread only while the Extras Focus tab is open, on the raw held frame (Freeze, Blend, Difference,
 * Smooth and rotation never change it), restarts on reconnect, and logs `focus` on open and close.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class FocusWiringTest {
    private val sim = SimCamera()
    private val host = FakeUsbHost()
    private val phone = FakePhoneFrames()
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

    /**
     * 8 px squares of 22 and 35 C, shifted right by [shift] px: plenty of edges in the scored middle. Without sensor
     * noise equal frames would read as a shutter, so the top-left pixel flickers by 0.5 C each frame (outside the area).
     */
    private fun checker(shift: Int = 0): SimCamera.Scene {
        var n = 0
        return SimCamera.Scene { x, y ->
            if (x == 0 && y == 0) {
                n++
                (22.0 + 0.5 * (n % 2)) to 0.95
            } else {
                (if (((x + shift) / 8 + y / 8) % 2 == 0) 35.0 else 22.0) to 0.95
            }
        }
    }

    private fun ui(f: () -> Unit) {
        compose.runOnUiThread(f)
        app.idle()
        compose.waitForIdle()
    }

    private fun start() {
        sim.noiseC = 0.0
        sim.scene = checker()
        app.startStreaming()
    }

    private fun openFocus() = ui { app.vm.panel = Panel.Extras; app.vm.extrasTab = ExtrasTab.Focus }

    private fun focus() = app.vm.focus.value

    private fun events(ev: String): List<String> {
        app.rt.log.flush()
        val text = ByteArrayOutputStream().also { app.rt.log.copyTo(it) }.toString(Charsets.UTF_8)
        return text.lines().filter { it.contains("\"ev\":\"$ev\"") }
    }

    @Test
    fun scoresOnlyWhileOpen() {
        start()
        app.frames(6)
        assertNull("closed: no score", focus())
        assertNull("closed: no edges", app.vm.focusEdges)
        openFocus()
        assertTrue(app.vm.focusOpen)
        app.frames(6)
        val s = focus()
        assertNotNull("open: scored", s)
        assertFalse("the checker has detail", s!!.flat)
        assertFalse("the best not passed yet", s.sharpest)
        assertTrue("its sharp edges are found all the same", app.vm.focusEdges!!.size > 100)
        ui { app.vm.extrasTab = ExtrasTab.Log }
        assertFalse(app.vm.focusOpen)
        assertNull("leaving the tab stops the scoring", focus())
        assertNull(app.vm.focusEdges)
        app.frames(4)
        assertNull(focus())
    }

    @Test
    fun resetButtonStartsAgain() {
        start()
        openFocus()
        app.frames(6)
        val before = focus()!!
        app.tap("Reset")
        app.frames(4)
        val after = focus()!!
        assertEquals(before.resets + 1, after.resets)
    }

    @Test
    fun frozenHoldsScore() {
        start()
        openFocus()
        app.frames(6)
        val before = focus()!!
        ui { app.vm.frozen = true }
        val updates = app.vm.focusUpdatesForTest
        sim.scene = checker(shift = 12) // a pan: would reset the best if a frame were scored
        repeat(10) { i ->
            app.frames(1)
            ui { app.vm.updateSettings { it.copy(showHot = i % 2 == 0) } } // a re-render of the held frame
        }
        val after = focus()!!
        assertEquals("no tracker update while frozen", updates, app.vm.focusUpdatesForTest)
        assertEquals(before.resets, after.resets)
        assertEquals(before.best, after.best, 0.0)
        assertEquals(before.sharpest, after.sharpest)
        ui { app.vm.frozen = false }
        app.frames(2)
        assertTrue("updates again after Freeze", app.vm.focusUpdatesForTest > updates)
    }

    @Test
    fun blendAndDifferenceDoNotChangeScore() {
        start()
        openFocus()
        app.frames(6)
        val thermal = focus()!!
        ui {
            app.vm.setBlend { it.copy(mode = BlendMode.Mix) }
            app.vm.updateSettings { it.copy(smoothing = 4) }
        }
        app.frames(6)
        assertEquals("blend Mix on", BlendMode.Mix, app.vm.settings.value.blend.mode)
        assertEquals("smooth 4x picture", W * 4, app.vm.bitmap.width)
        val smooth = focus()!!
        assertEquals(thermal.score, smooth.score, 0.0)
        assertEquals(thermal.resets, smooth.resets)
        ui { app.vm.setReference() } // Difference draws without Smooth: a separate step
        app.frames(6)
        assertNotNull("difference on", app.vm.diffRef)
        val diff = focus()!!
        assertEquals(thermal.score, diff.score, 0.0)
        assertEquals(thermal.resets, diff.resets)
    }

    @Test
    fun rotationDoesNotResetBest() {
        start()
        openFocus()
        app.frames(6)
        val before = focus()!!
        ui {
            app.vm.displayRotation = 1
            app.vm.updateSettings { it.copy(orientation = Orientation(2, true)) }
        }
        compose.activityRule.scenario.recreate()
        app.idle()
        compose.waitForIdle()
        app.frames(6)
        assertTrue(app.vm.focusOpen)
        val after = focus()!!
        assertEquals(before.resets, after.resets)
        assertEquals(before.best, after.best, 0.0)
    }

    @Test
    fun unplugResetsAndReplugStartsFresh() {
        start()
        openFocus()
        app.frames(6)
        val before = focus()!!
        sim.unplug()
        host.present = false
        app.rt.connection.onDetached()
        app.waitUntil("disconnected") { app.rt.connection.connState.value != ConnState.Streaming }
        app.idle(200)
        assertNull("unplugged: no score", focus())
        sim.replug()
        host.present = true
        app.vm.onAttachIntent()
        app.startStreaming()
        app.frames(30) // past the frames skipped after the shutter
        val after = focus()
        assertNotNull("scored again", after)
        assertTrue("the reconnect counts as a reset: ${before.resets} -> ${after!!.resets}", after.resets > before.resets)
        assertTrue(after.best > 0.0)
    }

    @Test
    fun logsOpenAndClose() {
        start()
        openFocus()
        app.frames(6)
        val best = focus()!!.best
        ui { app.vm.panel = Panel.None }
        val lines = events("focus")
        assertEquals(lines.joinToString("\n"), 2, lines.size)
        assertTrue(lines[0], lines[0].contains("\"open\":true"))
        assertTrue(lines[1], lines[1].contains("\"open\":false"))
        val logged = Regex("\"best\":([-0-9.eE]+)").find(lines[1])?.groupValues?.get(1)?.toDouble()
        assertNotNull("best is a number: ${lines[1]}", logged)
        assertEquals(best, logged!!, best * 1e-6)
        assertTrue(lines[1], lines[1].contains("\"resets\":0"))
        assertTrue(best > 0.0)
    }

    /** The log line that tells how focusing went. */
    @Test
    fun closeLogsWhyTheBestRestarted() {
        start()
        openFocus()
        app.frames(6)
        app.tap("Reset")
        app.frames(6)
        var n = 0
        sim.scene = SimCamera.Scene { x, y -> (if (y / 30 % 2 == 0) 35.0 else 22.0) + (if (x == 0 && y == 0) 0.5 * (n++ % 2) else 0.0) to 0.95 } // wide stripes: another scene
        app.frames(6)
        ui { app.vm.panel = Panel.None }
        val line = events("focus").last()
        assertTrue(line, line.contains("\"resets\":2"))
        assertTrue(line, line.contains("\"resetsScene\":1"))
        assertTrue(line, line.contains("\"resetsGain\":0"))
        assertTrue(line, line.contains("\"noiseFloor\":0.167"))
        assertTrue(line, Regex("\"score\":[0-9.]+").containsMatchIn(line))
        assertTrue(line, Regex("\"sceneDiff\":[0-9.]+").containsMatchIn(line))
    }

    @Test
    fun aClearDuringScoringDropsThePublish() {
        start()
        openFocus()
        app.frames(6)
        assertNotNull(focus())
        val updates = app.vm.focusUpdatesForTest
        // Between scoring and publishing a frame, Reset clears the score: that frame must not bring it back.
        val vm = app.vm // the hook runs on the render thread: no activity lookups there
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        vm.focusBeforePublishForTest = { vm.focusBeforePublishForTest = null; vm.resetFocus(); done.set(true) }
        val tick = vm.frameTick.value
        app.frames(1)
        // The picture's hand-off (frameTick) comes after the publish step of the same render pass.
        app.waitUntil("hook ran and its render pass ended") { done.get() && vm.frameTick.value > tick }
        assertEquals(updates + 1, app.vm.focusUpdatesForTest)
        assertNull("the stale score is dropped", focus())
        app.frames(2)
        assertNotNull("the next frames score again", focus())
    }
}
