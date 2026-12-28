package io.github.mazengomaa.heatblend.emu

import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.blend.BlendMode
import io.github.mazengomaa.heatblend.blend.Camera2FrameSource
import io.github.mazengomaa.heatblend.live.LiveViewModel
import io.github.mazengomaa.heatblend.log.AppLog
import io.github.mazengomaa.heatblend.sim.SimCamera
import io.github.mazengomaa.heatblend.sim.StepReport
import io.github.mazengomaa.heatblend.sim.f1
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * What the JVM run of A5 (A5SimTest) cannot check, on a real Android (x86_64 emulator, API 36, virtual back camera):
 * [Camera2FrameSource] opens the camera, delivers YUV frames converted to ARGB at 15 fps or more with increasing
 * elapsedRealtime times, and its focus distance flow emits or stays null without a crash; in the app, Blend Mix starts
 * the phone camera and draws its picture under the thermal one (thermal from a [SimCamera] fed at 25 fps). Reports go
 * to the app's external files dir (emu/), pulled with adb. Run: see README "Emulator" (`-e class ...A5EmuTest`).
 */
@RunWith(AndroidJUnit4::class)
class A5EmuTest {
    private val sim = SimCamera()
    private val host = FakeUsbHost()
    private val compose = createAndroidComposeRule<MainActivity>()
    private val ctx: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val outDir = File(ctx.getExternalFilesDir(null), "emu")

    @Volatile private var pumping = false
    private var pump: Thread? = null

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(ctx.packageName, Manifest.permission.CAMERA)
            ctx.getSharedPreferences(CameraRuntime.PREFS, 0).edit().clear().commit()
            CameraRuntime.installForTest(ctx, CameraRuntime.TestLink(sim, host)) // the real phone camera (no fake)
            pumping = true
            pump = Thread {
                var n = 0
                while (pumping) {
                    if (sim.pending() < 2) {
                        if (n == 30) sim.shutter(3) else sim.emit()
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
    private val rt: CameraRuntime get() = CameraRuntime.get(ctx)

    private fun waitFor(what: String, timeoutMs: Long = 15_000, cond: () -> Boolean) {
        try {
            compose.waitUntil(timeoutMs) { cond() }
        } catch (e: Throwable) {
            shot("timeout")
            throw AssertionError("timed out waiting for: $what", e)
        }
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        val bmp = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        outDir.mkdirs()
        File(outDir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun report(step: String, title: String) = StepReport(step, title, outDir)

    private fun logLines(ev: String): List<String> {
        rt.log.flush()
        val text = ByteArrayOutputStream().also { rt.log.copyTo(it) }.toString(Charsets.UTF_8)
        return text.lines().filter { it.contains("\"ev\":\"$ev\"") }
    }

    @Test
    fun emu1_camera2SourceDeliversFrames() {
        val r = report("a5emu1", "Camera2FrameSource on the virtual back camera: opens, 15+ fps, times increase, focus flow safe")
        val events = CopyOnWriteArrayList<String>()
        val log = object : AppLog { override fun event(name: String, fields: Map<String, Any?>) { events += "$name $fields" } }
        val src = Camera2FrameSource(ctx, log)
        src.start()
        try {
            waitFor("phone camera info") { src.info.value != null }
            val info = src.info.value!!
            r.note("camera: ${info.width}x${info.height}, fps range ${info.fpsRange}, hfov ${f1(info.hfovDeg)}, sensor ${info.sensorOrientation}, realtime ${info.timestampRealtime}")
            waitFor("first frame", 10_000) { src.frames.acquireNearest(Long.MAX_VALUE, maxAgeNs = Long.MAX_VALUE).also { if (it >= 0) src.frames.release(it) } >= 0 }
            // Count distinct frame times over 3 s, polling the newest slot every 10 ms.
            val times = ArrayList<Long>()
            val end = System.currentTimeMillis() + 3_000
            var focusSeen: Double? = null
            while (System.currentTimeMillis() < end) {
                val s = src.frames.acquireNearest(Long.MAX_VALUE, maxAgeNs = Long.MAX_VALUE)
                if (s >= 0) {
                    val t = src.frames.timeNs(s)
                    src.frames.release(s)
                    if (times.isEmpty() || t != times.last()) times += t
                }
                src.focusDistanceM.value?.let { focusSeen = it }
                Thread.sleep(10)
            }
            val fps = (times.size - 1) * 1e9 / (times.last() - times.first()).coerceAtLeast(1)
            r.check("15 fps or more", fps >= 15.0, "${f1(fps)} fps over ${times.size} frames")
            r.check("frame times increase", times.zipWithNext().all { (a, b) -> b > a })
            val now = android.os.SystemClock.elapsedRealtimeNanos()
            // A few ms "in the future" is clock jitter between the camera's timestamp and this read, not another clock.
            r.check("frame times are on the elapsedRealtime clock (newest within 0.5 s of now)", now - times.last() in -50_000_000L..500_000_000L,
                "${(now - times.last()) / 1_000_000} ms old")
            r.check("focus distance: a value or none, no crash", focusSeen == null || focusSeen!! > 0.0, "focus $focusSeen")
            r.check("phonecam_start logged with the timestamp source", events.any { it.startsWith("phonecam_start") && it.contains("timestampSource") },
                events.firstOrNull { it.startsWith("phonecam_start") } ?: "none")
            r.note("phonecam lines: " + events.filter { it.startsWith("phonecam ") }.takeLast(3).joinToString(" | "))
            r.check("no phonecam_error", events.none { it.startsWith("phonecam_error") }, events.filter { it.startsWith("phonecam_error") }.toString())
        } finally {
            src.stop()
        }
        r.finish()
    }

    /** Stopped while the camera was still opening, it stayed open (light on, held against other apps). */
    @Test
    fun emu4_stopWhileOpeningClosesTheCamera() {
        val r = report("a5emu4", "Camera2FrameSource stopped 0 to 400 ms after its start: the camera is free again, and a later start delivers")
        val mgr = ctx.getSystemService(android.hardware.camera2.CameraManager::class.java)
        val busy = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val cb = object : android.hardware.camera2.CameraManager.AvailabilityCallback() {
            override fun onCameraAvailable(id: String) { busy -= id }
            override fun onCameraUnavailable(id: String) { busy += id }
        }
        mgr.registerAvailabilityCallback(cb, android.os.Handler(android.os.Looper.getMainLooper()))
        val events = CopyOnWriteArrayList<String>()
        val log = object : AppLog { override fun event(name: String, fields: Map<String, Any?>) { events += "$name $fields" } }
        try {
            for (ms in listOf(0L, 5L, 10L, 20L, 40L, 60L, 80L, 120L, 200L, 400L)) {
                val src = Camera2FrameSource(ctx, log)
                src.start()
                Thread.sleep(ms)
                src.stop()
                Thread.sleep(2_500)
                r.check("stopped after $ms ms: closed", busy.isEmpty(), "busy: $busy")
            }
            val src = Camera2FrameSource(ctx, log)
            repeat(5) { src.start(); Thread.sleep(30); src.stop() }
            src.start()
            fun any() = src.frames.acquireNearest(Long.MAX_VALUE, maxAgeNs = Long.MAX_VALUE).also { if (it >= 0) src.frames.release(it) } >= 0
            waitFor("frames after quick stops and starts") { any() }
            src.stop()
            Thread.sleep(2_500)
            r.check("closed at the end", busy.isEmpty(), "busy: $busy")
            r.check("no phonecam_error", events.none { it.startsWith("phonecam_error") }, events.filter { it.startsWith("phonecam_error") }.toString())
        } finally {
            mgr.unregisterAvailabilityCallback(cb)
        }
        r.finish()
    }

    @Test
    fun emu2_blendMixDrawsThePhonePicture() {
        val r = report("a5emu2", "Blend Mix in the app: the phone camera starts and its picture is drawn under the thermal one")
        waitFor("picture", 20_000) { vm.hasPicture }
        compose.runOnUiThread { vm.setBlend { it.copy(mode = BlendMode.Mix) } }
        waitFor("phone picture paired", 15_000) { vm.photo != null }
        Thread.sleep(1500)
        shot("a5emu2_mix")
        r.check("a phone picture is paired with the thermal one", vm.photo != null, "${vm.photo?.width}x${vm.photo?.height}")
        r.check("phonecam_start logged", logLines("phonecam_start").isNotEmpty(), logLines("phonecam_start").firstOrNull() ?: "")
        r.note("phonecam lines: " + logLines("phonecam").takeLast(2).joinToString(" | "))
        compose.runOnUiThread { vm.setBlend { it.copy(mode = BlendMode.PiP) } }
        Thread.sleep(1500)
        shot("a5emu2_pip")
        compose.runOnUiThread { vm.setBlend { it.copy(mode = BlendMode.Thermal) } }
        r.finish()
    }

    @Test
    fun emu3_blendKeptInABackgroundRecording() {
        val r = report("a5emu3", "Blend Mix recording goes to the background (Home) for 5 s: the phone camera keeps delivering frames")
        waitFor("picture", 20_000) { vm.hasPicture }
        compose.runOnUiThread { vm.setBlend { it.copy(mode = BlendMode.Mix) } }
        waitFor("phone picture paired", 15_000) { vm.photo != null }
        val services = logLines("record_service").size
        compose.onNode(hasContentDescription("Video")).performClick()
        waitFor("recording") { rt.recording }
        Thread.sleep(1_500)
        val before = logLines("phonecam").size
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        ui.executeShellCommand("input keyevent HOME").close()
        Thread.sleep(5_000)
        val during = logLines("phonecam").size - before
        ui.executeShellCommand("am start -n ${ctx.packageName}/io.github.mazengomaa.heatblend.MainActivity").close()
        Thread.sleep(1_500)
        compose.onNode(hasContentDescription("Stop recording")).performClick()
        waitFor("recording stopped") { !rt.recording }
        r.note("record_service: ${logLines("record_service")}")
        r.note("phonecam lines during Home: $during; last: ${logLines("phonecam").lastOrNull()}")
        // The emulator has no USB device, so Android refuses the connectedDevice type (same as A3 emu10): ok may be false here.
        val asked = logLines("record_service").drop(services)
        r.check("record_service asked for the camera type first", asked.firstOrNull().orEmpty().contains("\"camera\":true"), "${asked.size} tries")
        r.check("refused: tried again without it", asked.size == 1 || asked[1].contains("\"camera\":false"))
        r.check("phone frames kept arriving during Home (phonecam fps > 0)", during > 0, "$during phonecam lines")
        r.check("no phonecam_error", logLines("phonecam_error").isEmpty(), logLines("phonecam_error").toString())
        compose.runOnUiThread { vm.setBlend { it.copy(mode = BlendMode.Thermal) } }
        r.finish()
    }
}
