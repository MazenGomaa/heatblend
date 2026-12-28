package io.github.mazengomaa.heatblend.ui

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.view.WindowInsets
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity
import io.github.mazengomaa.heatblend.capture.FileCaptureStore
import io.github.mazengomaa.heatblend.sim.SimCamera
import io.github.mazengomaa.heatblend.usb.FakeUsbHost
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * N3: the status bar is hidden before the Live screen's first layout (in onCreate, not in a composition effect that runs
 * after the first layout), so the picture is laid out once, not once with the bar and again without it.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h806dp-port-xxhdpi")
class ImmersiveStartTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private var visibleAfterCreate: Int? = null
    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private val callbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityPostCreated(a: Activity, b: Bundle?) {
            // Before onStart/onResume, so before the first layout pass. getRequestedVisibleTypes is hidden in the SDK
            // stubs but present in the framework Robolectric runs.
            val ctl = a.window.insetsController!!
            visibleAfterCreate = ctl.javaClass.getMethod("getRequestedVisibleTypes").invoke(ctl) as Int
        }
        override fun onActivityCreated(a: Activity, b: Bundle?) {}
        override fun onActivityStarted(a: Activity) {}
        override fun onActivityResumed(a: Activity) {}
        override fun onActivityPaused(a: Activity) {}
        override fun onActivityStopped(a: Activity) {}
        override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
        override fun onActivityDestroyed(a: Activity) {}
    }

    @get:Rule val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            CameraRuntime.installForTest(
                app, CameraRuntime.TestLink(SimCamera(), FakeUsbHost(), FileCaptureStore(Files.createTempDirectory("captures").toFile())),
            )
            app.registerActivityLifecycleCallbacks(callbacks)
        }

        override fun after() {
            app.unregisterActivityLifecycleCallbacks(callbacks)
            CameraRuntime.uninstallForTest()
        }
    }).around(compose)

    @Test
    fun statusBarHiddenBeforeFirstLayout() {
        compose.waitForIdle()
        val v = visibleAfterCreate!!
        assertEquals("status bar hidden at the end of onCreate", 0, v and WindowInsets.Type.statusBars())
        assertEquals("navigation bar kept (not full screen)", WindowInsets.Type.navigationBars(), v and WindowInsets.Type.navigationBars())
    }
}
