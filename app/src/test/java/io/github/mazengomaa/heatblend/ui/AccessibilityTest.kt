package io.github.mazengomaa.heatblend.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.core.PaletteId
import io.github.mazengomaa.heatblend.live.ExtrasTab
import io.github.mazengomaa.heatblend.live.MeasureTab
import io.github.mazengomaa.heatblend.live.Panel
import io.github.mazengomaa.heatblend.live.Screen
import io.github.mazengomaa.heatblend.live.SettingsPage
import io.github.mazengomaa.heatblend.sim.SimApp
import io.github.mazengomaa.heatblend.sim.SimCamera
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What TalkBack hears: each control's role, its name and its state. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class AccessibilityTest {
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

    private fun ui(f: () -> Unit) {
        compose.runOnUiThread(f)
        app.idle()
        compose.waitForIdle()
    }

    private fun SemanticsNodeInteraction.assertRole(role: Role) = assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, role))

    @Test
    fun aPaletteSaysWhetherItIsPicked() {
        ui { vm.panel = Panel.Palette }
        val (a, b) = PaletteId.entries
        app.tap(b.label)
        app.button(b.label).assertRole(Role.RadioButton).assertIsSelected()
        app.button(a.label).assertRole(Role.RadioButton).assertIsNotSelected()
    }

    @Test
    fun oneOfManyChipsAreRadioButtonsAndMarkersAreSwitches() {
        ui { vm.panel = Panel.Measure; vm.measureTab = MeasureTab.Tools }
        app.tap("Box")
        app.button("Box").assertRole(Role.RadioButton).assertIsSelected()
        app.button("Line").assertRole(Role.RadioButton).assertIsNotSelected()
        ui { vm.measureTab = MeasureTab.Markers }
        val on = vm.settings.value.showHot
        val row = app.button("Hottest").assertRole(Role.Switch) // the whole row, with its name
        if (on) row.assertIsOn() else row.assertIsOff()
        assertEquals("one switch per marker", 3, compose.onAllNodes(isToggleable()).fetchSemanticsNodes().size)
        app.tap("Hottest")
        assertEquals(!on, vm.settings.value.showHot)
        if (on) app.button("Hottest").assertIsOff() else app.button("Hottest").assertIsOn()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w843dp-h374dp-land-xxhdpi")
    fun theLandscapeTabsAreTabs() {
        ui { vm.panel = Panel.Measure; vm.measureTab = MeasureTab.Alarms }
        assertTrue(compose.onAllNodesWithTag(MENU_BAR_TAG).fetchSemanticsNodes().isEmpty())
        app.button(MeasureTab.Alarms.label).assertRole(Role.Tab).assertIsSelected()
        app.button(MeasureTab.Markers.label).assertRole(Role.Tab).assertIsNotSelected()
        ui { vm.panel = Panel.Extras; vm.extrasTab = ExtrasTab.entries.last() }
        app.button(ExtrasTab.entries.last().label).assertRole(Role.Tab).assertIsSelected()
    }

    @Test
    fun theToolBarsCellsAreButtons() {
        app.button("Palette").assertRole(Role.Button)
    }

    @Test
    fun everySwitchHasAName() {
        app.startStreaming()
        ui { vm.panel = Panel.Measure; vm.measureTab = MeasureTab.Tools }
        compose.onNodeWithContentDescription("Draw").assertRole(Role.Switch).assertIsOff()
        ui { vm.measureTab = MeasureTab.Alarms }
        for (name in listOf("High alarm", "Low alarm")) {
            compose.onNodeWithContentDescription(name).assertRole(Role.Switch).assertIsOff()
        }
        for ((page, switches) in listOf(SettingsPage.Video to 2, SettingsPage.Picture to 4)) {
            ui { vm.screen = Screen.Settings; vm.settingsPage = page }
            val all = compose.onAllNodes(isToggleable()).fetchSemanticsNodes()
            assertEquals("$page", switches, all.size)
            val unnamed = all.filter { SemanticsProperties.Text !in it.config && SemanticsProperties.ContentDescription !in it.config }
            assertTrue("$page: ${unnamed.size} unnamed", unnamed.isEmpty())
        }
        val row = compose.onNode(hasText("Noise filter") and isToggleable())
        row.performScrollTo()
        row.assertRole(Role.Switch)
        val on = vm.settings.value.noiseFilter
        app.tap("Noise filter")
        assertEquals(!on, vm.settings.value.noiseFilter)
    }

    @Test
    fun theSettingsChoicesSayWhichIsPicked() {
        ui { vm.screen = Screen.Settings; vm.settingsPage = SettingsPage.Measuring }
        app.tap("°F")
        app.button("°F").assertRole(Role.RadioButton).assertIsSelected()
        app.button("°C").assertRole(Role.RadioButton).assertIsNotSelected()
        ui { vm.settingsPage = SettingsPage.Picture }
        app.tap("180°")
        app.button("180°").assertIsSelected()
        app.button("0°").assertIsNotSelected()
        app.button("Off").assertRole(Role.RadioButton)
    }

    /** Every control of the Align screen: a name, a role (a slider has its range), and 48 dp to the touch. */
    @Test
    fun theAlignScreensControlsHaveNamesAndRoomToTouch() {
        ui { vm.screen = Screen.Align; vm.alignReady = true }
        fun check(where: String, least: Int) {
            val nodes = compose.onAllNodes(hasClickAction() or SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).fetchSemanticsNodes()
            assertTrue("$where: ${nodes.size} controls", nodes.size >= least)
            for (n in nodes) {
                val name = n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString() ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString()
                assertTrue("$where: a control without a name at ${n.boundsInRoot}", !name.isNullOrBlank())
                assertTrue("$name: no role", SemanticsProperties.Role in n.config || SemanticsProperties.ProgressBarRangeInfo in n.config)
                val t = n.touchBoundsInRoot
                val least48 = 48 * n.layoutInfo.density.density - 1
                assertTrue("$where, $name: touch ${t.width} x ${t.height} px", t.width >= least48 && t.height >= least48)
            }
        }
        check("screen", 15) // Cancel, Sync, Save, 4 arrows, 3 views, opacity, size - and +, Auto-align, Reset
        app.tap("Sync")
        check("sync menu", 17)
    }

    @Test
    fun thePanelUnderTheKeypadIsNotReachable() {
        ui { vm.panel = Panel.Measure; vm.measureTab = MeasureTab.Alarms }
        app.tap("60.0 C")
        compose.onNodeWithText("Done").assertExists()
        assertEquals(0, compose.onAllNodesWithText("5.0 C").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodes(isToggleable()).fetchSemanticsNodes().size)
        app.tap("Cancel")
        app.button("60.0 C").assertExists()
        app.button("5.0 C").assertExists()
    }
}
