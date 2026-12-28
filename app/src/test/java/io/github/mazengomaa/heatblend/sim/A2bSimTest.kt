package io.github.mazengomaa.heatblend.sim

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.core.CAL_AMBIENT_TEXT
import io.github.mazengomaa.heatblend.core.CAL_EMS_TEXT
import io.github.mazengomaa.heatblend.core.CAL_OK_TEXT
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.Material
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.live.MeasureTab
import io.github.mazengomaa.heatblend.live.Screen
import io.github.mazengomaa.heatblend.live.SettingsPage
import io.github.mazengomaa.heatblend.ui.FLATTEN_FROZEN
import io.github.mazengomaa.heatblend.ui.FLATTEN_REFUSED
import io.github.mazengomaa.heatblend.ui.roundEmissivity
import io.github.mazengomaa.heatblend.usb.ConnState
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The measuring tools on the JVM: the real app (MainActivity, its screens, view model, USB session
 * and commands) on a [SimCamera], tapped through the UI, on the Android 17 phone window at font 1.2. Each
 * test is one step and writes what it saw to build/a2b-sim/<step>.md, with screenshots beside it. What
 * only the real camera can answer (its ε model, its real error and vignette, timings) needs a phone.
 * Run: ./gradlew.bat testDebugUnitTest --tests "*A2bSimTest" -Psim
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = PORTRAIT)
class A2bSimTest {
    private val sim = SimCamera()
    private val host = FakeUsbHost()
    private val compose = createAndroidComposeRule<MainActivity>()

    /** The simulated camera is in place before MainActivity starts (it connects at launch). */
    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            assumeTrue("the simulated phone test runs only with -Psim", System.getProperty("sim") == "true")
            RuntimeEnvironment.setFontScale(1.2f) // a larger font
            CameraRuntime.installForTest(ApplicationProvider.getApplicationContext(), CameraRuntime.TestLink(sim, host))
        }
    }).around(compose)

    private val app by lazy { SimApp(compose, sim, host) }

    /** A round object of [tC] / [eps] in the middle, on a wall at the room temperature. */
    private fun mug(tC: Double, eps: Double, r: Int = 55) = SimCamera.Scene { x, y ->
        val dx = x - 128
        val dy = y - 96
        if (dx * dx + dy * dy <= r * r) tC to eps else sim.roomC to 0.95
    }

    // ---- UI helpers ----

    private fun centre(): Double = num(app.vm.panelReadings?.centreText)

    /** Settings on its Measuring page. */
    private fun openSettings() {
        app.tap("Settings")
        app.tap("Measuring")
    }

    /** Back to the live view, page by page. */
    private fun back() {
        while (app.vm.screen != Screen.Live) {
            compose.onNodeWithContentDescription("Back").performClick()
            compose.waitForIdle()
        }
    }

    /**
     * Settings > Measuring > Emissivity > Type a value. Robolectric never goes idle while a dialog's text field is shown, so this does what the
     * dialog's Set does (EmissivityCard); the dialog itself is checked on the phone.
     */
    private fun typeEmissivity(v: String) {
        compose.runOnUiThread { app.vm.updateSettings { it.copy(emissivity = roundEmissivity(v.toDouble()), materialName = null) } }
        compose.waitForIdle()
    }

    private fun typeAmbient(v: String) {
        app.tap("Ambient")
        app.type(v)
    }

    private fun pickMaterial(name: String) {
        app.tap("Emissivity")
        app.tap(name)
    }

    /** Text of the first node containing [part], or "" (merged tree). */
    private fun textWith(part: String): String =
        compose.onAllNodes(hasText(part, substring = true)).fetchSemanticsNodes()
            .firstOrNull()?.config?.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()

    private fun shown(part: String) = compose.onAllNodes(hasText(part, substring = true)).fetchSemanticsNodes().isNotEmpty()

    /** Closes the open Calibrate / Find emissivity panel, which goes back to Settings, and returns to the live view. */
    private fun closePanel() {
        app.tap("Close")
        back()
    }

    /** Settings > Measuring > Calibrate: back on the live view with the panel open. */
    private fun openCalibrate() {
        openSettings()
        app.tap("Calibrate")
    }

    /** Runs frames until Steady shows (up to [maxS] s); true when it came. */
    private fun waitSteady(maxS: Double = 5.0): Boolean {
        var t = 0.0
        while (t < maxS) {
            app.seconds(0.4)
            t += 0.4
            if (app.vm.calSample?.steady == true && shown("Steady")) return true
        }
        return false
    }

    /** The open panel's True button: "Type C" before a value is typed, else the value. Types [trueC] on the keypad. */
    private fun typeTrue(trueC: String, unit: String = "C") {
        val typed = app.vm.work.calibrate.trueC ?: app.vm.work.emissivity.trueC
        app.tap(typed?.let { f1(if (unit == "F") it * 9 / 5 + 32 else it) + " $unit" } ?: "Type $unit")
        app.type(trueC)
    }

    /** In the open Calibrate panel: types [trueC], waits for Steady and takes point [n]. */
    private fun takePoint(trueC: String, n: Int, r: StepReport) {
        typeTrue(trueC)
        val steady = waitSteady()
        r.check("point $n: \"Steady\" shown on a still target", steady, "camera ${textWith("Camera ")}")
        app.tap("Take point $n")
    }

    private fun corr(): String = textWith("P1").ifEmpty { textWith("Saved") }

    /** Settings > Measuring > Calibrate, one point against [trueC] on the current scene, Save. */
    private fun calibrateOnePoint(trueC: String, r: StepReport) {
        openCalibrate()
        takePoint(trueC, 1, r)
        r.note("correction shown before Save: \"${corr()}\"")
        app.tap("Save")
        app.seconds(0.4)
        closePanel()
    }

    private fun epsOf(text: String) = num(text.substringAfter("ε "))

    // ---- the steps ----

    @Test fun step01_settingsCameraShowsValues() {
        val r = StepReport("step01", "Settings > Measuring shows ε 0.95, distance and ambient; sent at connect")
        app.startStreaming()
        r.check("connect sends ε, distance and ambient", sim.tpdWrites.toList().sorted() == listOf("0=128", "1=298", "3=122"),
            "set_tpd writes ${sim.tpdWrites.toList()} (ems 122 = 0.95, distance 128 = 1.00 m, tu 298 = 25 C)")
        openSettings()
        r.check("ε shown", shown("0.95"), "\"0.95\"")
        r.check("distance shown", shown("1.00 m"))
        r.check("ambient shown", shown("25.0 °C"))
        app.shot("step01_settings")
        back()
        r.check("back on the live view with a picture", app.vm.hasPicture, "status \"${app.status()}\"")
        app.shot("step01_live")
        r.finish()
    }

    @Test fun step02_emissivityChangesTheReadingAtOnce() {
        val r = StepReport("step02", "Warm mug (40 C): ε 0.50 raises the reading at once, 0.95 brings it back")
        sim.scene = mug(40.0, 0.95)
        app.startStreaming()
        app.seconds(0.4)
        val at95 = centre()
        r.check("mug reads its temperature at ε 0.95", abs(at95 - 40.0) < 0.3, "centre ${f1(at95)} C, true 40.0 C")
        openSettings()
        typeEmissivity("0.50")
        r.check("ε 0.50 sent at once", sim.ems == 64, "camera ems ${sim.ems}")
        back()
        app.seconds(0.4)
        val at50 = centre()
        r.check("reading jumps up", at50 > at95 + 5, "centre ${f1(at50)} C (sim model ${f1(sim.shownC(128, 96))} C)")
        app.shot("step02_eps050")
        openSettings()
        typeEmissivity("0.95")
        back()
        app.seconds(0.4)
        val again = centre()
        r.check("ε 0.95 again: reading returns", abs(again - at95) < 0.3, "centre ${f1(again)} C")
        r.finish()
    }

    @Test fun step03_materialPicker() {
        val r = StepReport("step03", "Material list: a metal changes ε and the reading; back to the 0.95 one")
        sim.scene = mug(40.0, 0.95)
        app.startStreaming()
        app.seconds(0.4)
        val before = centre()
        openSettings()
        pickMaterial("Steel, oxidised")
        val st = app.vm.settings.value
        r.check("ε line shows the material", shown("0.79") && shown("Steel, oxidised"),
            "settings ε ${st.emissivity}, material ${st.materialName}")
        r.check("ε sent", sim.ems == 101, "camera ems ${sim.ems}")
        app.shot("step03_material")
        back()
        app.seconds(0.4)
        val metal = centre()
        r.check("reading changes", abs(metal - before) > 1.0, "${f1(before)} -> ${f1(metal)} C")
        openSettings()
        pickMaterial("Black electrical tape")
        r.check("back to 0.95", app.vm.settings.value.emissivity == 0.95 && sim.ems == 122)
        back()
        app.seconds(0.4)
        r.check("reading back", abs(centre() - before) < 0.3, "${f1(centre())} C")
        r.finish()
    }

    @Test fun step04_calibratePointOne() {
        val r = StepReport("step04", "Calibrate point 1 on a taped hot mug (60 C; the sim camera reads 1.5 C low)")
        sim.errorOffsetC = -1.5
        sim.scene = mug(60.0, 0.95)
        app.startStreaming()
        openCalibrate()
        app.shot("step04_panel")
        takePoint("60.0", 1, r)
        val c = corr()
        val expect = 60.0 - sim.shownC(128, 96)
        r.check("correction shown", c.endsWith("+${f1(expect)} C"), "\"$c\" (sim camera reads ${f1(sim.shownC(128, 96))} C: 1.5 C low plus ε 0.95 sent as 122/128 = 0.953)")
        app.shot("step04_point1")
        app.tap("Save")
        app.seconds(0.6)
        val saved = app.rt.calibrations.value[Gain.HIGH]
        r.check("saved", saved != null, "a ${saved?.correction?.a?.let(::f2)}, b ${saved?.correction?.b?.let(::f2)}")
        r.check("status shows Cal ✓", app.status().contains(CAL_OK_TEXT), "status \"${app.status()}\"")
        r.check("centre marker now reads the true value", abs(centre() - 60.0) < 0.3, "centre ${f1(centre())} C")
        app.shot("step04_saved")
        r.finish()
    }

    @Test fun step05_rotationKeepsTheWork() {
        val r = StepReport("step05", "Rotate with Calibrate open and a point taken: points and typed value stay")
        sim.scene = mug(60.0, 0.95)
        app.startStreaming()
        openCalibrate()
        typeTrue("60.0")
        val act = compose.activity
        RuntimeEnvironment.setQualifiers(LANDSCAPE)
        compose.waitForIdle()
        app.seconds(0.4)
        r.check("activity not recreated (manifest configChanges)", compose.activity === act)
        r.check("typed value kept", app.vm.work.calibrate.trueC == 60.0 && shown("60.0 C"), "true ${app.vm.work.calibrate.trueC}")
        app.shot("step05_landscape_typed")
        waitSteady()
        app.tap("Take point 1")
        r.note("Take point clears the typed value (the next point needs its own)")
        RuntimeEnvironment.setQualifiers(PORTRAIT)
        compose.waitForIdle()
        app.seconds(0.4)
        val w = app.vm.work.calibrate
        r.check("point kept", w.points.size == 1, "points ${w.points}")
        r.check("panel shows point 1 and offers point 2", shown("P1") && shown("Take point 2"))
        app.shot("step05_portrait_point")
        r.finish()
    }

    @Test fun step06_fahrenheit() {
        val r = StepReport("step06", "°F: Calibrate shows the camera value, typed value and saved correction in F")
        sim.errorOffsetC = -1.5
        sim.scene = mug(60.0, 0.95)
        app.startStreaming()
        calibrateOnePoint("60.0", r)
        openSettings()
        app.tap("°F")
        app.tap("Calibrate")
        app.seconds(0.6)
        val cam = textWith("Camera ")
        val camF = sim.shownC(128, 96) * 9 / 5 + 32
        r.check("camera value in F", cam.endsWith(" F") && abs(num(cam) - camF) < 0.3, "\"$cam\" (sim ${f1(camF)} F)")
        val saved = textWith("Saved correction")
        val a = app.rt.calibrations.value[Gain.HIGH]?.correction?.a ?: Double.NaN
        r.check("saved correction in F (a difference: x 9/5, no +32)", saved.endsWith("+${f1(a * 9 / 5)} F"), "\"$saved\" (${f2(a)} C)")
        typeTrue("140", "F")
        r.check("typed value shown in F", shown("140.0 F"))
        r.check("typed value stored as C", app.vm.work.calibrate.trueC?.let { abs(it - 60.0) < 0.01 } == true,
            "${app.vm.work.calibrate.trueC} C")
        app.shot("step06_fahrenheit")
        closePanel()
        openSettings()
        app.tap("°C")
        back()
        r.check("back to C", app.vm.settings.value.unit == TempUnit.C)
        r.finish()
    }

    @Test fun step07_calBadgeFollowsEmissivityAndAmbient() {
        val r = StepReport("step07", "Cal ⚠ when ε or ambient changes, Cal ✓ when set back, Reset removes it")
        sim.scene = mug(60.0, 0.95)
        app.startStreaming()
        calibrateOnePoint("60.0", r)
        r.check("Cal ✓ after Save", app.status().contains(CAL_OK_TEXT), "\"${app.status()}\"")
        openSettings(); typeEmissivity("0.90"); back(); app.seconds(0.3)
        r.check("ε 0.90: Cal ⚠ ε changed", app.status().contains(CAL_EMS_TEXT), "\"${app.status()}\"")
        app.shot("step07_eps_changed")
        openSettings(); typeEmissivity("0.95"); back(); app.seconds(0.3)
        r.check("ε back: Cal ✓", app.status().contains(CAL_OK_TEXT), "\"${app.status()}\"")
        openSettings(); typeAmbient("20"); back(); app.seconds(0.3)
        r.check("ambient 20 C: Cal ⚠ ambient changed", app.status().contains(CAL_AMBIENT_TEXT), "\"${app.status()}\"")
        r.check("ambient sent", sim.tu == 293, "camera tu ${sim.tu}")
        openSettings(); typeAmbient("25"); back(); app.seconds(0.3)
        r.check("ambient back: Cal ✓", app.status().contains(CAL_OK_TEXT), "\"${app.status()}\"")
        openCalibrate()
        app.tap("Reset to camera values")
        app.seconds(0.3)
        r.check("Reset: badge gone", !app.status().contains("Cal"), "\"${app.status()}\"")
        r.check("Reset: panel says so", shown("Back to the camera's values"))
        r.finish()
    }

    @Test fun step08_twoPoints() {
        val r = StepReport("step08", "Two points (hot mug 60 C, ice water 0 C; sim camera = 0.97 x true − 1.0)")
        sim.errorSlope = 0.97
        sim.errorOffsetC = -1.0
        sim.scene = mug(60.0, 0.95)
        app.startStreaming()
        openCalibrate()
        takePoint("60.0", 1, r)
        sim.scene = mug(0.0, 0.97)
        takePoint("0", 2, r)
        val c = corr()
        r.check("correction has offset and slope", c.contains("x"), "\"$c\"")
        app.shot("step08_two_points")
        app.tap("Save")
        app.seconds(0.6)
        // The two calibration targets again: they must read true.
        for ((t, e) in listOf(60.0 to 0.95, 0.0 to 0.97)) {
            sim.scene = mug(t, e)
            app.seconds(0.4)
            r.check("reads ${f1(t)} C (ε $e target) after Save", abs(centre() - t) < 0.3, "centre ${f1(centre())} C")
        }
        // Other temperatures on the tape (ε 0.95). Not exact: point 2 was ice (ε 0.97, not the 0.95 set) in a 22 C room
        // with the ambient left at 25 C, so the fit carries that error. Within 1 C here; the numbers go in the report.
        for (t in listOf(0.0, 30.0, 90.0)) {
            sim.scene = mug(t, 0.95)
            app.seconds(0.4)
            r.check("tape at ${f1(t)} C reads within 1 C", abs(centre() - t) < 1.0, "centre ${f1(centre())} C")
        }
        app.tap("Reset to camera values")
        r.check("Reset", app.rt.calibrations.value.isEmpty())
        r.finish()
    }

    @Test fun step09_findEmissivity() {
        val r = StepReport("step09", "Find emissivity: bare metal mug (true ε 0.30, 70 C), black tape on its left part")
        sim.roomC = 25.0 // the app's default ambient (see the note)
        sim.scene = SimCamera.Scene { x, y ->
            val dx = x - 128
            val dy = y - 96
            when {
                dx * dx + dy * dy > 70 * 70 -> 25.0 to 0.95
                x < 100 -> 70.0 to 0.95 // black tape
                else -> 70.0 to 0.30 // bare metal, under the centre spot
            }
        }
        app.startStreaming()
        app.seconds(0.4)
        val bareBefore = centre()
        openSettings()
        app.tap("Find emissivity")
        app.seconds(0.6)
        typeTrue("70")
        app.seconds(0.4)
        val res = textWith("ε 0.")
        r.check("a. thermocouple method gives ε", abs(epsOf(res) - 0.30) <= 0.02, "\"$res\"")
        app.shot("step09a_thermocouple")
        app.tap("Apply")
        app.seconds(0.6)
        val e1 = app.vm.settings.value.emissivity
        r.check("Apply sets ε", abs(e1 - 0.30) <= 0.02, "ε $e1, camera ems ${sim.ems}")
        val bareAfter = centre()
        r.check("bare metal now reads near the thermocouple", abs(bareAfter - 70.0) < 1.0,
            "before ${f1(bareBefore)} C, after ${f1(bareAfter)} C, thermocouple 70.0 C")
        // b. Tape method: one spot on the tape, one on the bare metal (placed through the view model; a tap does it on the phone).
        app.vm.addTool(Shape.Spot(70, 96))
        app.vm.addTool(Shape.Spot(160, 96))
        app.tap("Tape")
        app.seconds(0.4)
        compose.onAllNodes(hasText("Pick") and hasClickAction())[0].performClick()
        compose.waitForIdle()
        app.tap("S1")
        compose.onAllNodes(hasText("Pick") and hasClickAction())[0].performClick()
        compose.waitForIdle()
        app.tap("S2")
        app.seconds(0.6)
        val tapeRes = textWith("ε 0.")
        r.check("b. tape method gives ε", abs(epsOf(tapeRes) - 0.30) <= 0.02, "\"$tapeRes\" (read at ε $e1)")
        app.shot("step09b_tape")
        r.check("c. both methods agree", abs(epsOf(tapeRes) - epsOf(res)) <= 0.02)
        // What the name dialog's Save does (see typeEmissivity: no dialog text fields on the JVM).
        val found = epsOf(tapeRes)
        compose.runOnUiThread { app.vm.saveMaterial(Material("Mug metal", found, user = true)) }
        r.check("saved as material", app.vm.userMaterials.value.any { it.name == "Mug metal" }, "${app.vm.userMaterials.value}")
        r.note("the sim's room equals the app's ambient (25 C); in a room that differs from Ambient, ε comes out off")
        r.finish()
    }

    private val flattenButton = (hasText("Flatten") or hasText("Redo")) and hasClickAction() and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    private fun tapFlatten() {
        compose.onNode(flattenButton).performClick()
        app.waitUntil("flatten done") { app.vm.flatB != null || shown("Not uniform enough") }
        app.seconds(0.3)
    }

    private fun spot(id: Int) = app.vm.panelReadings?.toolRows?.firstOrNull { it.id == id }?.valueC ?: Double.NaN

    @Test fun step10_flatten() {
        val r = StepReport("step10", "Flatten: lens cap (corners +1.5 C) flattened; busy scene refused; disabled while frozen")
        sim.vignetteC = 1.5
        sim.scene = SimCamera.Scene { _, _ -> 25.0 to 1.0 }
        app.startStreaming()
        app.vm.addTool(Shape.Spot(3, 3))
        app.vm.addTool(Shape.Spot(128, 96))
        app.seconds(0.4)
        val ringBefore = spot(1) - spot(2)
        r.check("corners brighter before", ringBefore > 1.0, "corner − centre ${f1(ringBefore)} C")
        app.tap("Measure")
        app.tap("Flatten") // the sub-tab
        app.shot("step10_before")
        tapFlatten()
        val ringAfter = spot(1) - spot(2)
        r.check("corners flat after", abs(ringAfter) < 0.3, "corner − centre ${f1(ringAfter)} C, b ${app.vm.flatB?.let(::f2)}")
        r.check("status shows Flat", app.status().contains("Flat"), "\"${app.status()}\"")
        app.shot("step10_flat")
        sim.scene = mug(60.0, 0.95)
        app.seconds(0.4)
        compose.onNode(flattenButton).performClick()
        app.waitUntil("refused") { shown("Not uniform enough") }
        r.check("busy scene refused", shown(FLATTEN_REFUSED))
        r.note("after the refusal the earlier flatten stays on: ${app.vm.flatB != null} (status \"${app.status()}\")")
        app.shot("step10_refused")
        compose.onNodeWithContentDescription("Freeze").performClick()
        compose.waitForIdle()
        r.check("frozen: Flatten disabled", compose.onAllNodes(flattenButton and isEnabled()).fetchSemanticsNodes().isEmpty())
        r.check("frozen: says why", shown(FLATTEN_FROZEN))
        app.shot("step10_frozen")
        r.finish()
    }

    @Test fun step11_replugClearsFlattenAndResends() {
        val r = StepReport("step11", "Unplug and replug: Flatten off; ε, distance and ambient sent again")
        sim.vignetteC = 1.5
        sim.scene = SimCamera.Scene { _, _ -> 25.0 to 1.0 }
        app.startStreaming()
        app.tap("Measure")
        app.tap("Flatten")
        tapFlatten()
        r.check("flat before unplug", app.vm.flatB != null && app.status().contains("Flat"))
        compose.onNodeWithContentDescription("Close Measure").performClick()
        compose.waitForIdle()
        openSettings(); typeEmissivity("0.80"); back()
        sim.unplug()
        host.present = false
        app.rt.connection.onDetached()
        app.waitUntil("disconnected") { app.rt.connection.connState.value != ConnState.Streaming }
        app.idle(200)
        sim.replug()
        host.present = true
        val writes = sim.tpdWrites.size
        app.vm.onAttachIntent()
        app.startStreaming()
        r.check("Flatten gone", app.vm.flatB == null && !app.status().contains("Flat"), "status \"${app.status()}\"")
        app.tap("Measure") // opens on the Flatten tab (the panel remembers its tab)
        r.check("Measure > Flatten says off", app.vm.measureTab == MeasureTab.Flatten && compose.onAllNodes(hasText("off")).fetchSemanticsNodes().isNotEmpty())
        val again = sim.tpdWrites.toList().drop(writes).sorted()
        r.check("ε 0.80, distance, ambient sent again", again == listOf("0=128", "1=298", "3=102"), "$again")
        app.shot("step11_replugged")
        r.finish()
    }

    @Test fun step12_log() {
        val r = StepReport("step12", "The log has the A2b events")
        sim.scene = mug(60.0, 0.95)
        app.startStreaming()
        calibrateOnePoint("60.0", r)
        openSettings()
        typeEmissivity("0.90")
        compose.runOnUiThread { app.vm.settingsPage = SettingsPage.App }
        compose.waitForIdle()
        app.tap("Save log")
        app.waitUntil("log saved") { app.vm.logMessage.isNotEmpty() }
        r.note("Save log on the JVM: \"${app.vm.logMessage}\" (Download/ is the phone's)")
        app.rt.log.flush()
        val out = ByteArrayOutputStream().also { app.rt.log.copyTo(it) }.toString(Charsets.UTF_8)
        for (ev in listOf("init_commands", "calibration_saved", "settings", "panel")) {
            r.check("log has \"$ev\"", out.contains("\"ev\":\"$ev\""))
        }
        r.finish()
    }
}

private const val PORTRAIT = "w411dp-h806dp-port-xxhdpi"
private const val LANDSCAPE = "w843dp-h374dp-land-xxhdpi"
