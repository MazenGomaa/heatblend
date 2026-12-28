package io.github.mazengomaa.heatblend.ui

import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.RangeMode
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.live.Panel
import io.github.mazengomaa.heatblend.sim.SimApp
import io.github.mazengomaa.heatblend.sim.SimCamera
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import java.nio.file.Files
import org.junit.Assert.assertEquals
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

/** The Range panel of layout 3c: three fixed lines, the third dead in Auto and following the picture. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class RangePanelTest {
    private val sim = SimCamera()
    private val host = FakeUsbHost()
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            CameraRuntime.installForTest(
                ApplicationProvider.getApplicationContext(),
                CameraRuntime.TestLink(sim, host, FileCaptureStore(Files.createTempDirectory("captures").toFile())),
            )
        }

        override fun after() = CameraRuntime.uninstallForTest()
    }).around(compose)

    private val app by lazy { SimApp(compose, sim, host) }
    private val vm get() = app.vm
    private val steps = listOf("From down", "From up", "To down", "To up")
    private val handles = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)

    private fun ui(f: () -> Unit) {
        compose.runOnUiThread(f)
        app.idle()
        compose.waitForIdle()
    }

    private fun openStreaming() {
        app.startStreaming()
        ui { vm.panel = Panel.Range }
    }

    private fun node(description: String) = compose.onNodeWithContentDescription(description)

    /** The next picture's range (the test emits no frame meanwhile, so it stays). */
    private fun picture(lo: Double, hi: Double) = ui {
        vm.showStill(IntArray(W * H), vm.panelReadings!!.copy(lockRange = RangeMode.Manual(lo, hi), coldC = lo, hotC = hi))
    }

    private fun manual() = vm.settings.value.rangeMode as RangeMode.Manual

    private fun handleInfo(): List<ProgressBarRangeInfo> =
        compose.onAllNodes(handles).fetchSemanticsNodes().map { it.config[SemanticsProperties.ProgressBarRangeInfo] }

    @Test
    fun thereIsNoLock() {
        openStreaming()
        for (t in listOf("Lock", "Lock current")) assertTrue(compose.onAllNodesWithText(t).fetchSemanticsNodes().isEmpty())
        node("Colours Manual").assertExists()
    }

    @Test
    fun inAutoTheThirdLineIsDead() {
        openStreaming()
        picture(23.3, 29.7)
        for (d in steps + "From 23.3" + "To 29.7") node(d).assertIsNotEnabled().performClick()
        assertEquals(2, handleInfo().size)
        for (i in 0..1) compose.onAllNodes(handles)[i].assertIsNotEnabled()
        compose.onNodeWithTag(RANGE_SLIDER_TAG).performTouchInput { swipeRight() }
        compose.onNodeWithTag(RANGE_SLIDER_TAG).performTouchInput { swipeLeft() }
        app.idle()
        compose.waitForIdle()
        assertEquals(RangeMode.Auto, vm.settings.value.rangeMode)
        assertNull(vm.rangePreview)
        assertTrue("no keypad", compose.onAllNodesWithText("Done").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun inAutoTheNumbersFollowThePicture() {
        openStreaming()
        picture(23.3, 29.7)
        node("From 23.3").assertExists()
        node("To 29.7").assertExists()
        picture(10.0, 60.0)
        node("From 10.0").assertExists()
        node("To 60.0").assertExists()
        ui { vm.updateSettings { it.copy(unit = TempUnit.F) } }
        picture(10.0, 60.0)
        node("From 50.0").assertExists()
        node("To 140.0").assertExists()
    }

    /** An over-range end is never a number (hard rule): as on the colour bar. */
    @Test
    fun inAutoAnOverRangeEndSaysSo() {
        openStreaming()
        ui {
            vm.showStill(
                IntArray(W * H),
                vm.panelReadings!!.copy(lockRange = RangeMode.Manual(23.3, 185.1), coldC = 23.3, hotC = 185.1, loText = "23.3 C", hiText = ">185 C"),
            )
        }
        node("From 23.3").assertExists()
        node("To >185").assertExists()
    }

    @Test
    fun manualStartsAtTheRangeOnScreen() {
        openStreaming()
        picture(23.3, 29.7)
        node("Colours Manual").performClick()
        compose.waitForIdle()
        assertEquals(RangeMode.Manual(23.3, 29.7), manual())
        node("Colours Manual").assertIsSelected()
        val h = handleInfo()
        assertEquals(listOf(23.3f, 29.7f), h.map { it.current })
        // The first handle's range starts at the track's start, the second's ends at its end.
        assertTrue("$h", h[0].range.start < 23.3f && h[1].range.endInclusive > 29.7f)
    }

    @Test
    fun aDragShowsAtOnceAndIsSavedAtItsEnd() {
        openStreaming()
        picture(23.3, 29.7)
        node("Colours Manual").performClick()
        compose.waitForIdle()
        val slider = compose.onNodeWithTag(RANGE_SLIDER_TAG)
        slider.performTouchInput {
            down(centerLeft)
            moveBy(androidx.compose.ui.geometry.Offset(viewConfiguration.touchSlop + 1f, 0f))
            moveBy(androidx.compose.ui.geometry.Offset(width * 0.3f, 0f))
        }
        compose.waitForIdle()
        assertTrue("drawn while dragging", vm.rangePreview != null)
        assertEquals("not saved yet", RangeMode.Manual(23.3, 29.7), manual())
        slider.performTouchInput { up() }
        compose.waitForIdle()
        assertNull(vm.rangePreview)
        assertTrue("${manual()}", manual() != RangeMode.Manual(23.3, 29.7))
        assertEquals(29.7, manual().hiC, 1e-6)
    }

    @Test
    fun stepsAndKeypadChangeManual() {
        openStreaming()
        ui { vm.updateSettings { it.copy(rangeMode = RangeMode.Manual(23.3, 29.7)) } }
        node("From up").assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(23.8, manual().loC, 1e-6)
        node("To down").performClick()
        compose.waitForIdle()
        assertEquals(29.2, manual().hiC, 1e-6)
        node("From 23.8").performClick()
        compose.waitForIdle()
        app.type("20")
        assertEquals(20.0, manual().loC, 1e-6)
        node("From 20.0").assertExists()
    }

    @Test
    fun nothingMovesBetweenAutoAndManual() {
        openStreaming()
        picture(23.3, 29.7)
        val parts = listOf("Camera Auto", "Colours Auto", "Colours Manual", "From 23.3", "To 29.7") + steps
        fun bounds() = parts.map { node(it).fetchSemanticsNode().boundsInRoot }
        val auto = bounds()
        node("Colours Manual").performClick()
        compose.waitForIdle()
        assertEquals(auto, bounds())
    }

    @Test
    fun manualBeforeTheFirstPictureSaysWhyInTheThirdLine() {
        ui { vm.panel = Panel.Range }
        node("From –").assertIsNotEnabled()
        val top = node("Colours Manual").fetchSemanticsNode().boundsInRoot
        node("Colours Manual").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(NO_PICTURE_YET).assertExists()
        assertEquals(top, node("Colours Manual").fetchSemanticsNode().boundsInRoot)
        assertEquals(RangeMode.Auto, vm.settings.value.rangeMode)
    }

    private fun shows(text: String) =
        compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    @Test
    @Config(sdk = [34], qualifiers = "w952dp-h444dp-land-xxhdpi")
    fun sidewaysExplainsTheCameraRanges() {
        openStreaming()
        assertTrue(shows("Normal −20…150 C, High to ~550 C"))
        assertTrue(shows("Now Normal; switches by itself above 135 C and back below 125 C"))
        ui { vm.updateSettings { it.copy(unit = TempUnit.F) } }
        assertTrue(shows("Normal −4…302 F, High to ~1020 F"))
        assertTrue(shows("above 275 F and back below 257 F"))
    }

    @Test
    fun uprightHasNoExplainingTexts() {
        openStreaming()
        assertTrue(!shows("High to ~") && !shows("switches by itself"))
    }

    @Test
    fun theShutterMenuHoldsShutterAndHold() {
        openStreaming()
        node("Shutter").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Shutter now").assertIsEnabled()
        compose.onNodeWithText(holdLabel(null)).assertIsEnabled()
        assertTrue(compose.onAllNodesWithText(SHUTTER_NO_CAMERA).fetchSemanticsNodes().isEmpty())
    }
}
