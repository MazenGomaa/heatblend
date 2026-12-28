package io.github.mazengomaa.heatblend

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.mazengomaa.heatblend.core.Commands
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.PropKind
import io.github.mazengomaa.heatblend.core.StreamState
import io.github.mazengomaa.heatblend.core.VendorCommand
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.core.decodeProp
import io.github.mazengomaa.heatblend.core.emissivityToEms
import io.github.mazengomaa.heatblend.core.rawToCelsius
import io.github.mazengomaa.heatblend.core.refusal
import io.github.mazengomaa.heatblend.core.spotMean
import io.github.mazengomaa.heatblend.log.LogExporter
import io.github.mazengomaa.heatblend.phonecam.CameraFacts
import io.github.mazengomaa.heatblend.phonecam.FocusDistanceMeter
import io.github.mazengomaa.heatblend.phonecam.logAllFacts
import io.github.mazengomaa.heatblend.ui.grayPreview
import io.github.mazengomaa.heatblend.usb.ConnState
import io.github.mazengomaa.heatblend.usb.NativeStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class CmdRow(val label: String, val ok: Boolean, val text: String)

/** One button on the Commands panel. [build] makes the commands it runs, in order. */
class CmdItem(val label: String, val build: () -> List<VendorCommand>)

/** No gain switch and no Start or Stop here: only the live view's connection does those, so its range label stays true. */
val COMMAND_ITEMS: List<CmdItem> = listOf(
    CmdItem("Device info 0-7") { (0..7).map { Commands.deviceInfo(it) } },
    CmdItem("Read TPD params 0-5") { (0..5).map { Commands.getProp(PropKind.TPD, it) } },
    CmdItem("Read shutter params 0-12") { (0..12).map { Commands.getProp(PropKind.SHUTTER, it) } },
    CmdItem("Read image params 0-9") { (0..9).map { Commands.getProp(PropKind.IMAGE, it) } },
    CmdItem("Read cur_vtemp") { listOf(Commands.curVtemp()) },
    CmdItem("Manual shutter") { listOf(Commands.manualFfc()) },
    CmdItem("Auto shutter OFF") { listOf(Commands.setProp(PropKind.SHUTTER, 0, 0)) },
    CmdItem("Auto shutter ON") { listOf(Commands.setProp(PropKind.SHUTTER, 0, 1)) },
    CmdItem("Emissivity 0.95") { listOf(Commands.setProp(PropKind.TPD, 3, emissivityToEms(0.95))) },
    CmdItem("Emissivity 1.00") { listOf(Commands.setProp(PropKind.TPD, 3, emissivityToEms(1.0))) },
    CmdItem("Mirror 3") { listOf(Commands.setProp(PropKind.IMAGE, 9, 3)) },
    CmdItem("Mirror 0") { listOf(Commands.setProp(PropKind.IMAGE, 9, 0)) },
)

class A0ViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx: Context = app.applicationContext

    private val runtime = CameraRuntime.get(app)
    val log = runtime.log
    val session = runtime.session
    private val focusMeter = FocusDistanceMeter(ctx, log)
    private val usbHost = runtime.usbHost

    /** Shared with the live view (one camera link per process). */
    private val connection = runtime.connection

    var deviceLine by mutableStateOf("No camera found")
        private set
    var permissionLine by mutableStateOf("")
        private set
    var openLine by mutableStateOf("Not open")
        private set
    var descriptors by mutableStateOf<String?>(null)
        private set
    var statsLines by mutableStateOf<List<String>>(emptyList())
        private set
    var readoutLine by mutableStateOf("")
        private set
    var previewTick by mutableIntStateOf(0)
        private set
    var cameras by mutableStateOf<List<CameraFacts>>(emptyList())
        private set
    var focusText by mutableStateOf("")
        private set
    var focusOn by mutableStateOf(false)
        private set
    var logMessage by mutableStateOf("")
        private set
    var cameraPermission by mutableStateOf(
        ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
    )
        private set
    val results = mutableStateListOf<CmdRow>()
    val bitmap: Bitmap = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)

    init {
        viewModelScope.launch(Dispatchers.IO) { logAllFacts(ctx, log).let { cameras = it } }
        viewModelScope.launch { focusMeter.reading.collect { r -> if (r != null) focusText = formatFocus(r) } }
        viewModelScope.launch { connection.connState.collect { s -> onConnState(s) } }
        refreshDevice()
    }

    private suspend fun onConnState(s: ConnState) {
        permissionLine = when (s) {
            ConnState.NeedPermission -> "Asking for USB permission..."
            is ConnState.Failed -> if (s.message.contains("permission")) "Permission denied" else permissionLine
            ConnState.Connecting, ConnState.Streaming -> "Permission granted"
            else -> permissionLine
        }
        openLine = when (s) {
            ConnState.NoCamera -> "Not open (no camera)"
            ConnState.NeedPermission -> "Not open (waiting for USB permission)"
            ConnState.NeedCameraPermission -> "Not open (Camera permission needed)"
            ConnState.Connecting, ConnState.Streaming -> {
                val r = connection.lastOpen
                "${if (s == ConnState.Streaming) "Streaming" else "Connecting"}. Kernel driver was active on interfaces " +
                    "${r?.kernelDriverWasActive}; claimed ${r?.claimed}"
            }
            is ConnState.Disconnected -> "Not open (${s.reason})"
            is ConnState.Failed -> s.message
        }
        if (s == ConnState.Connecting) descriptors = withContext(Dispatchers.IO) { session.descriptors() }
        if (s is ConnState.Disconnected) refreshDevice()
    }

    /** Display only: the controller finds the camera by itself when connecting. */
    fun refreshDevice() {
        val d = usbHost.findDevice()
        deviceLine = if (d == null) "No camera found (VID 0BDA, PID 5830)" else
            "Found ${d.productName ?: "device"}  %04X:%04X".format(d.vendorId, d.productId)
    }

    /** The Connect button ("button") or the USB attach intent ("attach"). Opens, starts and sends the init commands. */
    fun connect(source: String = "button") {
        refreshDevice()
        connection.connect(source)
    }

    fun disabledReason(item: CmdItem): String? =
        refusal(item.build().first(), session.state.value, session.probeOk.value)

    fun runItem(item: CmdItem) {
        viewModelScope.launch(Dispatchers.IO) {
            for (cmd in item.build()) {
                val o = session.run(cmd)
                val text = when {
                    o.refused -> "refused: ${o.error}"
                    !o.ok -> "ERROR ${o.error}"
                    else -> "ok, busy ${o.busyMs} ms" + (o.dataHex?.let { ", data $it" } ?: "") + decoded(cmd, o.data)
                }
                results.add(0, CmdRow(cmd.name, o.ok, text))
                while (results.size > 80) results.removeAt(results.lastIndex)
            }
        }
    }

    private fun decoded(cmd: VendorCommand, data: ByteArray?): String = when {
        data == null -> ""
        cmd.name.startsWith("get_") && cmd.name != "get_device_info(0)" && data.size == 2 -> "  = ${decodeProp(data)}"
        cmd.name == "cur_vtemp" && data.size == 2 -> "  = ${decodeProp(data)}"
        cmd.name.startsWith("get_device_info") ->
            "  \"" + String(data.map { if (it in 32..126) it.toInt().toChar() else '.' }.toCharArray()) + "\""
        else -> ""
    }

    fun onCameraPermission(granted: Boolean) {
        cameraPermission = granted
        log.event("camera_permission", mapOf("granted" to granted))
        if (granted) toggleFocus() else focusText = "not reported (camera permission denied)"
    }

    /** The console left the screen: the phone camera must not keep running behind the live view. */
    fun stopFocus() {
        if (!focusOn) return
        focusMeter.stop()
        focusOn = false
        focusText = "Stopped"
    }

    fun toggleFocus() {
        if (focusOn) {
            focusMeter.stop()
            focusOn = false
            focusText = "Stopped"
        } else {
            focusOn = true
            focusMeter.start()
        }
    }

    fun saveLog() {
        viewModelScope.launch(Dispatchers.IO) {
            logMessage = try {
                if (LogExporter.saveToDownloads(ctx, log) != null) {
                    "Saved in Download/HeatBlend (the newest heatblend-*.log)"
                } else {
                    "Could not save the log"
                }
            } catch (e: Exception) {
                log.event("log_save_failed", mapOf("error" to e.toString()))
                "Could not save the log: ${e.message}"
            }
        }
    }

    /** Builds the share sheet off the main thread, then hands it to [launch] on the main thread. */
    fun shareLog(launch: (Intent) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val intent = LogExporter.shareIntent(ctx, log)
                withContext(Dispatchers.Main) { launch(intent) }
            } catch (e: Exception) {
                log.event("log_share_failed", mapOf("error" to e.toString()))
                logMessage = "Could not share the log: ${e.message}"
            }
        }
    }

    /** The console's raw preview and stats lines. Runs only while the console is on screen (the screen launches it). */
    suspend fun runPreview(): Unit = withContext(Dispatchers.Default) {
        val argb = IntArray(W * H)
        val raw = ShortArray(W * H) // private atomic snapshot; session.thermal can be mid-write
        var seen = 0L // frameSeq 0 means no frame yet
        var lastStats = 0L
        while (true) {
            delay(100)
            val seq = session.frameSeq.value
            if (seq != seen) {
                seen = seq
                session.snapshotThermal(raw)
                grayPreview(raw, argb)
                bitmap.setPixels(argb, 0, W, 0, 0, W, H)
                var lo = Int.MAX_VALUE
                var hi = Int.MIN_VALUE
                for (v in raw) {
                    val x = v.toInt() and 0xFFFF
                    if (x < lo) lo = x
                    if (x > hi) hi = x
                }
                readoutLine = "centre %.1f C   min %.1f C   max %.1f C".format(
                    rawToCelsius(spotMean(raw, W / 2, H / 2).toInt()), rawToCelsius(lo), rawToCelsius(hi),
                )
                previewTick++
            }
            val now = System.currentTimeMillis()
            if (now - lastStats >= 500) {
                lastStats = now
                statsLines = statsText()
            }
        }
    }

    private fun statsText(): List<String> {
        val s = session.stats.snapshot()
        val n = session.nativeStats()
        fun ms(ticks: Long?) = if (ticks == null) "-" else "%.2f".format(ticks / 15_000.0)
        return listOf(
            "State ${session.state.value}   fps %.1f   frames ${s.framesTotal} (blank ${s.blankFrames})   blank phase ${s.blankPhaseMs ?: "-"} ms".format(s.fps),
            "Native frames good ${n[NativeStats.GOOD]}  short ${n[NativeStats.BAD]}   ring drops ${n[NativeStats.FRAMES_DROPPED_RING]}",
            "PTS step ms  min ${ms(s.ptsStepMinTicks)}  mean ${s.ptsStepMeanTicks?.let { "%.2f".format(it / 15_000.0) } ?: "-"}  max ${ms(s.ptsStepMaxTicks)}",
            "Iso transfers completed ${n[NativeStats.ISO_COMPLETED]}  error ${n[NativeStats.ISO_ERROR]}  stall ${n[NativeStats.ISO_STALL]}  " +
                "overflow ${n[NativeStats.ISO_OVERFLOW]}  no-device ${n[NativeStats.ISO_NO_DEVICE]}  resubmit-failed ${n[NativeStats.RESUBMIT_FAILED]}",
            "Packets ${n[NativeStats.PACKETS]}   MB ${n[NativeStats.BYTES] / 1_000_000}   FFC events ${s.ffcEvents}   Calibrating: ${if (session.ffcActive.value) "yes" else "no"}",
            "wIndex probe: ${when (session.probeOk.value) { true -> "OK"; false -> "FAILED"; null -> "not run yet" }}",
        )
    }

    private fun formatFocus(r: FocusDistanceMeter.Reading): String =
        if (r.error != null) "Error: ${r.error}" else
            "diopters ${r.diopters ?: "not reported"}   metres ${r.meters?.let { "%.2f".format(it) } ?: "n/a"}   AF state ${r.afState}   lens state ${r.lensState}"

    /** The camera link belongs to [CameraRuntime] (process-wide); MainActivity's onStop closes it. */
    override fun onCleared() {
        focusMeter.stop()
    }
}
