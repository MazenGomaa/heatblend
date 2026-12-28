package io.github.mazengomaa.heatblend

import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import io.github.mazengomaa.heatblend.gallery.GalleryViewModel
import io.github.mazengomaa.heatblend.live.LiveViewModel
import io.github.mazengomaa.heatblend.live.Screen
import io.github.mazengomaa.heatblend.ui.AppRoot
import io.github.mazengomaa.heatblend.ui.applyImmersive

/**
 * Rotation does not recreate this activity (manifest configChanges), so the USB session survives it. onStop/onStart
 * map to background/foreground. If some other configuration change does recreate it, that onStop is skipped (the
 * camera stays open) and the new instance's onForeground finds the stream running and does nothing.
 * While a video records, onStop keeps the camera (the recording service keeps the app running); it is released when the
 * recording ends, if the app is still in the background then (CameraRuntime.onBackground).
 */
class MainActivity : ComponentActivity() {
    private val live: LiveViewModel by viewModels()
    private val console: A0ViewModel by viewModels() // created only when the USB console is opened
    private val gallery: GalleryViewModel by viewModels() // created when the gallery first opens

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // N3: the start screen's bars before the first layout (ImmersiveMode would hide them only after it).
        when (live.screen) {
            Screen.Live -> applyImmersive(window, window.decorView, live.fullScreen)
            Screen.Align -> applyImmersive(window, window.decorView, fullScreen = false)
            else -> {}
        }
        setContent { AppRoot(live, { console }, { gallery }) }
        if (savedInstanceState != null) return // recreated: onStart's onForeground reconnects if needed
        CameraRuntime.get(this).onActivityLaunch()
        // Opened from the launcher: connect now, so the USB permission dialog appears once if needed
        // (onForeground alone never asks for permission).
        if (!handleIntent(intent)) live.connect("launch")
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        live.onForeground()
    }

    override fun onResume() {
        super.onResume()
        live.recheckPermissions()
    }

    override fun onStop() {
        super.onStop()
        if (isChangingConfigurations) return
        live.onBackground()
        if (live.screen == Screen.Console) console.stopFocus() // its focus meter holds the phone camera
    }

    /** Plugging the camera in launches the app (intent filter on 0BDA:5830), or reaches it here if it is open. */
    private fun handleIntent(intent: Intent?): Boolean {
        if (intent?.action != UsbManager.ACTION_USB_DEVICE_ATTACHED) return false
        live.onAttachIntent()
        return true
    }
}
