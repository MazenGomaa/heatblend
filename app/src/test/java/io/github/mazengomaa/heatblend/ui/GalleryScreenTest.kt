package io.github.mazengomaa.heatblend.ui

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import io.github.mazengomaa.heatblend.capture.CapturePart
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.capture.captureMeta
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.gallery.GalleryViewModel
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.live.LiveViewModel
import io.github.mazengomaa.heatblend.live.Screen
import io.github.mazengomaa.heatblend.log.NoopLog
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/** The gallery grid: opening, selecting, and its Info, Share and Delete. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class GalleryScreenTest {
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
    private val started = ArrayList<Intent>()
    private var refuse = false

    @Before fun setUp() {
        live = ViewModelProvider(compose.activity)[LiveViewModel::class.java]
    }

    private fun meta(kind: String, stem: String) = captureMeta(
        kind = kind, stem = stem, timeMs = T0, app = "test", gain = Gain.HIGH, settings = LiveSettings(),
        calibration = null, flattenB = null, orientation = Orientation.DEFAULT, tools = emptyList(), deltaPair = null,
        msSinceStreamStart = 1000, settling = false,
    ).toJson()

    private fun photo(minute: Int, raw: Boolean = false): String {
        val stem = store.newStem(T0 + minute * 60_000L)
        store.savePhoto(stem, byteArrayOf(1), if (raw) byteArrayOf(1) else null, meta("photo", stem), null)
        return stem
    }

    private fun video(minute: Int): String {
        val stem = store.newStem(T0 + minute * 60_000L)
        File(tmp.root, stem + CapturePart.VIDEO.suffix).writeBytes(byteArrayOf(1))
        File(tmp.root, stem + CapturePart.META.suffix).writeText(meta("video", stem))
        return stem
    }

    private fun damaged(minute: Int): String {
        val stem = store.newStem(T0 + minute * 60_000L)
        File(tmp.root, stem + CapturePart.META.suffix).writeText("{}")
        return stem
    }

    private fun waitUntil(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("timed out waiting for: $what")
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(2)
        }
        compose.waitForIdle()
    }

    /** The app on the gallery screen with what the store holds; intents land in [started], or throw while [refuse]. */
    private fun show() {
        vm = GalleryViewModel(RuntimeEnvironment.getApplication(), store, NoopLog, null, { emptyMap() }, { LiveSettings() })
        compose.runOnUiThread { live.screen = Screen.Gallery }
        val ctx = object : ContextWrapper(compose.activity) {
            override fun startActivity(intent: Intent) {
                if (refuse) throw RuntimeException("Failure from system: too large")
                started += intent
            }
        }
        compose.setContent {
            CompositionLocalProvider(LocalContext provides (ctx as Context)) { AppRoot(live, { error("no console") }, { vm }) }
        }
        waitUntil("the list") { vm.items != null }
    }

    private fun cell(name: String) = compose.onNodeWithContentDescription(name)
    private fun hold(stem: String) { cell("Open $stem").performTouchInput { longClick() }; compose.waitForIdle() }
    private fun pick(stem: String) { cell("Select $stem").performClick(); compose.waitForIdle() }
    private fun button(text: String) = compose.onNode(hasText(text) and hasClickAction())
    private fun tap(text: String) { button(text).performClick(); compose.waitForIdle() }
    private fun shown(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun back() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    @Test fun tapOpensLongPressSelects() {
        val a = photo(0)
        val b = photo(1)
        show()
        cell("Open $a").performClick()
        compose.waitForIdle()
        assertEquals(Intent.ACTION_VIEW, started.single().action)
        assertFalse(vm.selecting)
        hold(b)
        assertTrue(vm.selecting)
        assertEquals(setOf(b), vm.selected)
        assertTrue(shown("1 selected"))
    }

    @Test fun whileSelectingATapSelects() {
        val a = photo(0)
        val b = photo(1)
        show()
        tap("Select")
        assertTrue(shown("0 selected"))
        pick(a)
        assertEquals(setOf(a), vm.selected)
        cell("Select $b").performTouchInput { longClick() } // a long press adds, it does not start again
        compose.waitForIdle()
        assertEquals(setOf(a, b), vm.selected)
        pick(a)
        assertEquals(setOf(b), vm.selected)
        tap("Select all")
        assertEquals(setOf(a, b), vm.selected)
        assertTrue(started.isEmpty())
        compose.onNodeWithContentDescription("Stop selecting").performClick()
        compose.waitForIdle()
        assertFalse(vm.selecting)
    }

    @Test fun backLeavesSelectingFirst() {
        hold(photo(0).also { show() })
        back()
        assertFalse(vm.selecting)
        assertEquals(Screen.Gallery, live.screen)
        back()
        assertEquals(Screen.Live, live.screen)
    }

    @Test fun noSelectWithoutCaptures() {
        show()
        assertTrue(shown("No photos or videos yet"))
        assertFalse(shown("Select"))
    }

    @Test fun barFollowsTheSelection() {
        val a = photo(0)
        val b = photo(1)
        val bad = damaged(2)
        show()
        tap("Select")
        for (t in listOf("Share", "Info", "Delete")) button(t).assertIsNotEnabled()
        pick(a)
        for (t in listOf("Share", "Info", "Delete")) button(t).assertIsEnabled()
        pick(b)
        button("Share").assertIsEnabled()
        button("Info").assertIsNotEnabled()
        button("Delete").assertIsEnabled()
        pick(a)
        pick(b)
        pick(bad)
        button("Share").assertIsNotEnabled()
        button("Info").assertIsEnabled()
        button("Delete").assertIsEnabled()
    }

    @Test fun deleteAsksOnceForAll() {
        photo(0)
        photo(1, raw = true)
        video(2)
        show()
        tap("Select")
        tap("Select all")
        tap("Delete")
        assertTrue(shown("Delete 3 captures?"))
        assertTrue(compose.onAllNodesWithText("2 photos and 1 video", substring = true).fetchSemanticsNodes().isNotEmpty())
        tap("Cancel")
        assertEquals(3, vm.items!!.size)
        assertEquals(3, vm.selected.size)
        tap("Delete")
        tap("Delete 3")
        waitUntil("deleted") { !vm.busy && vm.items!!.isEmpty() }
        assertFalse(vm.selecting)
    }

    @Test fun deleteOfOneNamesItsKind() {
        val a = photo(0)
        show()
        hold(a)
        tap("Delete")
        assertTrue(shown("Delete this photo?"))
        compose.onNode(hasText("Delete") and hasClickAction() and androidx.compose.ui.test.hasAnyAncestor(isDialog())).performClick()
        waitUntil("deleted") { !vm.busy && vm.items!!.isEmpty() }
    }

    @Test fun deleteWording() {
        photo(0)
        photo(1, raw = true)
        damaged(2)
        show()
        val (bad, raw, plain) = vm.items!!
        assertEquals("1 photo and 1 damaged capture. They are removed from the phone and cannot be brought back.", deleteText(listOf(bad, plain)).second)
        assertEquals("2 photos, with their raw data. They are removed from the phone and cannot be brought back.", deleteText(listOf(raw, plain)).second)
        assertEquals("Delete this photo?" to "It is removed from the phone with its raw data and cannot be brought back.", deleteText(listOf(raw)))
        assertEquals("Delete this damaged capture?" to "It is removed from the phone and cannot be brought back.", deleteText(listOf(bad)))
    }

    @Test fun oneShareOptionGoesStraightToTheSheet() {
        val plain = photo(0)
        val raw = photo(1, raw = true)
        show()
        hold(plain)
        tap("Share")
        assertEquals(Intent.ACTION_CHOOSER, started.single().action)
        assertFalse(shown("Pictures and videos"))
        pick(plain)
        pick(raw)
        tap("Share")
        assertEquals(1, started.size)
        assertTrue(shown("Share this photo"))
        assertTrue(shown("Pictures and videos"))
        tap("Everything, with raw data")
        assertEquals(2, started.size)
        assertFalse(shown("Pictures and videos"))
        assertTrue(vm.selecting)
    }

    @Test fun aRefusedShareSaysSo() {
        refuse = true
        hold(photo(0).also { show() })
        tap("Share")
        assertTrue(shown("Could not share: select fewer captures"))
        refuse = false
        tap("Share")
        assertEquals(1, started.size)
        assertFalse(shown("Could not share"))
    }

    @Test fun infoPanelScrollsAndCloses() {
        val a = photo(0)
        show()
        hold(a)
        fun open() {
            tap("Info")
            waitUntil("the card") { shown("Calibration") }
            // The screen under it is out of reach.
            assertTrue(compose.onAllNodesWithContentDescription("Select $a").fetchSemanticsNodes().isEmpty())
            assertTrue(compose.onAllNodes(androidx.compose.ui.test.hasScrollAction()).fetchSemanticsNodes().isNotEmpty())
        }
        fun closed() {
            compose.waitForIdle()
            assertFalse(shown("Calibration"))
            assertEquals(setOf(a), vm.selected)
            assertTrue(vm.selecting)
        }
        open()
        back()
        closed()
        open()
        compose.onNodeWithContentDescription("Close").performClick()
        closed()
        open()
        compose.onNodeWithText("Calibration").performClick() // on the card itself: stays
        compose.waitForIdle()
        assertTrue(shown("Calibration"))
        compose.onRoot().performTouchInput { click(Offset(width / 2f, 30f)) }
        closed()
    }

    private companion object {
        const val T0 = 1_762_680_900_000L
    }
}
