package io.github.mazengomaa.heatblend.ui

import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.lifecycle.ViewModelProvider
import io.github.mazengomaa.heatblend.blend.LatencyEstimator
import io.github.mazengomaa.heatblend.capture.RecState
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.TempScale
import io.github.mazengomaa.heatblend.core.TestFrames
import io.github.mazengomaa.heatblend.live.AlignView
import io.github.mazengomaa.heatblend.live.LiveRenderer
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.live.LiveViewModel
import io.github.mazengomaa.heatblend.live.RenderConfig
import io.github.mazengomaa.heatblend.live.Screen
import io.github.mazengomaa.heatblend.live.SyncMeasure
import io.github.mazengomaa.heatblend.live.buildReadings
import org.junit.Assert.assertTrue
import org.junit.Before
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

/**
 * A changing text never moves or resizes the picture. Android 17 phone portrait window
 * (411 x 806 dp normal, 411 x 854 dp full screen); each case at font 1.0 and 1.5. The live view's own picture (normal
 * view, every panel, the longest values) is guarded on every phone by ScreenshotTest + `tools/screens_report.py`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text measuring, as on a phone
@Config(sdk = [34])
class PictureStaysTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val app = RuntimeEnvironment.getApplication()
            shadowOf(app.packageManager).addOrUpdateActivity(
                ActivityInfo().apply { name = ComponentActivity::class.java.name; packageName = app.packageName },
            )
        }
    }).around(compose)

    private lateinit var vm: LiveViewModel

    @Before fun setUp() {
        vm = ViewModelProvider(compose.activity)[LiveViewModel::class.java]
        compose.runOnUiThread {
            vm.clearTools()
            vm.updateSettings { LiveSettings() }
            vm.recording = null
            vm.syncMeasure = SyncMeasure.Idle
            vm.fullScreen = false
            vm.screen = Screen.Live
        }
    }

    private fun show(fontScale: Float) {
        compose.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) {
                AppRoot(vm, { error("no console") }, { error("no gallery") })
            }
        }
        compose.waitForIdle()
    }

    /** A recorded frame on screen with 4 tools and a Δ pair, as the screenshots have it (the status shows the camera state). */
    private fun showFrame() {
        compose.runOnUiThread {
            listOf(Shape.Spot(128, 96), Shape.Spot(60, 150), Shape.Line(20, 30, 120, 60), Shape.Box(170, 110, 230, 160))
                .forEach { vm.addTool(it) }
            vm.deltaPair = 1 to 2
        }
        val s = vm.settings.value
        val cfg = RenderConfig(palette = s.palette, rangeMode = s.rangeMode, scale = TempScale(Gain.HIGH, s.unit), tools = vm.tools.value)
        val r = LiveRenderer(TestFrames.raw("wall_01.bin"), { false }, { true }, config = { cfg })
        r.renderFrame()
        val readings = buildReadings(r, cfg, s.alarmHighC, s.alarmLowC, vm.deltaPair, withProfile = true)
        compose.runOnUiThread { vm.showStill(r.outPixels.copyOf(), readings, r.outWidth, r.outHeight) }
    }

    private fun bounds(tag: String): DpRect = compose.onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot()

    private fun assertSame(what: String, a: DpRect, b: DpRect) {
        // Exact (the screenshot guard compares whole pixels too): a 1 px jump on every recording start is still a jump.
        val d = listOf(a.left - b.left, a.top - b.top, a.right - b.right, a.bottom - b.bottom).maxOf { kotlin.math.abs(it.value) }
        assertTrue("$what: $a became $b", d <= 0.01f)
    }

    /** No phone picture yet, then the hint, the longest message a state gives, and Thermal (arrows gone, buttons off). */
    private fun alignKeepsItsPicture(fontScale: Float) {
        compose.runOnUiThread { vm.screen = Screen.Align }
        show(fontScale)
        val before = bounds(ALIGN_TAG)
        val states = listOf<() -> Unit>(
            { vm.alignReady = true },
            { vm.syncMeasure = SyncMeasure.Recording(Long.MAX_VALUE) },
            { vm.syncMeasure = SyncMeasure.Failed(LatencyEstimator.TOO_LITTLE_MOTION) },
            { vm.syncMeasure = SyncMeasure.Idle; vm.alignView = AlignView.Thermal },
        )
        states.forEachIndexed { i, state ->
            compose.runOnUiThread(state)
            compose.waitForIdle()
            assertSame("Align picture, state $i", before, bounds(ALIGN_TAG))
        }
    }

    @Test @Config(qualifiers = "w411dp-h806dp-port-xxhdpi")
    fun alignPortraitPictureKeepsItsHeight() = alignKeepsItsPicture(1.0f)

    @Test @Config(qualifiers = "w411dp-h806dp-port-xxhdpi")
    fun alignPortraitPictureKeepsItsHeightAtBigFont() = alignKeepsItsPicture(1.5f)

    /** Plain status, then recording ("● 01:05 - ..."): the band above the picture keeps its height. */
    private fun fullKeepsItsPicture(fontScale: Float) {
        showFrame()
        compose.runOnUiThread { vm.fullScreen = true }
        show(fontScale)
        val before = bounds(PICTURE_TAG)
        compose.runOnUiThread { vm.recording = RECORDING }
        compose.waitForIdle()
        assertSame("Full-screen picture", before, bounds(PICTURE_TAG))
    }

    @Test @Config(qualifiers = "w411dp-h854dp-port-xxhdpi")
    fun fullPortraitPictureDoesNotMove() = fullKeepsItsPicture(1.0f)

    @Test @Config(qualifiers = "w411dp-h854dp-port-xxhdpi")
    fun fullPortraitPictureDoesNotMoveAtBigFont() = fullKeepsItsPicture(1.5f)

    private companion object {
        val RECORDING = RecState.Recording("HeatBlend_20261109_101500", 0, 1600, 2, rawOn = true, audioOn = false, elapsedMs = 65_000)
    }
}
