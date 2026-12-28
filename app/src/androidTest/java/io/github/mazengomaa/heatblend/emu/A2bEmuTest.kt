package io.github.mazengomaa.heatblend.emu

import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.core.displayHeight
import io.github.mazengomaa.heatblend.core.displayWidth
import io.github.mazengomaa.heatblend.core.fitRect
import io.github.mazengomaa.heatblend.core.toDisplay
import io.github.mazengomaa.heatblend.live.LiveViewModel
import io.github.mazengomaa.heatblend.live.Panel
import io.github.mazengomaa.heatblend.sim.SimCamera
import io.github.mazengomaa.heatblend.sim.StepReport
import io.github.mazengomaa.heatblend.sim.f1
import io.github.mazengomaa.heatblend.sim.num
import io.github.mazengomaa.heatblend.ui.PICTURE_TAG
import io.github.mazengomaa.heatblend.ui.effectiveOrientation
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import java.io.File
import kotlin.math.abs
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * What the JVM run (A2bSimTest) could not do, on a real Android (x86_64 emulator): typing in the
 * dialogs' text fields, placing spots by tapping the picture, rotating with a dialog open. The real app runs on a
 * [SimCamera] fed at 25 fps by a background thread, in real time. Reports and screenshots go to the app's external
 * files dir (emu/), pulled with adb. Run: see README "Emulator".
 */
@RunWith(AndroidJUnit4::class)
class A2bEmuTest {
    private val sim = SimCamera()
    private val host = FakeUsbHost()
    private val compose = createAndroidComposeRule<MainActivity>()
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val outDir = File(ctx.getExternalFilesDir(null), "emu")

    @Volatile private var pumping = false
    private var pump: Thread? = null

    /** Fresh settings, the simulated camera in place and frames flowing before MainActivity starts (it connects at launch). */
    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            ctx.getSharedPreferences(CameraRuntime.PREFS, 0).edit().clear().commit()
            CameraRuntime.installForTest(ctx, CameraRuntime.TestLink(sim, host))
            pumping = true
            pump = Thread {
                var n = 0
                while (pumping) {
                    if (sim.pending() < 2) {
                        if (n == 30) sim.shutter(3) else sim.emit() // one FFC after about a second, so the picture shows
                        n++
                    }
                    Thread.sleep(40)
                }
            }.apply { isDaemon = true; start() }
        }

        override fun after() {
            pumping = false
            pump?.join(500)
        }
    }).around(compose)

    private val vm: LiveViewModel by lazy {
        var v: LiveViewModel? = null
        compose.runOnUiThread { v = ViewModelProvider(compose.activity)[LiveViewModel::class.java] }
        v!!
    }

    // ---- helpers ----

    private fun mug(tC: Double, eps: Double, r: Int = 55) = SimCamera.Scene { x, y ->
        val dx = x - 128
        val dy = y - 96
        if (dx * dx + dy * dy <= r * r) tC to eps else sim.roomC to 0.95
    }

    private fun waitFor(what: String, timeoutMs: Long = 10_000, cond: () -> Boolean) {
        try {
            compose.waitUntil(timeoutMs) { cond() }
        } catch (e: Throwable) {
            shot("timeout")
            throw AssertionError("timed out waiting for: $what", e)
        }
    }

    private fun pause(ms: Long) {
        Thread.sleep(ms)
        compose.waitForIdle()
    }

    private fun waitPicture() = waitFor("picture", 20_000) { vm.hasPicture }

    private fun centre(): Double = num(vm.panelReadings?.centreText)

    private fun button(text: String): SemanticsNodeInteraction {
        val n = compose.onNode(hasText(text) and hasClickAction())
        runCatching { n.performScrollTo() }
        return n
    }

    private fun tap(text: String) {
        button(text).performClick()
        compose.waitForIdle()
    }

    /**
     * [tap] once the button has stopped moving. The layout follows the keyboard as it slides away after a dialog, which
     * waitForIdle does not wait for: a tap aimed at where the button was a moment ago misses it.
     */
    private fun tapWhenStill(text: String) {
        var last = button(text).fetchSemanticsNode().boundsInRoot
        var since = System.currentTimeMillis()
        val trace = StringBuilder("${last.top.toInt()}")
        waitFor("$text to stop moving") {
            val now = compose.onNode(hasText(text) and hasClickAction()).fetchSemanticsNode().boundsInRoot
            if (now != last) { last = now; since = System.currentTimeMillis(); trace.append(" ${now.top.toInt()}") }
            System.currentTimeMillis() - since > 400
        }
        android.util.Log.i("emutest", "$text top while settling: $trace")
        tap(text)
    }

    private fun openMeasuring() {
        tap("Settings")
        tap("Measuring")
    }

    /** Settings > Measuring > Emissivity: the card. */
    private fun openEmissivity() {
        openMeasuring()
        tap("Emissivity")
    }

    /** An icon button, by its name. */
    private fun tapIcon(name: String) {
        compose.onNode(hasContentDescription(name) and hasClickAction()).performClick()
        compose.waitForIdle()
    }

    /** From the card back to the live view: the card, the page, the menu. */
    private fun backToLive() {
        tapIcon("Close")
        tapIcon("Back")
        tapIcon("Back")
    }

    private fun shown(part: String) = compose.onAllNodes(hasText(part, substring = true)).fetchSemanticsNodes().isNotEmpty()

    /** Replaces the text of the open dialog's field with [text] (through the real input connection). */
    private fun field(text: String) {
        val f = compose.onNode(hasSetTextAction())
        f.performTextClearance()
        f.performTextInput(text)
        compose.waitForIdle()
    }

    /** A tap on the picture at sensor pixel ([x], [y]), the way a finger places a spot. */
    private fun tapSensor(x: Int, y: Int) {
        val o = effectiveOrientation(vm.settings.value.orientation, 0)
        val d = IntArray(2)
        o.toDisplay(x, y, d)
        compose.onNodeWithTag(PICTURE_TAG).performTouchInput {
            val fit = fitRect(width.toFloat(), height.toFloat(), o.displayWidth(), o.displayHeight())
            click(Offset(fit.left + (d[0] + 0.5f) * fit.width / o.displayWidth(), fit.top + (d[1] + 0.5f) * fit.height / o.displayHeight()))
        }
        compose.waitForIdle()
    }

    /** The whole screen (dialogs and keyboard included). */
    private fun shot(name: String) {
        compose.waitForIdle()
        val bmp = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        outDir.mkdirs()
        File(outDir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun report(step: String, title: String) = StepReport(step, title, outDir)

    // ---- steps ----

    @Test fun emu1_typeEmissivityDialog() {
        val r = report("emu1", "Settings > Measuring > Emissivity > Type a value: typed ε in the real dialog, warm mug 40 C")
        sim.scene = mug(40.0, 0.95)
        waitPicture()
        pause(600)
        val before = centre()
        r.check("mug reads its temperature at ε 0.95", abs(before - 40.0) < 0.6, "centre ${f1(before)} C")
        openEmissivity()
        tap("Type a value")
        r.check("dialog opens with the current ε", shown("0.95"))
        field("1.5")
        compose.onNode(hasText("Set") and hasClickAction()).assertIsNotEnabled()
        r.check("1.5 refused (Set disabled)", true)
        field("0.50")
        compose.onNode(hasText("Set") and hasClickAction()).assertIsEnabled()
        shot("emu1a_typed")
        tap("Set")
        waitFor("ε sent") { sim.ems == 64 }
        r.check("ε 0.50 set and sent", vm.settings.value.emissivity == 0.5 && sim.ems == 64, "ε ${vm.settings.value.emissivity}, camera ems ${sim.ems}")
        r.check("Settings shows it", shown("0.50"))
        backToLive()
        pause(800)
        val high = centre()
        r.check("reading jumps up", high > before + 8, "${f1(before)} -> ${f1(high)} C")
        openEmissivity()
        tap("Type a value")
        field("0,95") // a comma also works (some keyboards)
        tap("Set")
        waitFor("ε back") { sim.ems == 122 }
        backToLive()
        pause(800)
        r.check("ε 0.95 again: reading returns", abs(centre() - before) < 0.4, "centre ${f1(centre())} C")
        r.finish()
    }

    @Test fun emu2_distanceKeypadAndRotation() {
        val r = report("emu2", "Settings > Measuring > Distance: typed on the keypad; the keypad and its text survive rotation")
        sim.scene = mug(40.0, 0.95)
        waitPicture()
        openMeasuring()
        compose.onNode(hasText("Distance") and hasClickAction()).apply { performScrollTo(); performClick() }
        compose.waitForIdle()
        r.check("keypad opens with 1.00", shown("1.00 m"))
        for (key in listOf("2", ".", "5")) tap(key)
        compose.runOnUiThread { compose.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        pause(1500)
        shot("emu2a_landscape_keypad")
        r.check("keypad still open in landscape", shown("0 to 200 m"))
        r.check("typed text kept", shown("2.5 m"))
        tap("Done")
        waitFor("distance sent") { sim.distanceRaw == 320 }
        r.check("2.50 m sent", sim.distanceRaw == 320, "camera distance ${sim.distanceRaw} (128 = 1 m)")
        r.check("Settings shows 2.50 m", shown("2.50 m"))
        compose.runOnUiThread { compose.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        pause(1500)
        compose.onNode(hasText("Distance") and hasClickAction()).apply { performScrollTo(); performClick() }
        compose.waitForIdle()
        tap("1")
        tap("Done")
        waitFor("distance back") { sim.distanceRaw == 128 }
        r.check("back to 1.00 m", sim.distanceRaw == 128)
        compose.runOnUiThread { compose.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        r.finish()
    }

    @Test fun emu3_tapeMethodByTapsAndMaterialName() {
        val r = report("emu3", "Find emissivity, tape method: spots placed by tapping the picture; Save as material typed in the dialog")
        sim.roomC = 25.0 // the app's default ambient
        sim.scene = SimCamera.Scene { x, y ->
            val dx = x - 128
            val dy = y - 96
            when {
                dx * dx + dy * dy > 70 * 70 -> 25.0 to 0.95
                x < 100 -> 70.0 to 0.95 // black tape
                else -> 70.0 to 0.30 // bare metal
            }
        }
        waitPicture()
        openMeasuring()
        tap("Find emissivity")
        pause(500)
        tap("Tape")
        tapSensor(70, 96)
        tapSensor(160, 96)
        val spots = vm.tools.value
        r.check("two taps placed two spots", spots.size == 2, "$spots")
        shot("emu3a_spots")
        compose.onAllNodes(hasText("Pick") and hasClickAction())[0].performClick()
        compose.waitForIdle()
        tap("S1")
        compose.onAllNodes(hasText("Pick") and hasClickAction())[0].performClick()
        compose.waitForIdle()
        tap("S2")
        pause(800)
        val res = compose.onAllNodes(hasText("ε 0.", substring = true)).fetchSemanticsNodes()
            .mapNotNull { n -> n.config.getOrNull(SemanticsProperties.Text)?.map { it.text }?.firstOrNull { it.startsWith("ε ") } }
            .firstOrNull().orEmpty() // the result line, not the hint "(ε 0.95)"
        val e = num(res.substringAfter("ε "))
        r.check("tape method gives ε 0.30", abs(e - 0.30) <= 0.02, "\"$res\"")
        shot("emu3b_result")
        tap("Save as material")
        r.check("name dialog opens", shown("Name"))
        field("Mug metal")
        shot("emu3c_name")
        tap("Save")
        waitFor("material saved") { vm.userMaterials.value.any { it.name == "Mug metal" } }
        r.check("saved", vm.userMaterials.value.any { it.name == "Mug metal" && abs(it.emissivity - e) < 0.005 }, "${vm.userMaterials.value}")
        tapWhenStill("Close")
        waitFor("panel closed") { vm.panel == Panel.None }
        tap("Emissivity") // Close went back to Settings > Measuring
        r.check("shows in the emissivity card", shown("Mug metal"))
        shot("emu3d_material_list")
        tapIcon("Close")
        r.finish()
    }

    @Test fun emu4_saveMaterialFromSettings() {
        val r = report("emu4", "Settings > Measuring > Emissivity > Save as material: the typed name, Save disabled while empty")
        waitPicture()
        openEmissivity()
        tap("Type a value")
        field("0.42")
        tap("Set")
        tap("Save as material")
        compose.onNode(hasText("Save") and hasClickAction()).assertIsNotEnabled()
        r.check("Save disabled with no name", true)
        field("Brick")
        tap("Save")
        waitFor("saved") { vm.userMaterials.value.any { it.name == "Brick" } }
        r.check("saved with ε 0.42", vm.userMaterials.value.any { it.name == "Brick" && abs(it.emissivity - 0.42) < 0.005 }, "${vm.userMaterials.value}")
        r.check("the new material is in use", vm.settings.value.materialName == "Brick", "${vm.settings.value.materialName}")
        shot("emu4_saved")
        r.finish()
    }
}
