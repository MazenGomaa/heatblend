package io.github.mazengomaa.heatblend.ui

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.core.FocusState
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.live.ExtrasTab
import io.github.mazengomaa.heatblend.live.LOG_CENTRE
import io.github.mazengomaa.heatblend.live.LOG_COLD
import io.github.mazengomaa.heatblend.live.LOG_DELTA
import io.github.mazengomaa.heatblend.live.LOG_HOT
import io.github.mazengomaa.heatblend.live.LOG_TOOL
import io.github.mazengomaa.heatblend.live.Panel
import io.github.mazengomaa.heatblend.sim.SimApp
import io.github.mazengomaa.heatblend.sim.SimCamera
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import java.nio.file.Files
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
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
 * Extras in layout 3c. Log before a log: markers at one tap, tools in a menu, the interval bar and what will be logged.
 * Difference: when the reference was taken and the colour range. Focus: state, % and Reset on one line, the bar.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class ExtrasPanelTest {
    private val sim = SimCamera()
    private val host = FakeUsbHost()
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val files = FileCaptureStore(Files.createTempDirectory("captures").toFile())
            CameraRuntime.installForTest(ApplicationProvider.getApplicationContext(), CameraRuntime.TestLink(sim, host, files))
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

    private fun open() = ui { vm.panel = Panel.Extras; vm.extrasTab = ExtrasTab.Log }

    private fun box(name: String) = compose.onNode(hasText(name) and isToggleable())

    private fun toolsMenu() = compose.onNodeWithContentDescription("Tools to record")

    @Test
    fun hotColdCentreAreOneTap() {
        open()
        for ((name, key) in listOf("Hot" to LOG_HOT, "Cold" to LOG_COLD, "Centre" to LOG_CENTRE)) {
            box(name).assertIsOn().performClick()
            box(name).assertIsOff()
            assertEquals(setOf(LOG_HOT, LOG_COLD, LOG_CENTRE) - key, vm.logPicks)
            box(name).performClick()
            box(name).assertIsOn()
        }
        assertEquals(setOf(LOG_HOT, LOG_COLD, LOG_CENTRE), vm.logPicks)
    }

    @Test
    fun toolsAreInAMenu() {
        open()
        toolsMenu().assertIsNotEnabled()
        ui { vm.addTool(Shape.Spot(100, 96)); vm.addTool(Shape.Spot(150, 96)); vm.deltaPair = 1 to 2 }
        toolsMenu().assertIsEnabled().performClick()
        for (name in listOf("S1", "S2", "S1-S2")) box(name).assertIsOff()
        box("S1").performClick()
        box("S1").assertIsOn()
        box("S1-S2").performClick() // the menu is still open
        box("S1-S2").assertIsOn()
        assertEquals(setOf(LOG_HOT, LOG_COLD, LOG_CENTRE, LOG_TOOL + "1", LOG_DELTA), vm.logPicks)
        box("S1").performClick()
        assertEquals(setOf(LOG_HOT, LOG_COLD, LOG_CENTRE, LOG_DELTA), vm.logPicks)
    }

    @Test
    fun theSummaryCountsWhatWillBeLogged() {
        open()
        compose.onNodeWithText("3 values, every 1 s").assertExists()
        ui { vm.addTool(Shape.Spot(100, 96)); vm.logPicks = setOf(LOG_HOT, LOG_TOOL + "1") }
        compose.onNodeWithText("2 values, every 1 s").assertExists()
        ui { vm.clearTools() } // its pick stays, but there is nothing to log for it
        compose.onNodeWithText("1 value, every 1 s").assertExists()
        compose.onNodeWithContentDescription("Every 0.5 s").performClick()
        compose.onNodeWithContentDescription("Every 0.5 s").assertIsSelected()
        assertEquals(500L, vm.logIntervalMs)
        compose.onNodeWithText("1 value, every 0.5 s").assertExists()
    }

    private fun takenText() = "taken " + SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(vm.diffRef!!.timeMs))

    @Test
    fun differenceSaysWhenTheReferenceWasTaken() {
        app.startStreaming()
        ui { vm.panel = Panel.Extras; vm.extrasTab = ExtrasTab.Difference }
        compose.onNodeWithText("none yet").assertExists()
        for (name in listOf("Colours", "Retake", "Clear")) compose.onNodeWithText(name).assertDoesNotExist()
        compose.onNodeWithText("Set reference").performClick()
        app.frames(2)
        val first = vm.diffRef
        assertNotNull(first)
        app.seconds(1.0) // the readings under the picture follow a few times a second
        compose.onNodeWithText(takenText()).assertExists()
        compose.onNodeWithText("Set reference").assertDoesNotExist()
        compose.onNodeWithText("±" + diffRangeText(vm.panelReadings!!.diff!!.rangeC, TempUnit.C)).assertExists()
        compose.onNodeWithText("Auto").assertIsSelected()
        compose.onNodeWithText("Lock").assertIsNotSelected().performClick()
        compose.onNodeWithText("Lock").assertIsSelected()
        assertNotNull(vm.diffLockC)
        compose.onNodeWithText("Auto").performClick()
        assertNull(vm.diffLockC)
        compose.onNodeWithText("Retake").performClick()
        app.frames(2)
        assertNotSame("a new reference", first, vm.diffRef)
        compose.onNodeWithText(takenText()).assertExists()
        compose.onNodeWithText("Clear").performClick()
        app.idle()
        assertNull(vm.diffRef)
        compose.onNodeWithText("none yet").assertExists()
    }

    private fun showFocus(s: FocusState) = ui { vm.showFocusForTest(s) }

    private fun middle(text: String) = compose.onNodeWithText(text).getUnclippedBoundsInRoot().let { (it.top + it.bottom).value / 2 }

    @Test
    fun focusShowsStatePercentAndReset() {
        ui { vm.panel = Panel.Extras; vm.extrasTab = ExtrasTab.Focus }
        val passed = FocusState(1.84, 2.0, flat = false, sharpest = false, resets = 0)
        showFocus(passed)
        val line = listOf("Turn back to the mark", "92 %", "Reset").map(::middle)
        assertTrue("one line: $line", line.max() - line.min() < 2f)
        compose.onNodeWithTag(FOCUS_BAR_TAG).assertExists()
        showFocus(passed.copy(passed = false))
        compose.onNodeWithText("Turn past the sharpest point").assertExists()
        compose.onNodeWithText("%", substring = true).assertDoesNotExist()
        compose.onNodeWithTag(FOCUS_BAR_TAG).assertExists()
        showFocus(passed.copy(flat = true))
        compose.onNodeWithText("Not enough detail here to judge focus").assertExists()
        compose.onNodeWithText("%", substring = true).assertDoesNotExist()
        compose.onNodeWithTag(FOCUS_BAR_TAG).assertDoesNotExist()
        compose.onNodeWithText("Reset").assertExists()
    }
}
