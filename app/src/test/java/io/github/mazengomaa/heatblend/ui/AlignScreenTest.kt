package io.github.mazengomaa.heatblend.ui

import android.os.SystemClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.blend.BlendGeometry
import io.github.mazengomaa.heatblend.blend.BlendMode
import io.github.mazengomaa.heatblend.blend.moveStep
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.core.BlendAlignment
import io.github.mazengomaa.heatblend.live.AlignView
import io.github.mazengomaa.heatblend.live.Screen
import io.github.mazengomaa.heatblend.live.SyncMeasure
import io.github.mazengomaa.heatblend.sim.FakePhoneFrames
import io.github.mazengomaa.heatblend.sim.SimApp
import io.github.mazengomaa.heatblend.sim.SimCamera
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Align screen's controls, touched as a finger does, through the running app. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class AlignScreenTest {
    private val sim = SimCamera()
    private val host = FakeUsbHost()
    private val phone = FakePhoneFrames(scale = 0.75, dx = 0.05, dy = -0.03)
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
    private val vm get() = app.vm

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

    /** Outlines to align on, as in A5SimTest. */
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

    private val a = BlendAlignment(scale = 0.7, dx = 0.0, dy = 0.0)

    private fun open(saved: BlendAlignment? = a) =
        ui { vm.setBlend { it.copy(mode = BlendMode.Mix, alignment = saved, syncMs = 90, opacity = 0.5) }; vm.screen = Screen.Align }

    private fun photoComes() {
        phone.shoot(sim.scene, SystemClock.elapsedRealtimeNanos() + 40_000_000L)
        app.frames(1)
        app.waitUntil("ready") { vm.alignReady }
        compose.waitForIdle()
    }

    /** Streaming, on Align, with a phone picture on screen. */
    private fun openReady(saved: BlendAlignment? = a) {
        sim.scene = room
        app.startStreaming()
        open(saved)
        photoComes()
    }

    private fun tapName(name: String) {
        compose.onNodeWithContentDescription(name).performClick()
        compose.waitForIdle()
    }

    private fun tap(text: String) {
        app.tap(text)
        app.idle()
        compose.waitForIdle()
    }

    private fun assertClose(what: String, e: BlendAlignment, got: BlendAlignment) {
        assertEquals("$what scale", e.scale, got.scale, 1e-6)
        assertEquals("$what dx", e.dx, got.dx, 1e-6)
        assertEquals("$what dy", e.dy, got.dy, 1e-6)
    }

    private fun centreOf(name: String): Offset = compose.onNodeWithContentDescription(name).fetchSemanticsNode().boundsInRoot.center
    private fun pictureCentre(): Offset = compose.onNodeWithTag(ALIGN_TAG).fetchSemanticsNode().boundsInRoot.center
    private fun px(dp: Float): Float = dp * compose.density.density
    private fun shown(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    /** Steps to the left since [from] (portrait, not mirrored). */
    private fun stepsLeft(from: BlendAlignment): Int = ((vm.alignNow.dx - from.dx) / (from.scale / 192)).roundToInt()

    private fun eachArrow(w: Int, h: Int, rotation: Int, mirrored: Boolean) {
        for ((name, right, down) in listOf(Triple("left", -1, 0), Triple("up", 0, -1), Triple("right", 1, 0), Triple("down", 0, 1))) {
            val before = BlendGeometry.forDisplay(vm.alignNow, rotation)
            tapName("Move photo $name")
            assertClose(name, moveStep(before, right, down, w, h, mirrored), BlendGeometry.forDisplay(vm.alignNow, rotation))
        }
    }

    @Test
    fun eachArrowMovesThePhotoItsWay() {
        openReady()
        eachArrow(192, 256, 0, mirrored = false)
        ui { vm.updateSettings { it.copy(orientation = it.orientation.copy(flipX = true)) } }
        eachArrow(192, 256, 0, mirrored = true)
        ui { vm.updateSettings { it.copy(orientation = it.orientation.copy(flipX = false)) } }
        RuntimeEnvironment.setQualifiers("w843dp-h374dp-land-xxhdpi")
        app.idle()
        compose.waitForIdle()
        eachArrow(256, 192, vm.displayRotation, mirrored = false)
    }

    /** TalkBack's double tap is an action, not a touch. */
    @Test
    fun anArrowWorksFromTalkBack() {
        openReady()
        compose.onNodeWithContentDescription("Move photo left").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals(1, stepsLeft(a))
    }

    @Test
    fun holdingRepeatsAndSlidingOffStops() {
        openReady()
        val arrow = compose.onNodeWithContentDescription("Move photo left")
        compose.mainClock.autoAdvance = false
        arrow.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1000)
        assertTrue("steps in 1 s: ${stepsLeft(a)}", stepsLeft(a) in 10..12)
        arrow.performTouchInput { moveBy(Offset(0f, px(100f))) }
        compose.mainClock.advanceTimeBy(100)
        val after = vm.alignNow
        compose.mainClock.advanceTimeBy(1000)
        assertEquals("no step after sliding off", after, vm.alignNow)
        arrow.performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals("letting go is no tap", after, vm.alignNow)
    }

    @Test
    fun aHoldIsNoExtraTap() {
        openReady()
        val arrow = compose.onNodeWithContentDescription("Move photo left")
        compose.mainClock.autoAdvance = false
        arrow.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1000)
        val held = vm.alignNow
        arrow.performTouchInput { up() }
        compose.mainClock.advanceTimeBy(1000)
        assertEquals(held, vm.alignNow)
    }

    @Test
    fun aSecondFingerStopsTheRepeat() {
        openReady()
        val arrow = centreOf("Move photo left")
        val other = pictureCentre()
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput { down(0, arrow) }
        compose.mainClock.advanceTimeBy(600)
        assertTrue("it repeats", stepsLeft(a) >= 3)
        compose.onRoot().performTouchInput { down(1, other) }
        compose.mainClock.advanceTimeBy(100)
        val held = vm.alignNow
        compose.mainClock.advanceTimeBy(1000)
        assertEquals("no step under two fingers", held, vm.alignNow)
        compose.onRoot().performTouchInput { repeat(10) { moveBy(1, Offset(px(10f), 0f)) } }
        compose.mainClock.advanceTimeBy(100)
        assertTrue("the pinch makes the photo larger: ${vm.alignNow}", vm.alignNow.scale < held.scale * 0.95)
        compose.onRoot().performTouchInput { up(0); up(1) }
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun nothingMovesWithoutAPhonePicture() {
        sim.scene = room
        app.startStreaming()
        open()
        assertTrue(shown("Waiting for the phone's picture…"))
        for (d in ARROWS) assertEquals(d, 0, compose.onAllNodesWithContentDescription(d).fetchSemanticsNodes().size)
        for (d in listOf("Smaller", "Larger")) compose.onNodeWithContentDescription(d).assertIsNotEnabled()
        compose.onNodeWithText("Auto-align").assertIsNotEnabled()
        tapName("Larger")
        dragFrom(pictureCentre(), 60f)
        assertEquals(a, vm.alignNow)
        for (t in listOf("Reset", "Sync", "Cancel", "Save")) compose.onNodeWithText(t).assertIsEnabled()
        photoComes()
        for (d in ARROWS + "Smaller" + "Larger") compose.onNodeWithContentDescription(d).assertIsEnabled()
        compose.onNodeWithText("Auto-align").assertIsEnabled()
        dragFrom(pictureCentre(), 60f)
        assertTrue(vm.alignNow != a)
    }

    private fun dragFrom(p: Offset, dp: Float) {
        compose.onRoot().performTouchInput {
            down(p)
            repeat(10) { moveBy(Offset(px(dp) / 10, 0f)) }
            up()
        }
        compose.waitForIdle()
    }

    @Test
    fun aDragFromAnArrowDragsThePhoto() {
        openReady()
        dragFrom(pictureCentre(), 60f)
        val fromCentre = vm.alignNow
        assertTrue("moved: $fromCentre", fromCentre.dx < -0.02)
        tap("Cancel")
        open()
        photoComes()
        dragFrom(centreOf("Move photo left"), 60f)
        assertClose("from the arrow", fromCentre, vm.alignNow)
    }

    @Test
    fun theSizeButtons() {
        openReady(saved = null)
        assertTrue(shown("100 %"))
        val before = vm.alignNow
        tapName("Larger")
        tapName("Larger")
        assertTrue(shown("102 %"))
        assertTrue("a larger photo is a smaller scale", vm.alignNow.scale < before.scale)
        tapName("Smaller")
        assertTrue(shown("101 %"))
        tap("Reset")
        assertTrue(shown("100 %"))
    }

    @Test
    fun thermalTurnsAligningOff() {
        openReady()
        tap("Thermal")
        assertEquals(AlignView.Thermal, vm.alignView)
        assertTrue(shown("Thermal only: choose Both or Photo to align."))
        for (d in ARROWS) assertEquals(d, 0, compose.onAllNodesWithContentDescription(d).fetchSemanticsNodes().size)
        for (d in listOf("Smaller", "Larger")) compose.onNodeWithContentDescription(d).assertIsNotEnabled()
        for (t in listOf("Auto-align", "Reset")) compose.onNodeWithText(t).assertIsNotEnabled()
        compose.onNodeWithTag(BLEND_SLIDER_TAG).assertIsNotEnabled()
        dragFrom(pictureCentre(), 60f)
        assertEquals(a, vm.alignNow)
        tap("Both")
        val arrow = compose.onNodeWithContentDescription("Move photo left")
        compose.mainClock.autoAdvance = false
        arrow.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(600)
        assertTrue(stepsLeft(a) >= 3)
        compose.runOnUiThread { vm.alignView = AlignView.Thermal }
        compose.mainClock.advanceTimeBy(100)
        val held = vm.alignNow
        compose.mainClock.advanceTimeBy(1000)
        assertEquals("the switch stops a held arrow", held, vm.alignNow)
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun theOpacityIsBlends() {
        openReady()
        compose.onNodeWithTag(BLEND_SLIDER_TAG).performSemanticsAction(SemanticsActions.SetProgress) { it(0.8f) }
        compose.waitForIdle()
        assertTrue(shown("Thermal 80 %"))
        tap("Photo")
        compose.onNodeWithTag(BLEND_SLIDER_TAG).assertIsNotEnabled()
        assertEquals(0.8, vm.settings.value.blend.opacity, 1e-9)
        tap("Cancel")
        assertEquals(0.8, vm.settings.value.blend.opacity, 1e-9)
    }

    @Test
    fun theSwitchDoesNotChangeBlend() {
        openReady()
        tap("Photo")
        tap("Save")
        assertEquals(Screen.Live, vm.screen)
        assertEquals(BlendMode.Mix, vm.settings.value.blend.mode)
    }

    private fun autoAlignAnswers(n: Int) {
        app.waitUntil("auto_align $n", 30_000) { events("auto_align").size == n }
        app.idle()
        compose.waitForIdle()
        assertTrue("found it: ${events("auto_align")}", "\"ok\":true" in events("auto_align").last())
    }

    @Test
    fun aLateAutoAlignIsDropped() {
        openReady()
        tap("Auto-align")
        compose.onNodeWithText("Auto-align").assertIsNotEnabled()
        assertTrue(shown("Aligning…"))
        tapName("Move photo left")
        val moved = vm.alignNow
        autoAlignAnswers(1)
        assertEquals("the hand wins", moved, vm.alignNow)
        assertTrue(shown(HINT))
        compose.onNodeWithText("Auto-align").assertIsEnabled()

        tap("Auto-align")
        autoAlignAnswers(2)
        assertEquals("left alone, it is applied", phone.scale, vm.alignNow.scale, 0.03)
        assertTrue(compose.onAllNodesWithText("Auto-aligned", substring = true).fetchSemanticsNodes().isNotEmpty())
        tapName("Move photo left")
        assertTrue("a move clears the answer", shown(HINT))

        tap("Auto-align")
        tap("Cancel")
        repeat(100) { app.idle(); Thread.sleep(20) } // the search runs on in real time
        assertEquals("cancelled", a, vm.settings.value.blend.alignment)
        assertEquals(a, vm.alignNow)
    }

    @Test
    fun closingTheSyncMenuKeepsMeasuring() {
        openReady()
        tap("Sync")
        tap("Measure sync")
        assertTrue(vm.syncMeasure is SyncMeasure.Recording)
        assertTrue("the menu says it", !shown(MEASURING))
        Espresso.pressBack()
        app.idle()
        compose.waitForIdle()
        assertEquals("closed", 0, compose.onAllNodes(isPopup()).fetchSemanticsNodes().size)
        assertEquals(Screen.Align, vm.screen)
        assertTrue(vm.syncMeasure is SyncMeasure.Recording)
        assertTrue(shown(MEASURING))
    }

    /** The menu closes when the phone is turned; the line must not think it is still open. */
    @Test
    fun turningWithTheSyncMenuOpenShowsTheMeasurement() {
        openReady()
        tap("Sync")
        tap("Measure sync")
        RuntimeEnvironment.setQualifiers("w843dp-h374dp-land-xxhdpi")
        app.idle()
        compose.waitForIdle()
        val open = compose.onAllNodes(isPopup()).fetchSemanticsNodes().isNotEmpty()
        assertEquals("the line says it exactly when the menu does not", !open, shown(MEASURING))
    }

    private companion object {
        val ARROWS = listOf("left", "up", "right", "down").map { "Move photo $it" }
        const val HINT = "Drag to move the photo, pinch to size it."
        const val MEASURING = "Measuring sync: wave a hand in front of both cameras."
    }
}
