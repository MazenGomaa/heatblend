package io.github.mazengomaa.heatblend.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import io.github.mazengomaa.heatblend.A0ViewModel
import io.github.mazengomaa.heatblend.gallery.GalleryViewModel
import io.github.mazengomaa.heatblend.live.LiveViewModel
import io.github.mazengomaa.heatblend.live.Screen
import io.github.mazengomaa.heatblend.usb.ConnState

internal val ThermColors = darkColorScheme(
    primary = Color(0xFFFFB24D),
    onPrimary = Color(0xFF231300),
    secondaryContainer = Color(0xFF3A2A12),
    onSecondaryContainer = Color(0xFFFFDDB3),
    background = Color(0xFF0E0F12),
    surface = Color(0xFF17191E),
    onBackground = Color(0xFFE8E6E3),
    onSurface = Color(0xFFE8E6E3),
)

/**
 * Live view, Settings (a menu and its pages), Device info, the USB console (debug), the Gallery and its Viewer. Back goes Console or Device info
 * -> Settings -> Live and Viewer -> Gallery -> Live. [gallery] is made the first time the Gallery opens.
 */
@Composable
fun AppRoot(live: LiveViewModel, console: () -> A0ViewModel, gallery: () -> GalleryViewModel) {
    MaterialTheme(colorScheme = ThermColors) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            // An alarm buzzes on every screen. The display stays on with the live picture (Live and Align), on the
            // other screens too while a temperature log runs or an alarm is set (with it off the camera is closed), and
            // while the viewer plays a video.
            val conn by live.connState.collectAsState()
            val settings by live.settings.collectAsState()
            AlarmHaptic(live.alarmOnsets)
            val picture = live.screen == Screen.Live || live.screen == Screen.Align
            val playing = live.screen == Screen.Viewer && gallery().viewer?.playing == true
            KeepScreenOn(playing || conn == ConnState.Streaming && (picture || live.logRunning || settings.alarmSet))
            // Settings and the Gallery come back where they were scrolled to.
            val kept = rememberSaveableStateHolder()
            when (live.screen) {
                Screen.Live -> LiveScreen(live, onOpenSettings = { live.screen = Screen.Settings }, onOpenGallery = { live.screen = Screen.Gallery })
                Screen.Align -> {
                    BackHandler { live.cancelAlign() }
                    AlignScreen(live)
                }
                Screen.Settings -> {
                    BackHandler { live.screen = Screen.Live }
                    kept.SaveableStateProvider(Screen.Settings.name) {
                        SettingsScreen(
                            live, onBack = { live.screen = Screen.Live }, onOpenConsole = { live.screen = Screen.Console },
                            onOpenDeviceInfo = { live.screen = Screen.DeviceInfo },
                        )
                    }
                }
                Screen.Console -> {
                    BackHandler { live.screen = Screen.Settings }
                    A0Screen(console(), onBack = { live.screen = Screen.Settings })
                }
                Screen.DeviceInfo -> {
                    BackHandler { live.screen = Screen.Settings }
                    DeviceInfoScreen(live, onBack = { live.screen = Screen.Settings })
                }
                Screen.Gallery -> {
                    BackHandler { live.screen = Screen.Live }
                    kept.SaveableStateProvider(Screen.Gallery.name) {
                        GalleryScreen(gallery(), onBack = { live.screen = Screen.Live }, onOpenViewer = { live.screen = Screen.Viewer })
                    }
                }
                Screen.Viewer -> {
                    val g = gallery()
                    val back = { g.closeViewer(); live.screen = Screen.Gallery }
                    BackHandler(onBack = back)
                    val v = g.viewer
                    if (v == null) LaunchedEffect(Unit) { live.screen = Screen.Gallery }
                    else ViewerScreen(v, onBack = back, onDelete = { g.deleteOpen(); live.screen = Screen.Gallery })
                }
            }
        }
    }
}
