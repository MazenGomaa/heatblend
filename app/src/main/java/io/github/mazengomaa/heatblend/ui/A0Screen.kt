package io.github.mazengomaa.heatblend.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mazengomaa.heatblend.A0ViewModel
import io.github.mazengomaa.heatblend.COMMAND_ITEMS

/** The A0 USB console, kept as "USB console (debug)" under Settings. [onBack] returns to Settings. */
@Composable
fun A0Screen(vm: A0ViewModel, onBack: () -> Unit) {
    LaunchedEffect(vm) { vm.runPreview() } // raw preview and stats only while the console is on screen
    DisposableEffect(vm) { onDispose { vm.stopFocus() } } // focus meter only while the console is on screen
    MaterialTheme(colorScheme = androidx.compose.material3.darkColorScheme()) {
        Surface(Modifier.fillMaxSize()) {
            Column(
                Modifier.systemBarsPadding().verticalScroll(rememberScrollState()).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onBack) { Text("Back") }
                    Text("USB console (debug)", style = MaterialTheme.typography.titleLarge)
                }
                DeviceSection(vm)
                HorizontalDivider()
                StreamSection(vm)
                HorizontalDivider()
                CommandSection(vm)
                HorizontalDivider()
                PhoneCameraSection(vm)
                HorizontalDivider()
                LogSection(vm)
            }
        }
    }
}

@Composable
private fun Mono(text: String) = Text(text, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 16.sp)

@Composable
private fun Header(text: String) = Text(text, style = MaterialTheme.typography.titleMedium)

@Composable
private fun DeviceSection(vm: A0ViewModel) {
    var showDescriptors by remember { mutableStateOf(false) }
    Header("1. Device")
    Mono(vm.deviceLine)
    if (vm.permissionLine.isNotEmpty()) Mono(vm.permissionLine)
    Mono(vm.openLine)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { vm.connect() }) { Text("Connect") }
        OutlinedButton(onClick = { vm.refreshDevice() }) { Text("Rescan") }
        if (vm.descriptors != null) {
            OutlinedButton(onClick = { showDescriptors = !showDescriptors }) { Text(if (showDescriptors) "Hide descriptors" else "Descriptors") }
        }
    }
    if (showDescriptors) vm.descriptors?.let { Mono(it) }
}

@Composable
private fun StreamSection(vm: A0ViewModel) {
    Header("2. Stream")
    vm.statsLines.forEach { Mono(it) }
    // previewTick makes the image redraw when the bitmap content changes
    val image = remember(vm.previewTick) { vm.bitmap.asImageBitmap() }
    Image(
        bitmap = image,
        contentDescription = "Thermal preview, 256 x 192, as received from the sensor",
        modifier = Modifier.fillMaxWidth(),
        contentScale = ContentScale.FillWidth,
        filterQuality = FilterQuality.None,
    )
    Text("Preview is unrotated and unmirrored, exactly as received.", fontSize = 12.sp)
    if (vm.readoutLine.isNotEmpty()) Mono(vm.readoutLine)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CommandSection(vm: A0ViewModel) {
    // reading these makes the buttons re-evaluate when the stream state changes
    val state by vm.session.state.collectAsState()
    val probe by vm.session.probeOk.collectAsState()
    Header("3. Commands")
    Text("State: $state   wIndex probe: ${probe ?: "not run"}", fontSize = 12.sp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        COMMAND_ITEMS.forEach { item ->
            val why = vm.disabledReason(item)
            Column {
                Button(onClick = { vm.runItem(item) }, enabled = why == null) { Text(item.label, fontSize = 12.sp) }
            }
        }
    }
    val reasons = COMMAND_ITEMS.mapNotNull { vm.disabledReason(it) }.distinct()
    if (reasons.isNotEmpty()) Text("Disabled: " + reasons.joinToString("; "), fontSize = 12.sp)
    vm.results.forEach { row ->
        Mono((if (row.ok) "[ok]  " else "[!!]  ") + row.label + "  " + row.text)
    }
}

@Composable
private fun PhoneCameraSection(vm: A0ViewModel) {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.onCameraPermission(it) }
    Header("4. Phone camera")
    vm.cameras.forEach { c ->
        Mono(
            "camera ${c.id}${if (c.facingBack) " (back)" else ""}: focal ${c.focalLengthsMm} mm, sensor ${c.sensorWidthMm} x ${c.sensorHeightMm} mm, " +
                "FOV ${c.hFovDeg.map { "%.1f".format(it) }} deg, focus ${c.focusCalibration}, min focus ${c.minFocusDistanceDiopters} dpt, " +
                "25 fps ${if (c.supports25fps) "yes" else "no"}, fps ${c.fpsRanges}, physical ${c.physicalIds}",
        )
    }
    Button(onClick = { if (vm.cameraPermission) vm.toggleFocus() else launcher.launch(Manifest.permission.CAMERA) }) {
        Text(if (vm.focusOn) "Stop focus distance" else "Measure focus distance")
    }
    Text("Point the phone at objects about 0.3 m, 1 m and 3 m away and watch the numbers.", fontSize = 12.sp)
    if (vm.focusText.isNotEmpty()) Mono(vm.focusText)
}

@Composable
private fun LogSection(vm: A0ViewModel) {
    val context = LocalContext.current
    Header("5. Log")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { vm.saveLog() }) { Text("Save log") }
        OutlinedButton(onClick = { vm.shareLog { intent -> context.startActivity(intent) } }) { Text("Share log") }
    }
    if (vm.logMessage.isNotEmpty()) Mono(vm.logMessage)
}
