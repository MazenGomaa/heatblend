package io.github.mazengomaa.heatblend.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.mazengomaa.heatblend.core.deviceInfoSections
import io.github.mazengomaa.heatblend.live.LiveViewModel
import io.github.mazengomaa.heatblend.usb.ConnState

/**
 * Settings > App and camera > Device info: what the camera says about itself and the values it applies now, the stream stats and the
 * app version. Reads the camera when it opens (logged) and on Refresh; without a streaming camera the last read stays.
 */
@Composable
fun DeviceInfoScreen(vm: LiveViewModel, onBack: () -> Unit) {
    val conn by vm.connState.collectAsState()
    LaunchedEffect(Unit) { vm.readDeviceInfo(opened = true) }
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PageHeader("Device info", onBack)
        val streaming = conn == ConnState.Streaming
        Button(onClick = { vm.readDeviceInfo(opened = false) }, enabled = streaming && !vm.deviceInfoReading) {
            Text(if (vm.deviceInfoReading) "Reading…" else "Refresh")
        }
        if (!streaming && vm.deviceInfo != null) {
            Text("Camera not streaming: values from the last read.", style = MaterialTheme.typography.bodySmall)
        }
        deviceInfoSections(vm.deviceInfo, vm.deviceStats, vm.versionName).forEachIndexed { i, section ->
            if (i > 0) HorizontalDivider()
            Text(section.title, style = MaterialTheme.typography.titleMedium)
            for ((label, value) in section.rows) InfoRow(label, value)
        }
    }
}

/** Label left, value right; a long value wraps instead of pushing the label out. */
@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(0.4f))
        Text(
            value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.End, modifier = Modifier.weight(0.6f),
        )
    }
}
