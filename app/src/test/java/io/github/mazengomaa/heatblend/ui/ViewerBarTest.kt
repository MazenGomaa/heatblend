package io.github.mazengomaa.heatblend.ui

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import io.github.mazengomaa.heatblend.capture.CapturePart
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.capture.captureMeta
import io.github.mazengomaa.heatblend.core.CaptureMeta
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.PaletteId
import io.github.mazengomaa.heatblend.core.RangeMode
import io.github.mazengomaa.heatblend.core.RawVideoWriter
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.TestFrames
import io.github.mazengomaa.heatblend.gallery.CalChoice
import io.github.mazengomaa.heatblend.gallery.GalleryViewModel
import io.github.mazengomaa.heatblend.gallery.ViewerModel
import io.github.mazengomaa.heatblend.live.DrawKind
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.live.LiveViewModel
import io.github.mazengomaa.heatblend.live.Screen
import io.github.mazengomaa.heatblend.usb.RecordingLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** An open capture: Share (with the CSV) and Delete in the top bar, and the tabs Info, Colours, Measure and Readings. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class ViewerBarTest {
    private val tmp = TemporaryFolder()
    private val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            val app = RuntimeEnvironment.getApplication()
            shadowOf(app.packageManager).addOrUpdateActivity(
                ActivityInfo().apply { name = ComponentActivity::class.java.name; packageName = app.packageName },
            )
        }
    }).around(tmp).around(compose)

    private lateinit var live: LiveViewModel
    private lateinit var vm: GalleryViewModel
    private val store by lazy { FileCaptureStore(tmp.root) }
    private val log = RecordingLog()
    private val started = ArrayList<Intent>()
    private var window by mutableStateOf<DpSize?>(null) // the app's window when it is not the whole screen
    private val viewer: ViewerModel get() = vm.viewer!!

    @Before fun setUp() {
        live = ViewModelProvider(compose.activity)[LiveViewModel::class.java]
    }

    /** A raw-only video of [n] frames, [stepMs] apart. */
    private fun video(n: Int, stepMs: Long = 40, edit: (CaptureMeta) -> CaptureMeta = { it }): String {
        val stem = store.newStem(T0)
        val target = store.openVideo(stem, raw = true)
        val w = RawVideoWriter(target.rawOut!!)
        val frame = TestFrames.raw("wall_01.bin")
        for (i in 0 until n) w.write(i * stepMs * 1_000_000L, frame, highGain = true, ffc = false)
        w.close()
        val meta = captureMeta(
            kind = "video", stem = stem, timeMs = T0, app = "test", gain = Gain.HIGH, settings = LiveSettings(),
            calibration = null, flattenB = null, orientation = Orientation.DEFAULT, tools = emptyList(), deltaPair = null,
            msSinceStreamStart = 1000, settling = false,
        ).copy(rawFile = stem + CapturePart.RAW_VIDEO.suffix, frames = n, durationMs = maxOf(0, n - 1) * stepMs)
        target.finish(edit(meta).toJson(), keepVideo = false, keepRaw = true)
        return stem
    }

    private fun waitUntil(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("timed out waiting for: $what")
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle() // also runs what a change on the screen starts (a share sheet)
            Thread.sleep(2)
        }
        compose.waitForIdle()
    }

    /** The app on the viewer with the store's only capture; share sheets land in [started]. */
    private fun open(ready: () -> Boolean = { viewer.hasPicture }) {
        vm = GalleryViewModel(RuntimeEnvironment.getApplication(), store, log, null, { emptyMap() }, { LiveSettings() })
        compose.runOnUiThread { vm.open(store.list().single()); live.screen = Screen.Viewer }
        val ctx = object : ContextWrapper(compose.activity) {
            override fun startActivity(intent: Intent) { started += intent }
        }
        compose.setContent {
            CompositionLocalProvider(LocalContext provides (ctx as Context)) { 
                Box(window?.let { Modifier.size(it) } ?: Modifier) { AppRoot(live, { error("no console") }, { vm }) }
            }
        }
        waitUntil("the capture", ready)
    }

    private fun icon(name: String) { compose.onNodeWithContentDescription(name).performClick(); compose.waitForIdle() }
    private fun button(text: String) = compose.onNode(hasText(text) and hasClickAction())
    private fun dialogButton(text: String) = compose.onNode(hasText(text) and hasClickAction() and hasAnyAncestor(isDialog()))
    private fun shown(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun exports() = log.events.count { it.first == "csv_export" }

    @Test fun shareHasCsv() {
        video(3)
        open()
        icon("Share")
        assertTrue(shown("Share this video"))
        assertTrue(shown("Everything, with raw data"))
        assertTrue(shown("The frame shown"))
        // The screen under it is out of reach.
        assertTrue(compose.onAllNodesWithText("Colours").fetchSemanticsNodes().isEmpty())
        button("Readings as CSV").assertIsEnabled().performClick()
        waitUntil("the CSV's share sheet") { started.size == 1 }
        assertFalse(shown("The frame shown"))
        assertEquals(1, exports())

        icon("Share")
        button("Everything, with raw data").performClick()
        waitUntil("the capture's share sheet") { started.size == 2 }
        assertEquals(Intent.ACTION_CHOOSER, started[1].action)
        assertEquals("Everything", log.events.last { it.first == "share" }.second["set"])
        assertEquals(1, exports())
    }

    @Test fun csvNeedsAPicture() {
        video(0)
        open { viewer.error != null }
        icon("Share")
        button("Readings as CSV").assertIsNotEnabled()
    }

    @Test fun deleteAsksThenReturnsToTheGrid() {
        video(3)
        open()
        icon("Delete")
        assertTrue(shown("Delete this video?"))
        dialogButton("Cancel").performClick()
        compose.waitForIdle()
        assertEquals(Screen.Viewer, live.screen)
        assertEquals(1, store.list().size)

        icon("Delete")
        dialogButton("Delete").performClick()
        waitUntil("deleted") { !vm.busy && vm.items?.isEmpty() == true }
        assertEquals(Screen.Gallery, live.screen)
        assertNull(vm.viewer)
        assertTrue(store.list().isEmpty())
        assertNull(vm.message)
    }

    private fun tab(t: ViewerTab) = compose.onNodeWithTag(TOOL_TAG + t.label)
    private fun openTab(t: ViewerTab) { tab(t).performClick(); compose.waitForIdle() }
    private fun bounds(text: String) = compose.onNode(hasText(text) and hasClickAction()).fetchSemanticsNode().boundsInRoot

    @Test fun infoIsOpenAtFirstAndBackCloses() {
        val stem = video(3)
        open()
        assertTrue(compose.onAllNodesWithContentDescription("Info").fetchSemanticsNodes().isEmpty()) // no button any more
        tab(ViewerTab.Info).assertIsSelected()
        waitUntil("the facts") { shown("Calibration") && shown(stem) }
        assertTrue(shown("Hottest"))
        assertFalse(shown("Raw data: ") || shown("can be measured again"))
        icon("Back")
        assertEquals(Screen.Gallery, live.screen)
        assertNull(vm.viewer)
    }

    /** Each tab has its own controls; a choice reaches the model and moves nothing. */
    @Test fun controlsSetTheModelAndStayInPlace() {
        video(3)
        open()
        openTab(ViewerTab.Readings)
        assertFalse(shown("Hottest"))
        assertFalse("nothing to flatten", shown("Flatten"))
        val names = listOf("As saved", "Current", "None", "°C", "°F")
        val before = names.map(::bounds)
        for ((name, cal) in listOf("None" to CalChoice.NONE, "Current" to CalChoice.CURRENT, "As saved" to CalChoice.AS_SAVED)) {
            button(name).performClick()
            compose.waitForIdle()
            assertEquals(cal, viewer.options!!.cal)
            assertEquals(before, names.map(::bounds))
        }
        button("°F").performClick()
        waitUntil("the readings in F") { viewer.panelReadings!!.centreText.endsWith("F") }
        assertEquals(before, names.map(::bounds))

        openTab(ViewerTab.Colours)
        button("Rainbow").performClick()
        assertEquals(PaletteId.RAINBOW, viewer.options!!.palette)
        button("Locked").performClick()
        assertTrue(viewer.options!!.rangeMode is RangeMode.Manual)
        button("Auto").performClick()
        assertEquals(RangeMode.Auto, viewer.options!!.rangeMode)

        openTab(ViewerTab.Measure)
        compose.onNodeWithContentDescription("Clear tools").assertIsNotEnabled()
        button("Box").performClick()
        assertEquals(DrawKind.Box, viewer.drawKind)
        compose.runOnUiThread { viewer.addTool(Shape.Spot(128, 96)) }
        waitUntil("the spot's reading") { shown("S1") }
        icon("Clear tools")
        assertTrue(viewer.tools.tools.isEmpty())
    }

    @Test fun flattenOnlyWhenSaved() {
        video(3) { it.copy(flattenB = 1.2) }
        open()
        openTab(ViewerTab.Readings)
        assertTrue(shown("Flatten"))
        button("Off").performClick()
        assertFalse(viewer.options!!.flatten)
        button("On").performClick()
        assertTrue(viewer.options!!.flatten)
    }

    @Test fun recoveredIsSaidInInfo() {
        video(3) { it.copy(recovered = true) }
        open()
        assertTrue(shown("Recovered after the app stopped"))
        openTab(ViewerTab.Colours)
        assertFalse(shown("Recovered after the app stopped"))
    }

    /** Upright the tabs are under the panel, sideways above it; turning keeps the open one, another capture starts at Info. */
    @Test @Config(qualifiers = "w806dp-h806dp-xxhdpi")
    fun tabsFollowTheWindow() {
        window = DpSize(411.dp, 806.dp)
        video(3)
        open()
        openTab(ViewerTab.Colours)
        assertTrue(tab(ViewerTab.Info).fetchSemanticsNode().boundsInRoot.top > bounds("Auto").bottom)
        window = DpSize(806.dp, 411.dp) // a turn: the activity handles it itself (configChanges), the screen stays composed
        compose.waitForIdle()
        tab(ViewerTab.Colours).assertIsSelected()
        assertTrue(tab(ViewerTab.Info).fetchSemanticsNode().boundsInRoot.bottom <= bounds("Auto").top)
        compose.runOnUiThread { vm.closeViewer(); vm.open(store.list().single()) }
        waitUntil("the capture again") { vm.viewer?.hasPicture == true }
        tab(ViewerTab.Info).assertIsSelected()
    }

    /** Split screen: the page scrolls, and the tabs come before the panel. */
    @Test @Config(qualifiers = "w411dp-h380dp-port-xxhdpi")
    fun shortWindowHasTheTabsOnTop() {
        video(3)
        open()
        openTab(ViewerTab.Colours)
        assertTrue(tab(ViewerTab.Info).fetchSemanticsNode().positionInRoot.y < compose.onNode(hasText("Auto") and hasClickAction()).fetchSemanticsNode().positionInRoot.y)
        button("Locked").performScrollTo().assertIsDisplayed()
    }

    /** A capture that cannot be opened still says what it is; the other tabs have nothing to set. */
    @Test fun aBrokenCaptureStillHasItsFacts() {
        val stem = video(3)
        tmp.root.listFiles()!!.single { it.name.endsWith(CapturePart.RAW_VIDEO.suffix) }.writeBytes(ByteArray(10))
        open { viewer.error != null }
        waitUntil("the facts") { shown("Calibration") && compose.onAllNodesWithText(stem).fetchSemanticsNodes().isNotEmpty() }
        ViewerTab.entries.forEach(::openTab)
    }

    @Test fun shareAndDeletePauseAPlayingVideo() {
        video(100, stepMs = 1000)
        open { viewer.hasPicture && viewer.frameCount == 100 }
        for (name in listOf("Share", "Delete")) {
            compose.runOnUiThread { viewer.togglePlay() }
            compose.waitForIdle()
            assertTrue(viewer.playing)
            icon(name)
            assertFalse("$name pauses", viewer.playing)
            if (name == "Delete") dialogButton("Cancel").performClick()
            else compose.onNodeWithContentDescription("Close").performClick()
            compose.waitForIdle()
            assertFalse(viewer.playing)
        }
    }

    private companion object {
        const val T0 = 1_762_680_900_000L
    }
}
