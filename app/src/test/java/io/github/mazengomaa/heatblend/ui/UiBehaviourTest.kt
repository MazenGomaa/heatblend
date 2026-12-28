package io.github.mazengomaa.heatblend.ui

import android.Manifest
import android.provider.Settings
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.blend.BlendMode
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.live.MeasureTab
import io.github.mazengomaa.heatblend.live.Panel
import io.github.mazengomaa.heatblend.live.Screen
import io.github.mazengomaa.heatblend.live.SettingsPage
import io.github.mazengomaa.heatblend.live.SyncMeasure
import io.github.mazengomaa.heatblend.sim.SimApp
import io.github.mazengomaa.heatblend.sim.SimCamera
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What survives a rotation, waiting messages, controls without effect, denied permissions. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = PORT)
class UiBehaviourTest {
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

    private fun turn(qualifiers: String) {
        RuntimeEnvironment.setQualifiers(qualifiers)
        app.idle()
        compose.waitForIdle()
    }

    @Test
    fun aRotationKeepsTheUnsavedAlignmentAndLeavingDropsIt() {
        ui { vm.setBlend { it.copy(mode = BlendMode.Mix) }; vm.screen = Screen.Align; vm.alignReady = true }
        compose.onNodeWithTag(ALIGN_TAG).performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(20f, 0f)) }
            up()
        }
        compose.waitForIdle()
        val work = vm.alignNow
        assertTrue("$work", work.dx < -0.02)
        turn(LAND)
        assertEquals(work, vm.alignNow)
        app.tap("Save")
        assertEquals(work.dx, vm.settings.value.blend.alignment!!.dx, 1e-9)
        ui { vm.screen = Screen.Align; vm.moveAlign(work.copy(dx = 0.3)) }
        app.tap("Cancel")
        assertEquals(work, vm.alignNow)
    }

    /** The threshold of an alarm that is off, and a number half typed. */
    @Test
    fun aRotationKeepsAnOffAlarmsThresholdAndTheTypedDigits() {
        ui { vm.panel = Panel.Measure; vm.measureTab = MeasureTab.Alarms }
        app.tap("60.0 C")
        app.tap("4")
        turn(LAND)
        app.tap("5")
        app.tap("Done")
        assertNull("still off", vm.settings.value.alarmHighC)
        app.button("45.0 C").assertExists()
        turn(PORT)
        app.button("45.0 C").assertExists()
        ui { vm.panel = Panel.None }
        ui { vm.panel = Panel.Measure }
        app.button("45.0 C").assertExists()
    }

    @Test
    fun markersShowTheirLiveValue() {
        app.startStreaming()
        ui { vm.panel = Panel.Measure; vm.measureTab = MeasureTab.Markers }
        fun check() {
            val r = vm.panelReadings!!
            for ((name, text) in listOf("Hottest" to r.hotText, "Coldest" to r.coldText, "Centre" to r.centreText)) {
                compose.onNode(hasText(name) and isToggleable()).assert(hasText(text))
            }
        }
        check()
        app.tap("Hottest")
        assertFalse(vm.settings.value.showHot)
        check()
    }

    @Test
    fun anOffAlarmsValueCanStillBeTyped() {
        ui { vm.panel = Panel.Measure; vm.measureTab = MeasureTab.Alarms }
        app.tap("5.0 C")
        app.type("7")
        assertEquals(7.0, vm.work.alarmLowC!!, 1e-9)
        assertNull("still off", vm.settings.value.alarmLowC)
        app.button("7.0 C").assertExists()
    }

    @Test
    fun flattenSaysOffThenOn() {
        sim.vignetteC = 1.5
        sim.scene = SimCamera.Scene { _, _ -> 25.0 to 1.0 }
        app.startStreaming()
        ui { vm.panel = Panel.Measure; vm.measureTab = MeasureTab.Flatten }
        compose.onNodeWithText("off").assertExists()
        val flatten = hasText("Flatten") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        compose.onNode(flatten).performClick()
        app.waitUntil("flattened") { vm.flatB != null }
        app.seconds(0.3)
        compose.onNodeWithText("on, edge ring ${ringText(vm.flatB!!, TempUnit.C)} removed").assertExists()
        app.button("Redo").assertIsEnabled()
        app.tap("Clear")
        compose.onNodeWithText("off").assertExists()
        compose.onNode(flatten).assertIsEnabled()
    }

    @Test
    fun aMessageWaitsUntilTheLiveViewIsVisible() {
        ui { vm.screen = Screen.Settings; vm.setReference() } // no picture: a message
        app.idle(2 * MESSAGE_MS)
        assertNotNull(vm.captureMessage)
        ui { vm.screen = Screen.Live }
        app.idle(MESSAGE_MS - 500)
        assertNotNull("shown for its full time", vm.captureMessage)
        app.idle(1000)
        assertNull(vm.captureMessage)
    }

    @Test
    fun theShutterNeedsTheCamera() {
        host.present = false
        ui { vm.panel = Panel.Range }
        ui { sim.unplug(); app.rt.connection.connect("test") }
        app.waitUntil("no camera") { vm.connState.value.toString().startsWith("NoCamera") }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Shutter").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Shutter now").assertIsNotEnabled()
        compose.onNodeWithText(SHUTTER_NO_CAMERA).assertExists()
    }

    @Test
    fun differenceModeTurnsPaletteAndColourRangeOffWithTheReason() {
        app.startStreaming()
        ui { vm.setReference() }
        app.frames(3)
        app.waitUntil("reference") { vm.diffRef != null }
        ui { vm.panel = Panel.Palette }
        compose.onNodeWithText(DIFF_OWN_COLOURS).assertExists()
        ui { vm.panel = Panel.Range }
        compose.onNodeWithText(DIFF_OWN_COLOURS).assertExists()
        compose.onNodeWithText("Manual").assertIsNotEnabled()
        ui { vm.clearReference() }
        compose.onNodeWithText("Manual").assertIsEnabled()
    }

    /** Layout 3c: PiP is not aligned, so its third line offers Measure sync in Align's place. */
    @Test
    fun pipHasSyncAndMeasureSyncInsteadOfAlign() {
        ui { vm.setBlend { it.copy(mode = BlendMode.PiP) }; vm.panel = Panel.Blend }
        compose.onNodeWithText("Align…").assertDoesNotExist()
        compose.onNodeWithText("Measure sync").assertIsEnabled()
        compose.onNodeWithText("Sync ${vm.settings.value.blend.syncMs} ms").assertExists()
        ui { vm.setBlend { it.copy(mode = BlendMode.Mix) } }
        compose.onNodeWithText("Align…").assertIsEnabled()
        compose.onNodeWithText("Measure sync").assertDoesNotExist()
        ui { vm.setBlend { it.copy(mode = BlendMode.Thermal) } }
        compose.onNodeWithText("Align…").assertIsNotEnabled()
    }

    private fun topOf(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top
    private fun sliderTop() = compose.onNodeWithTag(BLEND_SLIDER_TAG).fetchSemanticsNode().boundsInRoot.top

    /** The mode buttons stay in one place, so a quick second tap hits (28 dp lower in Thermal than in Mix); so do the lines under them. */
    @Test
    @Config(qualifiers = "w360dp-h733dp-port-480dpi")
    fun theBlendModeButtonsDoNotMove() {
        ui { vm.panel = Panel.Blend }
        val tops = BlendMode.entries.map { m ->
            ui { vm.setBlend { it.copy(mode = m) } }
            listOf(topOf("Mix"), sliderTop(), topOf(if (m == BlendMode.PiP) "Measure sync" else "Align…"))
        }
        assertEquals(tops.toString(), 1, tops.toSet().size)
    }

    @Test
    fun theOpacitySliderWorksOnlyInMix() {
        ui { vm.panel = Panel.Blend }
        for (m in BlendMode.entries) {
            ui { vm.setBlend { it.copy(mode = m) } }
            val slider = compose.onNodeWithTag(BLEND_SLIDER_TAG)
            if (m == BlendMode.Thermal || m == BlendMode.Photo) slider.assertIsNotEnabled() else slider.assertIsEnabled()
        }
        ui { vm.setBlend { it.copy(mode = BlendMode.Mix) } }
        // Not at the very edge: a slider's semantics are 10 dp wider at each end than what takes the touch.
        compose.onNodeWithTag(BLEND_SLIDER_TAG).performTouchInput { click(percentOffset(0.2f, 0.5f)) }
        compose.waitForIdle()
        assertEquals(0.2, vm.settings.value.blend.opacity, 0.06)
    }

    @Test
    @Config(qualifiers = "w360dp-h733dp-port-480dpi")
    fun measuringTakesTheThirdLine() {
        ui { vm.setBlend { it.copy(mode = BlendMode.PiP) }; vm.panel = Panel.Blend }
        val before = topOf("Mix") to sliderTop()
        ui { vm.syncMeasure = SyncMeasure.Recording(Long.MAX_VALUE) }
        compose.onNodeWithText("Measure sync").assertDoesNotExist()
        assertEquals(before, topOf("Mix") to sliderTop())
        // Another mode does not hide it: it goes on, so its Cancel stays.
        for (m in listOf(BlendMode.Mix, BlendMode.Thermal, BlendMode.PiP)) {
            ui { vm.setBlend { it.copy(mode = m) } }
            compose.onNodeWithText("Cancel").assertExists()
        }
        app.tap("Cancel")
        assertEquals(SyncMeasure.Idle, vm.syncMeasure)
        compose.onNodeWithText("Measure sync").assertExists()
    }

    @Test
    fun settingsComeBackWhereTheyWereScrolledTo() {
        turn(LAND) // upright the page is too short to scroll
        ui { vm.screen = Screen.Settings; vm.settingsPage = SettingsPage.App }
        compose.onNodeWithText("USB console").performScrollTo().assertIsDisplayed()
        ui { vm.screen = Screen.DeviceInfo }
        ui { vm.screen = Screen.Settings }
        compose.onNodeWithText("USB console").assertIsDisplayed()
    }

    /** Turning the phone or Device info keeps the open page; the live picture clears it. */
    @Test
    fun settingsAlwaysOpenAtTheMenu() {
        ui { vm.screen = Screen.Settings; vm.settingsPage = SettingsPage.Measuring }
        ui { vm.screen = Screen.DeviceInfo }
        ui { vm.screen = Screen.Settings }
        assertEquals(SettingsPage.Measuring, vm.settingsPage)
        ui { vm.screen = Screen.Live }
        ui { vm.screen = Screen.Settings }
        assertNull(vm.settingsPage)
    }

    @Test
    fun theScreenStaysOnInAlignButNotInSettings() {
        app.startStreaming()
        val content = compose.activity.window.decorView
        fun on(v: android.view.View): Boolean =
            v.keepScreenOn || v is android.view.ViewGroup && (0 until v.childCount).any { on(v.getChildAt(it)) }
        ui { vm.screen = Screen.Align }
        assertTrue(on(content))
        ui { vm.screen = Screen.Settings }
        assertFalse(on(content))
    }

    /** Denied for good shows the way to the phone's settings; allowed there, the state is read again. */
    @Test
    fun aPermissionDeniedForGoodOffersThePhonesSettings() {
        val shadow = shadowOf(RuntimeEnvironment.getApplication())
        shadow.denyPermissions(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        ui {
            vm.work.blendAsked = BlendMode.Mix
            vm.onCameraAnswer(granted = false, blocked = true)
            vm.onMicPermission(granted = false, blocked = true, message = false)
            vm.panel = Panel.Blend
        }
        assertEquals(BlendMode.Thermal, vm.settings.value.blend.mode)
        compose.onNodeWithText(BLEND_DENIED).assertExists()
        shadow.clearNextStartedActivities()
        app.tap(OPEN_SETTINGS)
        val intent = shadow.nextStartedActivity
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, intent.action)
        ui { vm.screen = Screen.Settings; vm.settingsPage = SettingsPage.Video }
        compose.onNodeWithText(MIC_BLOCKED).assertExists()
        shadow.grantPermissions(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        ui { vm.recheckPermissions() }
        assertEquals(emptySet<String>(), vm.blockedPermissions)
        assertTrue(compose.onAllNodesWithText(MIC_BLOCKED).fetchSemanticsNodes().isEmpty())
        ui { vm.screen = Screen.Live }
        assertTrue(compose.onAllNodesWithText(BLEND_DENIED).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun theKeypadTakesOnlyValuesInsideItsLimits() {
        ui { vm.panel = Panel.Measure; vm.measureTab = MeasureTab.Alarms }
        app.tap("60.0 C")
        compose.onNodeWithText(limitsText(TYPED_LIMITS_C, TempUnit.C)).assertExists()
        for (k in "9999") app.tap(k.toString())
        compose.onNodeWithText("Done").assertIsNotEnabled()
    }
}

private const val MESSAGE_MS = 3000L // how long a message shows
private const val PORT = "w411dp-h806dp-port-xxhdpi"
private const val LAND = "w843dp-h374dp-land-xxhdpi"
