package io.github.mazengomaa.heatblend.sim

import android.os.Looper
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
import com.github.takahirom.roborazzi.captureRoboImage
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.core.StreamState
import io.github.mazengomaa.heatblend.core.statusText
import io.github.mazengomaa.heatblend.live.LiveViewModel
import io.github.mazengomaa.heatblend.usb.ConnState
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import java.io.File
import java.time.Duration
import org.robolectric.Shadows.shadowOf

/**
 * Drives the real app (MainActivity, its view model and screens) on a [SimCamera] under Robolectric. The test thread
 * is the main thread: background work (USB threads, the render loop) runs for real, and its hand-offs to the main
 * thread run when [idle] is called. The clock (SystemClock) moves only through [frames] and [idle].
 */
class SimApp(val compose: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>, val sim: SimCamera, val host: FakeUsbHost) {
    val vm: LiveViewModel get() = ViewModelProvider(compose.activity)[LiveViewModel::class.java]
    val rt: CameraRuntime get() = CameraRuntime.get(compose.activity)

    /** Runs pending main-thread work, letting background hand-offs land, for [ms] of simulated time. */
    fun idle(ms: Long = 0) {
        val looper = shadowOf(Looper.getMainLooper())
        if (ms > 0) looper.idleFor(Duration.ofMillis(ms)) else looper.idle()
    }

    /** Waits (real time) for [cond], running main-thread work meanwhile. */
    fun waitUntil(what: String, timeoutMs: Long = 5_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("timed out waiting for: $what")
            idle()
            Thread.sleep(2)
        }
    }

    /**
     * [n] frames, 40 ms of simulated time apart (25 fps). Each waits until the app has taken the frame and, if it
     * draws pictures, until that picture is on screen, so every frame feeds the steady meter.
     */
    fun frames(n: Int) {
        repeat(n) {
            idle(40)
            val seq = rt.session.frameSeq.value
            val tick = vm.frameTick.value
            sim.emit()
            waitUntil("frame taken") { rt.session.frameSeq.value > seq }
            val end = System.currentTimeMillis() + 150
            while (vm.frameTick.value == tick && System.currentTimeMillis() < end) { idle(); Thread.sleep(1) }
        }
        compose.waitForIdle()
    }

    /** Frames for [ms] of simulated time. */
    fun seconds(s: Double) = frames((s * 25).toInt())

    /** Connects (as the launch did) and runs the stream past the first FFC, so the picture shows. */
    fun startStreaming() {
        waitUntil("stream started") { rt.session.state.value == StreamState.Starting }
        val before = sim.tpdWrites.size
        frames(1)
        waitUntil("streaming") { rt.connection.connState.value == ConnState.Streaming }
        waitUntil("init commands") { sim.tpdWrites.size >= before + 3 }
        frames(26)
        shutter()
        frames(5)
        waitUntil("picture") { vm.hasPicture }
    }

    /** The camera's shutter (FFC): 3 identical frames. */
    fun shutter() {
        sim.shutter(3)
        repeat(3) {
            idle(40)
            val seq = rt.session.frameSeq.value
            waitUntil("ffc frame") { rt.session.frameSeq.value > seq || sim.pending() == 0 }
        }
    }

    fun status(): String = statusText(vm.status, vm.panelReadings?.smallTarget == true)

    /** The clickable node with exactly [text] (scrolled into view when it sits in a scrolling column). */
    fun button(text: String): SemanticsNodeInteraction {
        val n = compose.onNode(hasText(text) and hasClickAction(), useUnmergedTree = false)
        runCatching { n.performScrollTo() }
        return n
    }

    fun tap(text: String) {
        button(text).performClick()
        compose.waitForIdle()
    }

    /** Types [value] on the app's keypad (digits, '.', '-' as ±) and taps Done. */
    fun type(value: String) {
        for (ch in value) tap(when (ch) { '-' -> "±"; else -> ch.toString() })
        tap("Done")
    }

    fun shot(name: String, dir: String = "build/a2b-sim") {
        compose.onRoot().captureRoboImage("$dir/$name.png")
    }

    companion object {
        val report = File("build/a2b-sim/report.md")
    }
}
