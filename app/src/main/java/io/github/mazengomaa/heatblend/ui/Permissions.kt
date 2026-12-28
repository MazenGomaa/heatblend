package io.github.mazengomaa.heatblend.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.core.app.ActivityCompat

internal const val OPEN_SETTINGS = "Open settings"
internal const val BLEND_DENIED = "Blend needs the camera permission"
internal const val MIC_DENIED = "Microphone not allowed: videos record without sound."
internal const val MIC_BLOCKED = "$MIC_DENIED Allow it in the app's settings: Permissions, Microphone."

/**
 * Asked right after a denied request: true when Android will not show its dialog for [permission] again (denied for
 * good), so only the phone's settings can allow it. A dialog left with Back at the very first ask looks the same.
 */
internal fun deniedForGood(ctx: Context, permission: String): Boolean {
    val activity: Activity = ctx.findActivity() ?: return false
    return !ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
}

/** This app's page in the phone's settings, where its permissions are. */
internal fun openAppSettings(ctx: Context) {
    try {
        ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null)))
    } catch (_: ActivityNotFoundException) {
    }
}

/** The Mic switch on the live screen while the microphone is denied for good. */
@Composable
internal fun MicBlockedDialog(onOpen: () -> Unit, onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Microphone") },
    text = { Text(MIC_BLOCKED) },
    confirmButton = { TextButton(onClick = onOpen) { Text(OPEN_SETTINGS) } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
)
