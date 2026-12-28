package io.github.mazengomaa.heatblend.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.blend.BlendMode
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.core.Material
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.live.Panel
import io.github.mazengomaa.heatblend.live.Screen
import io.github.mazengomaa.heatblend.live.SettingsPage
import io.github.mazengomaa.heatblend.live.focusLine
import io.github.mazengomaa.heatblend.live.measuringLine
import io.github.mazengomaa.heatblend.live.pictureLine
import io.github.mazengomaa.heatblend.live.videoLine
import io.github.mazengomaa.heatblend.sim.SimApp
import io.github.mazengomaa.heatblend.sim.SimCamera
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

/** Settings: the menu with the current values, a page per subject, and where Back goes. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class SettingsScreenTest {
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

    private fun open(page: SettingsPage? = null) = ui { vm.screen = Screen.Settings; vm.settingsPage = page }

    private fun systemBack() = ui { compose.activity.onBackPressedDispatcher.onBackPressed() }

    private fun backButton() {
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitForIdle()
    }

    private fun count(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().size

    /** A menu row says its name and its line together. */
    private fun assertRow(title: String, line: String) =
        compose.onNode(hasText(title) and hasText(line) and hasClickAction()).assertIsDisplayed()

    @Test
    fun theMenuShowsTheValues() {
        ui { vm.updateSettings { LiveSettings() } }
        open()
        val s = vm.settings.value
        assertRow("Measuring", measuringLine(s))
        assertRow("Picture", pictureLine(s))
        assertRow("Focus aid", focusLine(s))
        assertRow("Video", videoLine(s, rawAllowed = true, micBlocked = false))
        assertRow("App and camera", "Device info, log, USB console")
        ui { vm.updateSettings { it.copy(smoothing = 4) } }
        compose.onNode(hasText("Picture") and hasText("Smooth 4x", substring = true)).assertIsDisplayed()
    }

    @Test
    fun everyPageOpensAndGoesBack() {
        for (back in listOf(::systemBack, ::backButton)) for (page in SettingsPage.entries) {
            open()
            app.tap(page.title)
            assertEquals(page, vm.settingsPage)
            back()
            assertNull("$page", vm.settingsPage)
            assertEquals(Screen.Settings, vm.screen)
            back()
            assertEquals(Screen.Live, vm.screen)
        }
    }

    @Test
    fun deviceInfoAndConsoleReturnToTheirPage() {
        for ((row, screen) in listOf("Device info" to Screen.DeviceInfo, "USB console" to Screen.Console)) {
            open(SettingsPage.App)
            app.tap(row)
            assertEquals(screen, vm.screen)
            systemBack()
            assertEquals(Screen.Settings, vm.screen)
            assertEquals(SettingsPage.App, vm.settingsPage)
        }
    }

    @Test
    fun calibrateOpensOnTheLivePicture() {
        for ((row, panel) in listOf("Calibrate" to Panel.Calibrate, "Find emissivity" to Panel.Emissivity)) {
            open(SettingsPage.Measuring)
            app.tap(row)
            assertEquals(Screen.Live, vm.screen)
            assertEquals(panel, vm.panel)
        }
    }

    @Test
    fun backClosesOnlyTheKeypad() {
        open(SettingsPage.Measuring)
        val before = vm.settings.value.ambientC
        app.tap("Ambient")
        compose.onNodeWithText("Done").assertIsDisplayed()
        app.tap("7")
        systemBack()
        assertEquals(0, count("Done"))
        assertEquals(SettingsPage.Measuring, vm.settingsPage)
        compose.onNodeWithText("Ambient").assertIsDisplayed()
        assertEquals(before, vm.settings.value.ambientC, 0.0)
    }

    @Test
    fun distanceUsesTheAppsKeypad() {
        open(SettingsPage.Measuring)
        app.tap("Distance")
        app.button("±").assertIsNotEnabled()
        assertEquals("the page under the keypad is hidden from TalkBack", 0, count("Ambient"))
        app.type("0.25")
        assertEquals(0.25, vm.settings.value.distanceM, 0.0)
        app.tap("Distance")
        app.tap("7")
        systemBack()
        assertEquals(0.25, vm.settings.value.distanceM, 0.0)
        assertEquals(SettingsPage.Measuring, vm.settingsPage)
    }

    @Test
    fun theKeypadHasNormalKeys() {
        open(SettingsPage.Measuring)
        val before = vm.settings.value.ambientC
        app.tap("Ambient")
        val key = with(compose.density) { app.button("7").fetchSemanticsNode().boundsInRoot.height.toDp().value }
        assertTrue("7 is $key dp high", key in 48f..72f)
        compose.onNodeWithText("Done").assertIsDisplayed()
        app.tap("7")
        compose.onRoot().performTouchInput { click(Offset(centerX, 40f)) }
        app.idle()
        compose.waitForIdle()
        assertEquals("a tap beside it closes it", 0, count("Done"))
        assertEquals(before, vm.settings.value.ambientC, 0.0)
        assertEquals(SettingsPage.Measuring, vm.settingsPage)
    }

    private val findPanels = listOf("Calibrate" to Panel.Calibrate, "Find emissivity" to Panel.Emissivity)

    private fun openPanel(row: String, panel: Panel) {
        open(SettingsPage.Measuring)
        app.tap(row)
        assertEquals(panel, vm.panel)
    }

    private fun assertBackAtMeasuring(what: String) {
        assertEquals(what, Screen.Settings, vm.screen)
        assertEquals(what, SettingsPage.Measuring, vm.settingsPage)
        assertEquals(what, Panel.None, vm.panel)
    }

    @Test
    fun closeReturnsToMeasuring() {
        for ((row, panel) in findPanels) for ((how, close) in listOf("Close" to { app.tap("Close") }, "Back" to { systemBack() })) {
            openPanel(row, panel)
            close()
            assertBackAtMeasuring("$row, $how")
        }
    }

    @Test
    fun closingSavesNothing() {
        val calibrations = vm.calibrations.value
        val settings = vm.settings.value
        openPanel("Calibrate", Panel.Calibrate)
        ui { vm.work.calibrate.points = listOf(36.2 to 37.0) }
        app.tap("Close")
        openPanel("Find emissivity", Panel.Emissivity)
        ui { vm.work.emissivity.trueC = 37.0 }
        app.tap("Close")
        assertBackAtMeasuring("after both")
        assertEquals(calibrations, vm.calibrations.value)
        assertEquals(settings, vm.settings.value)
        openPanel("Calibrate", Panel.Calibrate)
        assertTrue(vm.work.calibrate.points.isEmpty())
        openPanel("Find emissivity", Panel.Emissivity)
        assertNull(vm.work.emissivity.trueC)
    }

    @Test
    fun backClosesTheKeypadFirst() {
        for ((row, panel) in findPanels) {
            openPanel(row, panel)
            compose.onNode(hasText("Type ", substring = true) and hasClickAction()).performClick()
            compose.waitForIdle()
            compose.onNodeWithText("Done").assertIsDisplayed()
            systemBack()
            assertEquals(0, count("Done"))
            assertEquals(panel, vm.panel)
            assertEquals(Screen.Live, vm.screen)
            systemBack()
            assertBackAtMeasuring(row)
        }
    }

    @Test
    fun anotherToolStaysOnLive() {
        openPanel("Calibrate", Panel.Calibrate)
        ui { vm.panel = Panel.Range }
        assertEquals(Screen.Live, vm.screen)
        assertEquals(Panel.Range, vm.panel)
    }

    @Test
    fun turningThePhoneKeepsThePage() {
        open(SettingsPage.Picture)
        compose.activityRule.scenario.recreate()
        app.idle()
        compose.waitForIdle()
        assertEquals(SettingsPage.Picture, vm.settingsPage)
        compose.onNodeWithText("Noise filter").assertIsDisplayed()
    }

    @Test
    fun noRawRowInMix() {
        open(SettingsPage.Video)
        assertEquals(1, count("Raw data"))
        ui { vm.setBlend { it.copy(mode = BlendMode.Mix) } }
        assertEquals(0, count("Raw data"))
        open()
        compose.onNode(hasText("Video") and hasText("Microphone", substring = true)).assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Raw data", substring = true).fetchSemanticsNodes().isEmpty())
    }

    /** Under the finger the slider must not jump from beside its label to under it when the number gets a digit more. */
    @Test
    fun theGreenEdgesSliderStaysWhereItIs() {
        open(SettingsPage.Focus)
        var beside = 0
        for (font in 100..150 step 5) {
            RuntimeEnvironment.setFontScale(font / 100f)
            val at = listOf(50, 100).map { v ->
                ui { vm.updateSettings { it.copy(focusEdgesFrom = v) } }
                val label = compose.onNodeWithText("Green edges from $v %").fetchSemanticsNode().boundsInRoot
                val slider = compose.onNodeWithContentDescription("Green edges from, percent").fetchSemanticsNode().boundsInRoot
                if (slider.left > label.right) beside++
                slider
            }
            assertEquals("font $font %", at[0], at[1])
        }
        assertTrue("both layouts seen: $beside of 22 beside", beside in 1..21)
    }

    @Test
    fun markersAreNotInSettings() {
        for (page in listOf(null) + SettingsPage.entries) {
            open(page)
            assertEquals("$page", 0, count("Hottest point"))
        }
    }

    private fun openCard() {
        open(SettingsPage.Measuring)
        app.tap("Emissivity")
    }

    private fun cardOpen() = count("Type a value") == 1

    @Test
    fun pickingAMaterialSetsItAndCloses() {
        openCard()
        app.tap("Human skin")
        assertEquals(0.98, vm.settings.value.emissivity, 0.0)
        assertEquals("Human skin", vm.settings.value.materialName)
        assertFalse(cardOpen())
        app.tap("Emissivity")
        app.button("Human skin").assertIsSelected()
        app.button("Ice").assertIsNotSelected()
    }

    /** The same name in the user's list and in the table: only the one that was picked shows as in use. */
    @Test
    fun aMaterialNamedAsOneInTheTableIsMarkedOnce() {
        ui { vm.saveMaterial(Material("Brick", 0.42)); vm.updateSettings { it.copy(emissivity = 0.42, materialName = "Brick") } }
        openCard()
        compose.onNode(hasText("Brick") and isSelected()).assert(hasText("0.42"))
    }

    @Test
    fun theCardShowsWhatIsSent() {
        ui { vm.updateSettings { it.copy(emissivity = 0.95) } }
        openCard()
        compose.onNodeWithText("Emissivity 0.95").assertIsDisplayed()
        compose.onNodeWithText("Sent to the camera as 0.953").assertIsDisplayed()
        ui { vm.updateSettings { it.copy(emissivity = 0.5) } }
        compose.onNodeWithText("Emissivity 0.50").assertIsDisplayed()
        compose.onNodeWithText("Sent to the camera as 0.500").assertIsDisplayed()
    }

    @Test
    fun backClosesOnlyTheCard() {
        openCard()
        assertTrue(cardOpen())
        assertEquals("the page under the card is hidden from TalkBack", 0, count("Distance"))
        systemBack()
        assertFalse(cardOpen())
        assertEquals(SettingsPage.Measuring, vm.settingsPage)
        compose.onNodeWithText("Distance").assertIsDisplayed()
    }

    @Test
    fun deletingTheMaterialInUseKeepsTheValue() {
        ui { vm.saveMaterial(Material("Mug metal", 0.33)); vm.updateSettings { it.copy(emissivity = 0.33, materialName = "Mug metal") } }
        openCard()
        app.button("Mug metal").assertIsSelected()
        compose.onNodeWithContentDescription("Delete Mug metal").performClick()
        app.idle()
        compose.waitForIdle()
        assertEquals(0, count("Mug metal"))
        assertTrue(cardOpen())
        assertEquals(0.33, vm.settings.value.emissivity, 0.0)
        assertEquals("Mug metal", vm.settings.value.materialName)
    }

    @Test
    fun aLongMaterialNameKeepsValueAndDelete() {
        RuntimeEnvironment.setFontScale(2f)
        for (name in listOf("W".repeat(40), "Heatsink of the big amplifier, left side")) {
            ui { vm.saveMaterial(Material(name, 0.42)) }
            openCard()
            app.button(name).performScrollTo()
            val delete = compose.onNodeWithContentDescription("Delete $name")
            delete.assertIsDisplayed()
            val value = compose.onNodeWithText("0.42", useUnmergedTree = true)
            value.assertIsDisplayed()
            val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
            val v = value.fetchSemanticsNode().boundsInRoot
            val d = delete.fetchSemanticsNode().boundsInRoot
            assertTrue("$v beside $d in $root", v.width > 0 && v.right <= d.left && d.right <= root.right)
            ui { vm.deleteMaterial(name) }
            systemBack()
        }
    }
}
