package io.github.mazengomaa.heatblend.ui

import android.Manifest
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.lifecycle.ViewModelProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.blend.BlendMode
import io.github.mazengomaa.heatblend.capture.CapturePart
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.capture.PhotoJob
import io.github.mazengomaa.heatblend.capture.PhotoTaker
import io.github.mazengomaa.heatblend.capture.RecState
import io.github.mazengomaa.heatblend.capture.captureMeta
import io.github.mazengomaa.heatblend.core.parseCaptureMeta
import io.github.mazengomaa.heatblend.core.Correction
import io.github.mazengomaa.heatblend.core.SavedCalibration
import io.github.mazengomaa.heatblend.core.DeviceInfo
import io.github.mazengomaa.heatblend.core.FocusEdges
import io.github.mazengomaa.heatblend.core.FocusState
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.Material
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.RADIUS_SQ
import io.github.mazengomaa.heatblend.core.RangeLock
import io.github.mazengomaa.heatblend.core.RangeMode
import io.github.mazengomaa.heatblend.core.RawVideoWriter
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.StreamStats
import io.github.mazengomaa.heatblend.core.TPD_DISTANCE
import io.github.mazengomaa.heatblend.core.TPD_EMS
import io.github.mazengomaa.heatblend.core.TPD_GAIN
import io.github.mazengomaa.heatblend.core.TPD_TU
import io.github.mazengomaa.heatblend.core.TempLog
import io.github.mazengomaa.heatblend.core.TempScale
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.core.TestFrames
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.gallery.GalleryViewModel
import io.github.mazengomaa.heatblend.live.AlignView
import io.github.mazengomaa.heatblend.live.CalSample
import io.github.mazengomaa.heatblend.live.DiffConfig
import io.github.mazengomaa.heatblend.live.ExtrasTab
import io.github.mazengomaa.heatblend.live.LiveRenderer
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.live.LiveViewModel
import io.github.mazengomaa.heatblend.live.MeasureTab
import io.github.mazengomaa.heatblend.live.Panel
import io.github.mazengomaa.heatblend.live.Readings
import io.github.mazengomaa.heatblend.live.RenderConfig
import io.github.mazengomaa.heatblend.live.Screen
import io.github.mazengomaa.heatblend.live.SettingsPage
import io.github.mazengomaa.heatblend.live.SyncMeasure
import io.github.mazengomaa.heatblend.live.ToolList
import io.github.mazengomaa.heatblend.live.buildReadings
import io.github.mazengomaa.heatblend.live.logSourceChoices
import io.github.mazengomaa.heatblend.log.NoopLog
import io.github.mazengomaa.heatblend.sim.FakePhoneFrames
import io.github.mazengomaa.heatblend.sim.SimCamera
import io.github.mazengomaa.heatblend.usb.ConnState
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The real live screen on several phones and font sizes, as pictures for layout reviews (no phone needed) and as a
 * check: every screen fails if any text or button is cut off outside a scrolling area. Off by default; run with
 * `./gradlew.bat testDebugUnitTest --tests "*ScreenshotTest" -Pscreens`. PNGs land in `app/build/screens/<phone>/`.
 * On the Android 17 phone at 1.0x and 1.2x a panel that has to scroll also fails (rows hidden below the edge).
 *
 * Window sizes are each phone's screen in dp minus its system bars (the JVM draws none). The Android 17 phone numbers are
 * measured on a phone (default FHD+: 411 x 891 dp, status bar 37 dp, 3-button nav 48 dp); 1.2x is the
 * larger font many people use. The picture is a recorded camera frame (`wall_01.bin`) rendered by the real renderer. The JVM
 * has no camera, so the "No camera" banner shows on every shot.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ScreenshotTest(
    private val phone: String, private val qualifiers: String, private val fontScale: Float, private val full: Boolean,
) {
    private val compose = createAndroidComposeRule<ComponentActivity>()

    /** Screen size and font size first; the bare test activity is not in the app's manifest (it stays out of the APK). */
    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            RuntimeEnvironment.setQualifiers(qualifiers)
            RuntimeEnvironment.setFontScale(fontScale)
            val app = RuntimeEnvironment.getApplication()
            shadowOf(app.packageManager).addOrUpdateActivity(
                ActivityInfo().apply { name = ComponentActivity::class.java.name; packageName = app.packageName },
            )
        }
    }).around(compose)

    private lateinit var vm: LiveViewModel
    private var galleryMade: GalleryViewModel? = null

    /** The gallery over a file store holding [saveCaptures], thumbnails made. */
    private val gallery: GalleryViewModel by lazy {
        val app = RuntimeEnvironment.getApplication()
        val store = FileCaptureStore(File(app.cacheDir, "gallery-shots").apply { deleteRecursively() })
        saveCaptures(store)
        GalleryViewModel(app, store, NoopLog, null, { emptyMap() }, { LiveSettings() }).also { it.loadNow(); galleryMade = it }
    }

    @After fun tearDown() {
        galleryMade?.let { g -> compose.runOnUiThread { g.closeViewer() } }
    }

    @Before fun setUp() {
        assumeTrue("screenshots run only with -Pscreens", System.getProperty("screens") == "true")
        vm = ViewModelProvider(compose.activity)[LiveViewModel::class.java]
        compose.runOnUiThread { // the camera runtime is one per process: undo the previous test's tools and settings
            vm.clearTools()
            vm.clearFlatten()
            vm.updateSettings { LiveSettings() }
            vm.screen = Screen.Live
            vm.calSample = null
            vm.captureMessage = null
            vm.recording = null
            vm.deviceInfo = null
            vm.deviceStats = null
        }
    }

    private fun addTools(n: Int) {
        val shapes = listOf(
            Shape.Spot(128, 96), Shape.Spot(60, 150), Shape.Line(20, 30, 120, 60), Shape.Box(170, 110, 230, 160),
            Shape.Circle(90, 60, 18), Shape.Spot(220, 40),
        )
        shapes.take(n).forEach { vm.addTool(it) }
        if (n >= 2) vm.deltaPair = 1 to 2
    }

    /** Renders the recorded frame with the current settings and tools, as the live view would. */
    private fun showFrame(edit: (Readings) -> Readings) {
        val s = vm.settings.value
        val cfg = RenderConfig(
            palette = s.palette, rangeMode = s.rangeMode, scale = TempScale(Gain.HIGH, s.unit), tools = vm.tools.value,
            diff = vm.diffRef?.let { DiffConfig(it.raw, vm.diffLockC) }, smoothing = s.smoothing,
            noiseFilter = s.noiseFilter, detailBoost = s.detailBoost,
        )
        val r = LiveRenderer(TestFrames.raw("wall_01.bin"), { false }, { true }, config = { cfg })
        r.renderFrame()
        val readings = buildReadings(r, cfg, s.alarmHighC, s.alarmLowC, vm.deltaPair, withProfile = true)
        compose.runOnUiThread { vm.showStill(r.outPixels.copyOf(), edit(readings), r.outWidth, r.outHeight) }
    }

    private fun show(tools: Int, setup: () -> Unit, edit: (Readings) -> Readings = { it }) {
        compose.runOnUiThread { addTools(tools) }
        compose.runOnUiThread(setup)
        showFrame(edit)
        compose.setContent { AppRoot(vm, { error("no console in screenshots") }, { gallery }) }
        compose.waitForIdle()
    }

    /** [mayScroll]: a rare worst case that needs more room than a phone has. */
    private fun capture(name: String, mayScroll: Boolean = false) {
        compose.onRoot().captureRoboImage("build/screens/$phone/$name.png")
        recordPicture(name)
        assertNothingClipped(name, mayScroll)
    }

    /**
     * The live picture's bounds (px) for the "picture never moves" guard: `tools/screens_report.py` compares every
     * shot with this phone row's `1_readings` (full-screen rows: `9_full`). Screens without the live picture record nothing.
     */
    private fun recordPicture(name: String) {
        if (vm.screen != Screen.Live) return // the gallery viewer has a picture of its own
        val nodes = compose.onAllNodesWithTag(PICTURE_TAG, useUnmergedTree = true).fetchSemanticsNodes()
        if (nodes.size != 1) return
        val b = nodes.single().boundsInRoot
        File("build/screens").mkdirs()
        File("build/screens/picture-bounds.tsv").appendText(
            "$phone\t$name\t${b.left.toInt()},${b.top.toInt()},${b.right.toInt()},${b.bottom.toInt()}\n",
        )
    }

    /** A normal-view screen (skipped in the full-screen rows). */
    private fun shot(name: String, tools: Int = 0, edit: (Readings) -> Readings = { it }, setup: () -> Unit = {}) {
        assumeFalse("normal view only", full)
        show(tools, setup, edit)
        capture(name)
    }

    /**
     * Every text and clickable must be whole on screen unless it sits in a scrolling area: not cut by a parent's
     * clip or the window edge (bounds), and no text cut sideways or losing lines in its own box.
     */
    private fun assertNothingClipped(name: String, mayScroll: Boolean = false) {
        val nodes = compose.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes()
        val problems = ArrayList<String>()
        for (n in nodes) {
            val c = n.config
            val text = c.getOrNull(SemanticsProperties.Text)?.joinToString(" ")
            val clickable = c.getOrNull(SemanticsActions.OnClick) != null
            if (text == null && !clickable) continue
            if (!n.layoutInfo.isPlaced) continue // a FitOrScroll try: measured, never drawn
            if (inScroll(n)) continue
            val what = text ?: c.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ") ?: "(button)"
            val full = Rect(n.positionInRoot, n.size.toSize())
            val shown = n.boundsInRoot
            if (shown.width < full.width - 1f || shown.height < full.height - 1f) problems += "cut off: \"$what\""
            val layouts = ArrayList<TextLayoutResult>()
            c.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
            // Cut sideways or lines dropped (height overflow alone is font padding on the JVM, not a visible cut).
            if (layouts.any(::textCut)) {
                problems += "text too long for its box: \"$what\"" + layouts.joinToString { t ->
                    " [box ${t.size.width}, text ${t.multiParagraph.intrinsics.maxIntrinsicWidth}, min ${t.multiParagraph.intrinsics.minIntrinsicWidth}, lines ${t.lineCount}, at ${n.positionInRoot}]"
                }
            }
        }
        // The live picture keeps a usable size in every window (the density is 3 on every row).
        if (vm.screen == Screen.Live) compose.onAllNodesWithTag(PICTURE_TAG, useUnmergedTree = true).fetchSemanticsNodes().singleOrNull()?.let {
            if (minOf(it.size.width, it.size.height) < MIN_PICTURE_DP * 3 - 1) problems += "picture too small: ${it.size.width / 3} x ${it.size.height / 3} dp"
        }
        // On the main phone at the usual font sizes nothing may need scrolling: hidden rows are as bad as cut ones.
        if (!mayScroll && phone.startsWith("main") && fontScale <= 1.2f &&
            compose.onAllNodesWithTag(SCROLL_FALLBACK_TAG, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        ) problems += "a panel has to scroll (something is hidden below its edge)"
        if (problems.isNotEmpty()) fail("$phone / $name:\n  " + problems.distinct().joinToString("\n  "))
    }

    /**
     * Text cut sideways or losing lines: lines dropped by maxLines; a word broken across lines (its longest word is
     * wider than the box); or one line narrower than the text (clipped or ellipsized). TextLayoutResult's own
     * didOverflowWidth compares against the space offered, not the text, so it is true for any short text.
     */
    private fun textCut(t: TextLayoutResult): Boolean {
        val p = t.multiParagraph
        val w = t.size.width + 1f
        return p.didExceedMaxLines || p.intrinsics.minIntrinsicWidth > w || (t.lineCount == 1 && p.intrinsics.maxIntrinsicWidth > w)
    }

    private fun inScroll(n: SemanticsNode): Boolean {
        var p = n.parent
        while (p != null) {
            if (p.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null) return true
            p = p.parent
        }
        return false
    }

    /** Settings > Device info after a read (the simulated camera's answers; the JVM has no camera, so Refresh is off). */
    @Test fun s25_deviceInfo() = shot("25_device_info") { showDeviceInfo() }

    /** The same, scrolled to the end (stream stats, app version). */
    @Test fun s25b_deviceInfoEnd() {
        assumeFalse("normal view only", full)
        show(0, { showDeviceInfo() })
        compose.onNodeWithText("App version").performScrollTo()
        compose.waitForIdle()
        capture("25b_device_info_end")
    }

    private fun showDeviceInfo() {
        fun text(t: String, n: Int) = ByteArray(n).also { t.toByteArray().copyInto(it) }
        fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
        vm.screen = Screen.DeviceInfo
        vm.deviceInfo = DeviceInfo(
            info = listOf(
                bytes(0x01, 0x00, 0x21, 0x00, 0x03, 0x02, 0x02, 0x00), text("01/02/23", 8), text("EXAMPLE", 8),
                text("SENSOR1", 26).also { bytes(0xCB, 0x00, 0x04, 0x01, 0xC0, 0x00, 0x00, 0x01).copyInto(it, 18) },
                bytes(0x03, 0x02, 0x00, 0x00), text("Example_V1.00", 50), text("ExampleProject_000000001", 48),
                text("123456789012", 16),
            ),
            tpd = mapOf(TPD_GAIN to 1, TPD_EMS to 122, TPD_DISTANCE to 32, TPD_TU to 298),
            shutter = mapOf(0 to 1, 1 to 5, 2 to 90, 6 to 4),
            vtemp = 9247,
        )
        vm.deviceStats = StreamStats().apply { repeat(750) { onFrame(it * 2_000_000L, it * 40_000_000L, it < 25, false) } }.snapshot()
    }

    /** A phone picture for Blend: the fake phone camera's grey photo of the recorded frame, put in the runtime's ring. */
    private fun phonePicture() {
        val raw = TestFrames.raw("wall_01.bin")
        val fake = FakePhoneFrames(scale = 0.75, dx = 0.02, dy = -0.03)
        val scene = SimCamera.Scene { x, y -> ((raw[y * W + x].toInt() and 0xFFFF) / 64.0 - 273.15) to 0.95 }
        val src = fake.frames
        val s = src.pixels(fake.shoot(scene, 1_000_000_000L))
        val ring = CameraRuntime.get(RuntimeEnvironment.getApplication()).phoneFrames.frames
        val d = ring.beginWrite()
        s.copyInto(ring.pixels(d), 0, 0, fake.width * fake.height)
        ring.endWrite(d, fake.width, fake.height, Long.MAX_VALUE / 2) // showStill's time: an older picture is not paired
    }

    @Test fun s26_blendThermal() = shot("26_blend_thermal") { vm.panel = Panel.Blend }
    @Test fun s26b_blendMix() = shot("26b_blend_mix", tools = 2) {
        phonePicture()
        vm.setBlend { it.copy(mode = BlendMode.Mix) }
        vm.panel = Panel.Blend
    }
    @Test fun s26c_blendPip() = shot("26c_blend_pip", tools = 2) {
        phonePicture()
        vm.setBlend { it.copy(mode = BlendMode.PiP) }
    }
    /** The Align screen over Mix with a phone picture, on [view], the sync measurement in [sync]. */
    private fun alignShot(name: String, view: AlignView = AlignView.Both, sync: SyncMeasure = SyncMeasure.Idle) {
        shot(name) {
            phonePicture()
            vm.setBlend { it.copy(mode = BlendMode.Mix) }
            vm.screen = Screen.Align
            vm.alignView = view
            vm.syncMeasure = sync
        }
        alignButtonsShown()
    }

    @Test fun s27_align() = alignShot("27_align")
    @Test fun s27b_alignThermal() = alignShot("27b_align_thermal", AlignView.Thermal)
    @Test fun s27c_alignPhoto() = alignShot("27c_align_photo", AlignView.Photo)

    /** Cancel, Sync and Save stay on top; the others are on screen too, not scrolled away (the clip check lets a scrolling area hide them). */
    private fun alignButtonsShown() {
        for (b in listOf("Cancel", "Sync", "Save")) compose.onNodeWithText(b).assertIsDisplayed()
        for (b in listOf("Auto-align", "Reset")) buttonShown(b)
    }

    /** On screen at once; in half a split screen and at font 2.0x Align's buttons may scroll, so there within reach of a scroll. */
    private fun buttonShown(text: String) {
        val all = compose.onAllNodesWithText(text)
        val n = all.fetchSemanticsNodes().size
        assertTrue("$text: not there", n > 0)
        for (i in 0 until n) {
            if (phone.startsWith("split") || fontScale >= 2f) runCatching { all[i].performScrollTo() }
            all[i].assertIsDisplayed()
        }
    }

    /** "Flip left-right" turns the photo over with the thermal picture. */
    @Test fun s26f_blendMixFlipped() = shot("26f_blend_mix_flipped") {
        phonePicture()
        vm.updateSettings { it.copy(orientation = it.orientation.copy(flipX = true)) }
        vm.setBlend { it.copy(mode = BlendMode.Mix) }
    }

    /** The phone camera failed: a line over the picture says so, on Live and on Align. */
    private fun phoneCamFailed(on: Boolean) {
        val rt = CameraRuntime.get(RuntimeEnvironment.getApplication())
        @Suppress("UNCHECKED_CAST")
        (rt.javaClass.getDeclaredField("_phoneCamFailed").apply { isAccessible = true }.get(rt)
            as kotlinx.coroutines.flow.MutableStateFlow<Boolean>).value = on
    }

    @Test fun s26g_blendPhoneCamFailed() = try {
        shot("26g_blend_cam_failed") { vm.setBlend { it.copy(mode = BlendMode.Mix) }; phoneCamFailed(true) }
    } finally {
        phoneCamFailed(false)
    }

    @Test fun s27z_alignPhoneCamFailed() = try {
        assumeFalse("normal view only", full)
        show(0, { vm.setBlend { it.copy(mode = BlendMode.Mix) }; vm.screen = Screen.Align })
        phoneCamFailed(true) // after the screen shows: the start of the screen sets it back
        shadowOf(android.os.Looper.getMainLooper()).idle()
        compose.waitForIdle()
        compose.onNodeWithText("$PHONE_CAM_FAILED.").assertIsDisplayed()
        capture("27z_align_cam_failed")
        alignButtonsShown()
    } finally {
        phoneCamFailed(false)
    }

    /** A permission denied for good, without the reconnect that the real answer starts. */
    private fun block(permission: String) {
        LiveViewModel::class.java.getDeclaredMethod("setBlocked", String::class.java, Boolean::class.java)
            .apply { isAccessible = true }.invoke(vm, permission, true)
    }

    /** The banner with the camera permission denied for good: the reason and "Open settings" (full screen too). */
    @Test fun s33_bannerCameraBlocked() {
        val rt = CameraRuntime.get(RuntimeEnvironment.getApplication())
        @Suppress("UNCHECKED_CAST")
        val state = rt.connection.javaClass.getDeclaredField("_connState").apply { isAccessible = true }.get(rt.connection)
            as kotlinx.coroutines.flow.MutableStateFlow<ConnState>
        val before = state.value
        try {
            show(0, { vm.cameraPermissionAsked = true; block(Manifest.permission.CAMERA); vm.fullScreen = full })
            state.value = ConnState.NeedCameraPermission
            compose.waitForIdle()
            compose.onNodeWithText(OPEN_SETTINGS).assertIsDisplayed()
            capture("33_banner_camera_blocked")
        } finally { state.value = before }
    }

    @Test fun s33b_blendCameraBlocked() = shot("33b_blend_camera_blocked") {
        block(Manifest.permission.CAMERA)
        vm.panel = Panel.Blend
    }

    @Test fun s33c_settingsMicBlocked() = shot("33c_settings_mic_blocked") {
        settings(SettingsPage.Video)
        block(Manifest.permission.RECORD_AUDIO)
    }

    /** PiP: the sync slider and Measure sync, no Align. */
    @Test fun s26h_blendPipPanel() = shot("26h_blend_pip_panel", tools = 2) {
        phonePicture()
        vm.setBlend { it.copy(mode = BlendMode.PiP) }
        vm.panel = Panel.Blend
    }

    /** PiP while measuring the sync, measured and failed: the texts and buttons take the third line. */
    private fun pipSync(name: String, state: SyncMeasure) = shot(name, tools = 2) {
        phonePicture()
        vm.setBlend { it.copy(mode = BlendMode.PiP) }
        vm.panel = Panel.Blend
        vm.syncMeasure = state
    }
    @Test fun s26j_blendPipRecording() = pipSync("26j_blend_pip_recording", SyncMeasure.Recording(Long.MAX_VALUE))
    @Test fun s26k_blendPipMeasured() = pipSync("26k_blend_pip_measured", SyncMeasure.Measured(120, 0.9))
    @Test fun s26l_blendPipFailed() =
        pipSync("26l_blend_pip_failed", SyncMeasure.Failed(io.github.mazengomaa.heatblend.blend.LatencyEstimator.TOO_LITTLE_MOTION))

    @Test fun s26m_blendPhoto() = shot("26m_blend_photo", tools = 2) {
        phonePicture()
        vm.setBlend { it.copy(mode = BlendMode.Photo) }
        vm.panel = Panel.Blend
    }

    /** Difference has its own colours: Palette and Colour range off, with the reason. */
    @Test fun s7b_paletteDifference() = shot("7b_palette_difference") { difference(); vm.panel = Panel.Palette }
    @Test fun s8d_rangeDifference() = shot("8d_range_difference") { difference(); vm.panel = Panel.Range }
    private fun difference() = vm.setReferenceForTest(TestFrames.raw("wall_01.bin"), Gain.HIGH, 1_794_312_000_000L)

    /** Align's Sync menu over the screen, as it opens and with a measurement running, measured and failed: its [buttons] within reach. */
    private fun alignSync(name: String, state: SyncMeasure, buttons: List<String>) {
        assumeFalse("normal view only", full)
        show(0, {
            phonePicture()
            vm.setBlend { it.copy(mode = BlendMode.Mix) }
            vm.screen = Screen.Align
            vm.syncMeasure = state
        })
        compose.onNodeWithText("Sync").performClick()
        compose.waitForIdle()
        captureScreenRoboImage("build/screens/$phone/$name.png")
        assertNothingClipped(name)
        for (b in buttons) compose.onNode(hasText(b) and hasAnyAncestor(isPopup())).performScrollTo().assertIsDisplayed()
    }
    @Test fun s27d_alignSyncRecording() = alignSync("27d_align_sync_recording", SyncMeasure.Recording(Long.MAX_VALUE), listOf("Cancel"))
    @Test fun s27e_alignSyncMeasured() = alignSync("27e_align_sync_measured", SyncMeasure.Measured(120, 0.9), listOf("Apply", "Cancel"))
    @Test fun s27f_alignSyncFailed() =
        alignSync("27f_align_sync_failed", SyncMeasure.Failed(io.github.mazengomaa.heatblend.blend.LatencyEstimator.TOO_LITTLE_MOTION), listOf("OK"))
    @Test fun s27g_alignSyncMenu() = alignSync("27g_align_sync_menu", SyncMeasure.Idle, listOf("Measure sync"))

    /** Auto-align on a phone picture without outlines: refused, and the line says why. */
    @Test fun s27h_alignAutoRefused() {
        assumeFalse("normal view only", full)
        show(0, {
            phonePicture()
            vm.setBlend { it.copy(mode = BlendMode.Mix) }
            vm.screen = Screen.Align
        })
        val refused = "Not enough outlines. Point at something with clear edges."
        // The runtime has no camera frame here (all zero), so Auto-align finds no outline.
        buttonShown("Auto-align")
        compose.onNodeWithText("Auto-align").performClick()
        compose.waitUntil(20_000) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.onAllNodesWithText(refused).fetchSemanticsNodes().isNotEmpty()
        }
        capture("27h_align_auto_refused")
    }

    @Test fun s28_extrasLog() = shot("28_extras_log", tools = 2) { vm.panel = Panel.Extras }
    @Test fun s28b_extrasLogRunning() = shot("28b_extras_log_running", tools = 2) {
        vm.panel = Panel.Extras
        vm.showLogForTest(sampleLog(), running = true)
    }

    @Test fun s28c_extrasLogStopped() = shot("28c_extras_log_stopped", tools = 2) {
        vm.panel = Panel.Extras
        vm.showLogForTest(sampleLog(), running = false)
    }

    /** A log a killed app left, with over-range and "at least" values: the longest texts of the tab. */
    @Test fun s28d_extrasLogRestored() = shot("28d_extras_log_restored", tools = 2) {
        vm.panel = Panel.Extras
        val lg = sampleLog()
        lg.offer(1_500_000, doubleArrayOf(Double.POSITIVE_INFINITY, 21.0, 160.2, 171.4, 141.6), booleanArrayOf(false, false, true, true, false))
        vm.showLogForTest(lg, running = false, message = io.github.mazengomaa.heatblend.live.LOG_RESTORED)
    }
    /** After Save CSV: the longest message. */
    @Test fun s28e_extrasLogSaved() = shot("28e_extras_log_saved", tools = 2) {
        vm.panel = Panel.Extras
        vm.showLogForTest(sampleLog(), running = false, message = "Saved Documents/HeatBlend/HeatBlend_log_20261227_140000.csv")
    }

    /** The Log tab's Tools menu open. */
    @Test fun s28f_extrasLogTools() {
        assumeFalse("normal view only", full)
        show(2, { vm.panel = Panel.Extras; vm.logPicks = vm.logPicks + "tool:${vm.tools.value.first().id}" })
        compose.onNode(hasContentDescription("Tools to record")).performClick()
        compose.waitForIdle()
        captureScreenRoboImage("build/screens/$phone/28f_extras_log_tools.png") // the menu is its own popup window
    }

    @Test fun s29_extrasDifference() = shot("29_extras_difference", tools = 2) {
        vm.panel = Panel.Extras
        vm.extrasTab = ExtrasTab.Difference
        // The reference: the wall frame 1.5 C cooler around S1 and 1 C warmer at the top right, so now S1's area rose.
        val ref = TestFrames.raw("wall_01.bin")
        for (y in 70 until 125) for (x in 95 until 160) ref[y * W + x] = ((ref[y * W + x].toInt() and 0xFFFF) - 96).toShort()
        for (y in 10 until 40) for (x in 200 until 240) ref[y * W + x] = ((ref[y * W + x].toInt() and 0xFFFF) + 64).toShort()
        vm.setReferenceForTest(ref, Gain.HIGH, 1_794_312_000_000L)
    }
    @Test fun s29b_extrasDifferenceSet() = shot("29b_extras_difference_none", tools = 2) {
        vm.panel = Panel.Extras
        vm.extrasTab = ExtrasTab.Difference
    }

    /**
     * Extras > Focus: the bar at 92 % of the best ("Turn back to the mark"), the scored area outlined on the picture. The
     * full-screen rows show the outline alone (no panel there).
     */
    @Test fun s32_focusTab() = focusShot("32_focus_tab", FocusState(1.84, 2.0, flat = false, sharpest = false, resets = 0), fullToo = true)

    /** A flat scene: no bar, "Not enough detail here to judge focus". */
    @Test fun s32b_focusFlat() = focusShot("32b_focus_flat", FocusState(0.06, 0.07, flat = true, sharpest = true, resets = 0))

    /** The best not passed yet: no mark and no percentage, "Turn past the sharpest point". */
    @Test fun s32f_focusNotPassed() =
        focusShot("32f_focus_not_passed", FocusState(1.98, 2.0, flat = false, sharpest = false, resets = 0, passed = false))

    /** Within 3 % of the best: "Sharpest", the bar green. */
    @Test fun s32c_focusSharpest() = focusShot("32c_focus_sharpest", FocusState(1.98, 2.0, flat = false, sharpest = true, resets = 1))

    /**
     * Full screen with Extras > Focus open: the bar and state under the readings (full-screen rows only). Two tools, as
     * when focusing; with many tools the grid above it scrolls (the readout stays whole).
     */
    @Test fun s32d_focusFull() = focusFullShot("32d_focus_full", FocusState(1.84, 2.0, flat = false, sharpest = false, resets = 0))

    /** The same, within 3 % of the best: "Sharpest", the bar green. */
    @Test fun s32e_focusFullSharpest() =
        focusFullShot("32e_focus_full_sharpest", FocusState(1.98, 2.0, flat = false, sharpest = true, resets = 1))

    private fun focusFullShot(name: String, s: FocusState) {
        assumeTrue("full-screen rows only", full)
        show(2, { vm.panel = Panel.Extras; vm.extrasTab = ExtrasTab.Focus; vm.fullScreen = true })
        compose.runOnUiThread { vm.showFocusForTest(s) }
        compose.waitForIdle()
        capture(name)
    }

    private fun focusShot(name: String, s: FocusState, fullToo: Boolean = false) {
        if (!fullToo) assumeFalse("normal view only", full)
        show(2, { vm.panel = Panel.Extras; vm.extrasTab = ExtrasTab.Focus; vm.fullScreen = full })
        val edges = if (s.sharpest && !s.flat) FocusEdges().find(TestFrames.raw("wall_01.bin"), Gain.HIGH) else null // the shown frame
        compose.runOnUiThread { vm.showFocusForTest(s, edges) } // after the screen is up: a connect attempt clears the score
        compose.waitForIdle()
        capture(name)
    }

    /** 25 min at 1 s of Hottest, Coldest, Centre, S1 and S1-S2 warming up, with a 2 min disconnect in the middle. */
    private fun sampleLog(): TempLog {
        val src = logSourceChoices(vm.tools.value, vm.deltaPair).filter { it.key != "tool:2" }
        val lg = TempLog(src, 1000, startWallMs = 1_794_312_000_000L, startMs = 0)
        for (t in 0 until 25 * 60) {
            if (t == 600) lg.gap(600_000, "camera disconnected")
            if (t in 600 until 720) continue
            val k = t / 1500.0
            val s1 = 31.0 + 6 * k + 0.4 * Math.sin(t / 40.0)
            lg.offer(t * 1000L, doubleArrayOf(36.5 + 5 * k, 21.0 + 0.3 * Math.sin(t / 90.0), 30.2 + 4 * k, s1, s1 - 29.8))
        }
        return lg
    }

    @Test fun s22_gallery() = shot("22_gallery") { vm.screen = Screen.Gallery }

    /** Selecting: the raw video and the photo are picked. */
    @Test fun s22b_gallerySelect() = shot("22b_gallery_select") { select(VIDEO_STEM, PHOTO_STEM) }

    @Test fun s22c_galleryInfo() {
        assumeFalse("normal view only", full)
        show(0, { select(PHOTO_STEM) })
        compose.onNodeWithText("Info").performClick()
        compose.waitUntil(60_000) {
            shadowOf(android.os.Looper.getMainLooper()).idle() // the card is read on IO, as the viewer's picture
            compose.onAllNodes(hasText("Calibration")).fetchSemanticsNodes().isNotEmpty()
        }
        capture("22c_gallery_info")
    }

    @Test fun s22d_galleryShare() {
        assumeFalse("normal view only", full)
        show(0, { gallery.startSelecting(); gallery.selectAll(); vm.screen = Screen.Gallery })
        compose.onNodeWithText("Share").performClick()
        compose.waitForIdle()
        capture("22d_gallery_share")
    }

    private fun select(vararg stems: String) {
        gallery.startSelecting()
        gallery.items!!.filter { it.stem in stems }.forEach(gallery::toggle)
        vm.screen = Screen.Gallery
    }

    /** The viewer on the saved photo: Info. */
    @Test fun s23_viewerPhoto() = viewerShot("23_viewer_photo", PHOTO_STEM)

    /** The viewer on the raw video (transport row): Info. */
    @Test fun s24_viewerVideo() = viewerShot("24_viewer_video", VIDEO_STEM)

    /** Share on the open video: its choices and the CSV. */
    @Test fun s24b_viewerShare() {
        openViewer(VIDEO_STEM)
        compose.onNodeWithContentDescription("Share").performClick()
        compose.waitForIdle()
        capture("24b_viewer_share")
    }

    /** The photo's other tabs. */
    @Test fun s23b_viewerColours() = viewerShot("23b_viewer_colours", PHOTO_STEM, ViewerTab.Colours, "Colour range")

    @Test fun s23c_viewerMeasure() = viewerShot("23c_viewer_measure", PHOTO_STEM, ViewerTab.Measure, "Circle")

    /** The longest facts and every line of Readings: a recovered video with a material, a calibration and a flatten, changed while it recorded. */
    @Test fun s23d_viewerReadings() = viewerShot("23d_viewer_readings", saveRecovered(), ViewerTab.Readings, "Unit")

    @Test fun s23e_viewerRecovered() = viewerShot("23e_viewer_recovered", saveRecovered(), ViewerTab.Info, RECOVERED_STEM, mayScroll = true)

    private fun saveRecovered(): String {
        val g = gallery
        val store = FileCaptureStore(File(RuntimeEnvironment.getApplication().cacheDir, "gallery-shots"))
        val video = store.list().first { it.stem == VIDEO_STEM }
        val meta = parseCaptureMeta(store.open(video, CapturePart.META).use { it.readBytes() }.decodeToString())
        val raw = store.open(video, CapturePart.RAW_VIDEO).use { it.readBytes() }
        val target = store.openVideo(RECOVERED_STEM, raw = true)
        target.rawOut!!.write(raw)
        target.finish(
            meta.copy(
                stem = RECOVERED_STEM, rawFile = RECOVERED_STEM + CapturePart.RAW_VIDEO.suffix, recovered = true, material = "Skin", flattenB = 1.2,
                calibration = SavedCalibration(Correction(2.0, 1.0), 122, 298, listOf(40.0 to 42.0), T0), changedDuring = listOf("emissivity", "calibration"),
            ).toJson(), keepVideo = false, keepRaw = true,
        )
        g.loadNow()
        return RECOVERED_STEM
    }

    /** [last]: a text at the end of [tab]. The panel under the picture is there, at once or within a scroll (it once had no height in a short window). */
    private fun viewerShot(name: String, stem: String, tab: ViewerTab = ViewerTab.Info, last: String = stem, mayScroll: Boolean = false) {
        openViewer(stem)
        compose.waitUntil(60_000) {
            shadowOf(android.os.Looper.getMainLooper()).idle() // the facts are read on IO
            compose.onAllNodes(hasText(stem)).fetchSemanticsNodes().isNotEmpty()
        }
        val cell = compose.onNodeWithTag(TOOL_TAG + tab.label)
        runCatching { cell.performScrollTo() } // a short window: the page scrolls
        cell.performClick()
        compose.waitForIdle()
        capture(name, mayScroll)
        val node = compose.onNodeWithText(last)
        runCatching { node.performScrollTo() }
        node.assertIsDisplayed()
    }

    private fun openViewer(stem: String) {
        assumeFalse("normal view only", full)
        val g = gallery
        compose.runOnUiThread { g.open(g.items!!.first { it.stem == stem }) }
        show(0, { vm.screen = Screen.Viewer })
        compose.waitUntil(60_000) {
            shadowOf(android.os.Looper.getMainLooper()).idle() // the viewer publishes from IO: waitUntil alone does not run its posts
            g.viewer?.hasPicture == true && g.viewer?.panelReadings != null
        }
        compose.waitForIdle()
    }

    @Test fun s1_readings() = shot("1_readings", tools = 4)

    /**
     * The launcher icon as launchers mask it: a circle and a squircle at 96 / 56 / 32 dp, then the monochrome layer
     * (themed icons) on a dark and a light wallpaper tone. One row only (main portrait 1.0x): the icon has no text.
     */
    @Test fun s31_appIcon() {
        assumeTrue("one row", phone == "main_port_x1.0")
        val app = RuntimeEnvironment.getApplication()
        val icon = app.getDrawable(io.github.mazengomaa.heatblend.R.mipmap.ic_launcher) as android.graphics.drawable.AdaptiveIconDrawable
        val density = app.resources.displayMetrics.density
        fun masked(sizeDp: Int, round: Boolean, mono: Boolean, bg: Int): androidx.compose.ui.graphics.ImageBitmap {
            val s = (sizeDp * density).toInt()
            val bmp = android.graphics.Bitmap.createBitmap(s, s, android.graphics.Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(bmp)
            val clip = android.graphics.Path().apply {
                val r = android.graphics.RectF(0f, 0f, s.toFloat(), s.toFloat())
                if (round) addOval(r, android.graphics.Path.Direction.CW) else addRoundRect(r, s * 0.3f, s * 0.3f, android.graphics.Path.Direction.CW)
            }
            c.clipPath(clip)
            // Layers are 108 dp of which the middle 72 dp show: draw them 1.5x the icon, centred.
            val pad = s / 4
            fun layer(d: android.graphics.drawable.Drawable, tint: Int? = null) {
                val m = d.mutate()
                if (tint != null) m.setTint(tint)
                m.setBounds(-pad, -pad, s + pad, s + pad)
                m.draw(c)
            }
            if (mono) {
                c.drawColor(bg)
                layer(icon.monochrome!!, if (bg == 0xFF2A2F3A.toInt()) 0xFFD8E2FF.toInt() else 0xFF2A2F3A.toInt())
            } else {
                layer(icon.background)
                layer(icon.foreground)
            }
            return bmp.asImageBitmap()
        }
        val sizes = listOf(96, 56, 32)
        compose.setContent {
            androidx.compose.foundation.layout.Column(
                androidx.compose.ui.Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFF6E7B8B)).padding(16.dp),
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(16.dp),
            ) {
                listOf(
                    Triple(true, false, 0), Triple(false, false, 0),
                    Triple(true, true, 0xFF2A2F3A.toInt()), Triple(true, true, 0xFFD8E2FF.toInt()),
                ).forEach { (round, mono, bg) ->
                    androidx.compose.foundation.layout.Row(
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(16.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    ) {
                        sizes.forEach { d ->
                            androidx.compose.foundation.Image(masked(d, round, mono, bg), null, androidx.compose.ui.Modifier.size(d.dp))
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("build/screens/$phone/31_app_icon.png")
    }

    /**
     * The longest texts each changing value can show (over-range readings in F, a wide manual range, both alarms on,
     * recording), so the picture guard sees wrapped text: the picture must stay where `1_readings` has it.
     */
    private fun longTexts() {
        vm.updateSettings {
            it.copy(unit = TempUnit.F, rangeMode = RangeMode.Manual(-20.0, 550.0), alarmHighC = 550.0, alarmLowC = -20.0)
        }
        vm.recording = RECORDING
    }

    private val longReadings: (Readings) -> Readings = { r ->
        r.copy(
            hotText = ">365.0 °F", coldText = "-4.0 °F", centreText = ">365.0 °F", loText = "-4.0 °F", hiText = "1022.0 °F",
            deltaText = "C1 − B1 = over range", alarm = "High alarm: >365.0 °F",
            toolRows = r.toolRows.map { it.copy(text = ">365.0 °F", maxText = ">365.0 °F", minText = "-4.0 °F", avgText = ">365.0 °F") },
        )
    }

    @Test fun s1c_longTexts() = shot("1c_long_texts", tools = 6, edit = longReadings) { longTexts() }
    @Test fun s1c_longRange() = shot("1c_long_range", tools = 6, edit = longReadings) { longTexts(); vm.panel = Panel.Range }
    @Test fun s1c_longAlarms() = shot("1c_long_alarms", tools = 6, edit = longReadings) {
        longTexts(); vm.panel = Panel.Measure; vm.measureTab = MeasureTab.Alarms
    }
    @Test fun s1c_longDelta() = shot("1c_long_delta", tools = 6, edit = longReadings) {
        longTexts(); vm.panel = Panel.Measure; vm.measureTab = MeasureTab.Delta
    }
    @Test fun s1c_longTools() = shot("1c_long_tools", tools = 6, edit = longReadings) {
        longTexts(); vm.panel = Panel.Measure; vm.measureTab = MeasureTab.Tools
    }
    @Test fun s1c_fullLong() {
        assumeTrue("full-screen rows only", full)
        show(6, { longTexts(); vm.fullScreen = true }, longReadings)
        capture("1c_full_long")
    }

    @Test fun s1b_readings6() = shot("1b_readings_6", tools = 6)
    @Test fun s2_measureTools6() = shot("2_measure_tools_6", tools = 6) { vm.panel = Panel.Measure; vm.measureTab = MeasureTab.Tools }
    @Test fun s3_measureDelta() = shot("3_measure_delta_line", tools = 4) { vm.panel = Panel.Measure; vm.measureTab = MeasureTab.Delta }
    @Test fun s4_measureMarkers() = shot("4_measure_markers", tools = 2) { vm.panel = Panel.Measure; vm.measureTab = MeasureTab.Markers }
    @Test fun s5_measureAlarms() = shot("5_measure_alarms", tools = 2) {
        vm.panel = Panel.Measure; vm.measureTab = MeasureTab.Alarms; vm.updateSettings { it.copy(alarmHighC = 60.0) }
    }
    @Test fun s6_keypad() {
        assumeFalse("normal view only", full)
        show(0, { vm.panel = Panel.Measure; vm.measureTab = MeasureTab.Alarms })
        compose.onNodeWithText("60.0 C").apply { runCatching { performScrollTo() } }.performClick() // the tab may scroll
        compose.waitForIdle()
        capture("6_keypad")
        for (key in listOf("7", "Done")) { // the clip check looks at the width of a text only
            val n = compose.onNodeWithText(key).fetchSemanticsNode()
            val t = ArrayList<TextLayoutResult>().also { n.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(it) }.single()
            val line = t.multiParagraph.height
            if (line > n.size.height + 1) fail("$phone: key \"$key\" is cut: line $line px, key ${n.size.height} px")
        }
    }
    @Test fun s7_palette() = shot("7_palette") { vm.panel = Panel.Palette }
    @Test fun s8_range() = shot("8_range") { vm.panel = Panel.Range }
    /** The Range panel's shutter menu open (Shutter now, Hold). */
    @Test fun s8c_rangeCamMenu() {
        assumeFalse("normal view only", full)
        show(0, { vm.panel = Panel.Range })
        compose.onNode(hasContentDescription("Shutter")).performClick()
        compose.waitForIdle()
        captureScreenRoboImage("build/screens/$phone/8c_range_cam_menu.png") // the menu is its own popup window
    }

    @Test fun s10_rangeManual() = shot("10_range_manual") {
        vm.panel = Panel.Range; vm.updateSettings { it.copy(rangeMode = RangeMode.Manual(23.3, 29.7)) }
    }
    /** The longest numbers: Manual over the whole High range, in F. */
    @Test fun s10c_rangeManualF() = shot("10c_range_manual_f") {
        vm.panel = Panel.Range
        vm.updateSettings { it.copy(rangeLock = RangeLock.High, unit = TempUnit.F, rangeMode = RangeMode.Manual(-20.0, 550.0)) }
    }
    @Test fun s8b_rangeCameraHighF() = shot("8b_range_camera_high_f") {
        vm.panel = Panel.Range; vm.updateSettings { it.copy(rangeLock = RangeLock.High, unit = TempUnit.F) }
    }
    @Test fun s11_smallTarget() = shot("11_small_target", tools = 6, edit = { it.copy(smallTarget = true) }) {
        vm.panel = Panel.Measure; vm.measureTab = MeasureTab.Tools
    }

    /** The recorded frame's centre in camera C (what the render thread would publish as [CalSample.cameraC]). */
    private fun frameCentreC(): Double {
        val r = LiveRenderer(TestFrames.raw("wall_01.bin"), { false }, { true })
        r.renderFrame()
        return r.extremes.centreRaw / 64.0 - 273.15
    }

    @Test fun s12_calibrate() = shot("12_calibrate") {
        vm.panel = Panel.Calibrate; vm.calSample = CalSample(frameCentreC(), steady = true, smallTarget = true)
    }
    @Test fun s12b_calibrateFrozen() = shot("12b_calibrate_frozen") {
        vm.panel = Panel.Calibrate; vm.calSample = CalSample(frameCentreC(), steady = true, smallTarget = true); vm.frozen = true
    }
    @Test fun s13b_emissivityFrozen() = shot("13b_emissivity_frozen") {
        vm.panel = Panel.Emissivity; vm.calSample = CalSample(frameCentreC(), steady = false, smallTarget = true); vm.frozen = true
    }
    @Test fun s13_emissivity() = shot("13_emissivity") {
        vm.panel = Panel.Emissivity; vm.calSample = CalSample(frameCentreC(), steady = false, smallTarget = false)
    }
    @Test fun s14_emissivityTape() {
        assumeFalse("normal view only", full)
        show(2, { vm.panel = Panel.Emissivity })
        compose.onNodeWithText("Tape").performClick()
        compose.waitForIdle()
        capture("14_emissivity_tape")
    }
    @Test fun s15_measureFlatten() = shot("15_measure_flatten", tools = 2) { vm.panel = Panel.Measure; vm.measureTab = MeasureTab.Flatten }
    @Test fun s15c_flattenOn() = shot("15c_flatten_on", tools = 2) {
        vm.panel = Panel.Measure; vm.measureTab = MeasureTab.Flatten
        val ring = ShortArray(RADIUS_SQ.size) { ((25.0 + 1.2 * RADIUS_SQ[it] + 273.15) * 64).toInt().toShort() }
        CameraRuntime.get(RuntimeEnvironment.getApplication()).flatten.flatten(vm.currentGain, ring)
    }
    /** The messages a tap brings (kept in the view model, so the panel makes room for them) are whole too. */
    @Test fun s15b_flattenRefused() = shot("15b_flatten_refused", tools = 2) {
        vm.panel = Panel.Measure; vm.measureTab = MeasureTab.Flatten; vm.work.flattenNote = FLATTEN_REFUSED
    }
    @Test fun s10b_rangeNoPicture() = shot("10b_range_no_picture", edit = { it.copy(lockRange = null) }) {
        vm.panel = Panel.Range; vm.work.rangeNoPicture = true
    }
    @Test fun s26i_blendDenied() = shot("26i_blend_denied") { vm.panel = Panel.Blend; vm.work.blendDenied = true }

    private fun settings(page: SettingsPage?) { vm.screen = Screen.Settings; vm.settingsPage = page }

    @Test fun s16b_settingsMenu() = shot("16b_settings_menu") { settings(null) }
    @Test fun s16_settingsMeasuring() = shot("16_settings_measuring") {
        settings(SettingsPage.Measuring)
        vm.updateSettings { it.copy(materialName = "Human skin") }
    }
    /** The emissivity card with two materials of the user, one with a long name, and one of the table in use. */
    @Test fun s16d_settingsEmissivity() {
        assumeFalse("normal view only", full)
        show(0, {
            settings(SettingsPage.Measuring)
            vm.saveMaterial(Material("My heatsink", 0.88)); vm.saveMaterial(Material("Radiator, white, in the living room", 0.93))
            vm.updateSettings { it.copy(emissivity = 0.07, materialName = "Steel, polished") }
        })
        compose.onNode(hasText("Emissivity") and hasClickAction()).performClick()
        compose.waitForIdle()
        capture("16d_settings_emissivity")
    }
    @Test fun s30_settingsPicture() = shot("30_settings_picture") {
        settings(SettingsPage.Picture)
        vm.updateSettings { it.copy(smoothing = 4) }
    }
    @Test fun s30c_settingsFocus() = shot("30c_settings_focus") { settings(SettingsPage.Focus) }
    /** The keypad over Settings, for a temperature and for the distance. */
    @Test fun s16e_settingsKeypadAmbient() = keypadShot("16e_settings_keypad_ambient", "Ambient")
    @Test fun s16f_settingsKeypadDistance() = keypadShot("16f_settings_keypad_distance", "Distance")

    private fun keypadShot(name: String, row: String) {
        assumeFalse("normal view only", full)
        show(0, { settings(SettingsPage.Measuring) })
        compose.onNode(hasText(row) and hasClickAction()).apply { performScrollTo(); performClick() }
        compose.waitForIdle()
        capture(name)
        compose.onNodeWithText("Done").assertIsDisplayed()
    }

    @Test fun s16c_settingsApp() = shot("16c_settings_app") { settings(SettingsPage.App) }

    /** Measure > Tools with Draw off (as after every start), then on and the picture pinched to about 3x. */
    @Test fun s2b_measureDrawOff() = shot("2b_measure_draw_off") { vm.panel = Panel.Measure; vm.measureTab = MeasureTab.Tools }
    @Test fun s2c_zoomed() {
        show(4, { vm.panel = Panel.Measure; vm.measureTab = MeasureTab.Tools; vm.drawTools = true; vm.fullScreen = full })
        compose.onNodeWithTag(PICTURE_TAG).performTouchInput {
            down(0, center - Offset(60f, 0f)); down(1, center + Offset(60f, 0f))
            for (d in 70..200 step 10) {
                updatePointerTo(0, center - Offset(d.toFloat(), 0f)); updatePointerTo(1, center + Offset(d.toFloat(), 0f)); move()
            }
            up(0); up(1)
        }
        compose.waitForIdle()
        capture("2c_zoomed")
    }

    /** Smooth picture 4x on the live view (the test renders it as the live loop would). */
    @Test fun s30b_smooth4x() = shot("30b_smooth_4x", tools = 2) { vm.updateSettings { it.copy(smoothing = 4) } }

    /** The same picture without the noise filter and the detail boost, to compare with 30b. */
    @Test fun s30f_unfiltered() = shot("30f_smooth_4x_unfiltered", tools = 2) {
        vm.updateSettings { it.copy(smoothing = 4, noiseFilter = false, detailBoost = false) }
    }

    /** The readings with the capture row under them and a photo's "Saved" message over the picture. */
    @Test fun s17_photoSaved() = shot("17_photo_saved", tools = 4) { vm.captureMessage = SAVED }

    /** The capture row with Video and its switches (Raw on, Mic off), 4 tools. */
    @Test fun s19_videoSwitches() = shot("19_video_switches", tools = 4) { vm.updateSettings { it.copy(recordRaw = true) } }

    /** Recording: Stop (red) where Video was, the switches' space kept empty, the red dot and elapsed time on the status line; 6 tools. */
    @Test fun s20_recording() = shot("20_recording", tools = 6) { vm.recording = RECORDING }

    /** Full screen while recording: Stop in the band, the red dot on the status line (full-screen rows only). */
    @Test fun s21_fullRecording() {
        assumeTrue("full-screen rows only", full)
        show(6, { vm.fullScreen = true; vm.recording = RECORDING })
        capture("21_full_recording")
    }

    /** Full screen with everything on: all markers, 6 tools, the Δ row (only in the full-screen rows). */
    @Test fun s9_full() {
        assumeTrue("full-screen rows only", full)
        show(6, { vm.fullScreen = true })
        capture("9_full")
    }

    /** Full screen with 6 tools and a photo's "Saved" message in the band (full-screen rows only). */
    @Test fun s18_fullPhotoSaved() {
        assumeTrue("full-screen rows only", full)
        show(6, { vm.fullScreen = true; vm.captureMessage = SAVED })
        capture("18_full_photo_saved")
    }

    companion object {
        private val T0 = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).parse("20261109_101500")!!.time
        private const val DAY_MS = 24 * 3600_000L
        private const val PHOTO_STEM = "HeatBlend_20261109_101500"
        private const val VIDEO_STEM = "HeatBlend_20261109_101600"
        private const val RECOVERED_STEM = "HeatBlend_20261109_102000"

        /**
         * The gallery's captures, made by the real code: a photo through [PhotoTaker] (4 tools, Δ pair), a 30-frame raw
         * video (no MP4, as after an encoder error), a damaged item (a sidecar alone), a photo without raw and one taken
         * sideways; two photos of the day before.
         */
        fun saveCaptures(store: FileCaptureStore) {
            val frame = TestFrames.raw("wall_01.bin")
            val shapes = listOf(Shape.Spot(128, 96), Shape.Spot(60, 150), Shape.Line(20, 30, 120, 60), Shape.Box(170, 110, 230, 160))
            var tl = ToolList()
            shapes.forEach { tl = tl.add(it)!! }
            tl = tl.withDelta(1 to 2)
            val st = LiveSettings()
            val cfg = RenderConfig(scale = TempScale(Gain.HIGH, st.unit), tools = tl.tools)
            val r = LiveRenderer(frame, { false }, { true }, config = { cfg })
            r.renderFrame()
            val readings = buildReadings(r, cfg, null, null, tl.deltaPair, withProfile = true)
            val taker = PhotoTaker(store)
            fun photo(time: Long, orientation: Orientation) = taker.save(PhotoJob(
                time, frame.copyOf(), r.pixels.copyOf(), readings, st, tl.tools, orientation, Gain.HIGH, null, null,
                tl.deltaPair, 60_000, false, "Normal", "test",
            ))
            photo(T0, Orientation.DEFAULT)
            val jpeg = store.open(store.list().single(), CapturePart.RENDERED).use { it.readBytes() }
            val noRaw = store.newStem(T0 - 60_000)
            store.savePhoto(noRaw, jpeg, null, "{\"kind\":\"photo\",\"stem\":\"$noRaw\"}", null)
            photo(T0 - 120_000, Orientation(0, false))
            photo(T0 - DAY_MS, Orientation.DEFAULT)
            photo(T0 - DAY_MS - 60_000, Orientation(2, false))
            val stem = store.newStem(T0 + 60_000)
            val target = store.openVideo(stem, raw = true)
            val w = RawVideoWriter(target.rawOut!!)
            val f = ShortArray(frame.size)
            for (i in 0 until 30) {
                for (k in frame.indices) f[k] = ((frame[k].toInt() and 0xFFFF) + i * 8).toShort()
                w.write(i * 40_000_000L, f, highGain = true, ffc = false)
            }
            w.close()
            val meta = captureMeta(
                kind = "video", stem = stem, timeMs = T0 + 60_000, app = "test", gain = Gain.HIGH, settings = st, calibration = null,
                flattenB = null, orientation = Orientation.DEFAULT, tools = tl.tools.take(2), deltaPair = 1 to 2,
                msSinceStreamStart = 90_000, settling = false,
            ).copy(rawFile = stem + CapturePart.RAW_VIDEO.suffix, frames = 30, durationMs = 1160, ok = false, error = "encoder_error")
            target.finish(meta.toJson(), keepVideo = false, keepRaw = true)
            val damaged = store.newStem(T0 + 120_000)
            store.saveText(damaged + CapturePart.META.suffix, CapturePart.META.mime, "{\"kind\":\"photo\",\"stem\":\"$damaged\"}")
        }

        private const val SAVED = "Saved HeatBlend_20261109_101500"
        private val RECORDING = RecState.Recording("HeatBlend_20261109_101500", 0, 1600, 2, rawOn = true, audioOn = false, elapsedMs = 65_000)

        /**
         * Phone, window qualifiers, font scale, full screen. Normal windows are the screen minus the system bars; full
         * screen hides the bars but keeps the camera cut-out (Android 17 phone: 37 dp), so it gets the screen minus that.
         */
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun phones(): List<Array<Any>> {
            // name, normal portrait, normal landscape, full portrait, full landscape
            val sizes = listOf(
                listOf("small", "w360dp-h568dp-port", "w592dp-h336dp-land", "w360dp-h616dp-port", "w616dp-h360dp-land"),
                listOf("main", "w411dp-h806dp-port", "w843dp-h374dp-land", "w411dp-h854dp-port", "w854dp-h411dp-land"),
                listOf("large", "w480dp-h920dp-port", "w952dp-h444dp-land", "w480dp-h970dp-port", "w970dp-h480dp-land"),
            )
            // Half a split screen, phone upright and turned; the bars stay in full screen there. Both the usual
            // font and the largest: the sizes between are covered by the whole windows.
            val splits = listOf(
                listOf("split_main", "w411dp-h412dp-port", "w415dp-h374dp-land", "w411dp-h412dp-port", "w415dp-h374dp-land"),
                listOf("split_small", "w360dp-h361dp-port", "w300dp-h299dp-land", "w360dp-h361dp-port", "w300dp-h299dp-land"),
            )
            val rows = sizes.map { it to listOf(1.0f, 1.2f, 1.5f, 2.0f) } + splits.map { it to listOf(1.0f, 2.0f) }
            val only = Regex(System.getProperty("screenRows").orEmpty())
            return rows.flatMap { (size, fonts) ->
                val (name, port, land, fullPort, fullLand) = size
                fonts.flatMap { f ->
                    listOf(
                        arrayOf<Any>("${name}_port_x$f", "$port-xxhdpi", f, false),
                        arrayOf<Any>("${name}_land_x$f", "$land-xxhdpi", f, false),
                        arrayOf<Any>("${name}_full_port_x$f", "$fullPort-xxhdpi", f, true),
                        arrayOf<Any>("${name}_full_land_x$f", "$fullLand-xxhdpi", f, true),
                    )
                }
            }.filter { only.containsMatchIn(it[0] as String) }
        }
    }
}
