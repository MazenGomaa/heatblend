package io.github.mazengomaa.heatblend.blend

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Range
import io.github.mazengomaa.heatblend.log.AppLog
import io.github.mazengomaa.heatblend.phonecam.hFovDeg
import java.util.concurrent.Executor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The phone's back main camera as a [PhoneFrameSource]: YUV frames at about 640x480, converted to ARGB on the camera
 * thread into a free [PhoneFrameRing] slot, stamped on the elapsedRealtimeNanos clock (the thermal frames' clock).
 * Continuous-picture AF; the focus distance comes from each capture result once the lens rests ([focusUpdate]; none when
 * the camera calls it uncalibrated). The caller must hold the CAMERA permission.
 *
 * One camera thread for the life of the source: opening, frames and closing all run on it in order, so a camera whose
 * open is still under way at [stop] is closed when it answers, and an image is never closed while it is being
 * converted.
 */
class Camera2FrameSource(
    private val ctx: Context,
    private val log: AppLog,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) : PhoneFrameSource {
    override val frames = PhoneFrameRing()
    private val _focus = MutableStateFlow<Double?>(null)
    override val focusDistanceM: StateFlow<Double?> = _focus
    private val _info = MutableStateFlow<PhoneCamInfo?>(null)
    override val info: StateFlow<PhoneCamInfo?> = _info

    private val lock = Any()
    private var handler: Handler? = null // guarded by lock; made at the first start()
    private var started = false // guarded by lock
    private var generation = 0 // guarded by lock; bumped by start() and stop(); callbacks from an older start() are ignored
    override val running: Boolean get() = synchronized(lock) { started }

    // Camera thread only.
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var afState: Int? = null // the newest capture result's, for the log
    private var lensState: Int? = null
    private var realtime = true
    @Volatile private var focusUsable = true // false: LENS_FOCUS_DISTANCE is uncalibrated (not metres), so no distance
    private var unknownClock = UnknownClock() // used when the timestamp source is UNKNOWN
    private var lastTimeNs = 0L
    private var frameNs = 40_000_000L
    private var count = 0
    private var dropped = 0
    private var convertNs = 0L // YUV to ARGB time this second
    private var nativeConvert = false // the last frame was converted by the native library
    // The image planes copied out once per frame (bulk copies are far cheaper than per-pixel buffer reads); made on the
    // first frame and when a plane grows.
    private var yBytes = ByteArray(0)
    private var uBytes = ByteArray(0)
    private var vBytes = ByteArray(0)
    private var lastLog = 0L

    override fun start() {
        val gen: Int
        val h: Handler
        synchronized(lock) {
            if (started) return
            started = true
            gen = ++generation
            h = handler ?: Handler(HandlerThread("phone-frames").also { it.start() }.looper).also { handler = it }
        }
        h.post { open(gen, h) }
    }

    private fun current(gen: Int): Boolean = synchronized(lock) { gen == generation }

    @SuppressLint("MissingPermission")
    private fun open(gen: Int, handler: Handler) {
        if (!current(gen)) return // stopped before its turn
        try {
            val mgr = ctx.getSystemService(CameraManager::class.java)
            val id = mainBackCamera(mgr) ?: throw IllegalStateException("no back camera")
            val c = mgr.getCameraCharacteristics(id)
            val sizes = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?.getOutputSizes(ImageFormat.YUV_420_888)?.map { it.width to it.height }.orEmpty()
            val (w, h) = choosePhoneSize(sizes)
            check(w * h <= frames.maxWidth * frames.maxHeight) { "no YUV size up to 640x480 (smallest ${w}x$h)" }
            val fps = choosePhoneFps(c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.map { it.lower to it.upper }.orEmpty())
            val focal = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 0f
            val sensorW = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width ?: 0f
            realtime = c.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) ==
                CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
            val cal = c.get(CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION)
            focusUsable = cal != null && cal != CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_UNCALIBRATED
            unknownClock = UnknownClock(); lastTimeNs = 0L; count = 0; dropped = 0; convertNs = 0L; lastLog = clock()
            frameNs = 1_000_000_000L / (fps?.second ?: 25)
            val info = PhoneCamInfo(
                hfovDeg = if (focal > 0f && sensorW > 0f) hFovDeg(focal, sensorW) else 0.0,
                focalMm = focal.toDouble(), sensorWidthMm = sensorW.toDouble(),
                sensorOrientation = c.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90,
                timestampRealtime = realtime, fpsRange = fps, width = w, height = h,
            )
            _info.value = info
            log.event(
                "phonecam_start",
                mapOf(
                    "id" to id, "size" to "${w}x$h", "fpsRange" to fps?.let { "${it.first}-${it.second}" },
                    "hfov" to info.hfovDeg, "timestampSource" to if (realtime) "REALTIME" else "UNKNOWN",
                    "focusCalibration" to when (cal) { 0 -> "UNCALIBRATED"; 1 -> "APPROXIMATE"; 2 -> "CALIBRATED"; else -> null },
                ),
            )
            mgr.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    if (current(gen)) {
                        camera = device
                        startSession(device, handler, gen, w, h, fps)
                    } else {
                        closing { device.close() } // stopped before it opened
                    }
                }

                override fun onDisconnected(device: CameraDevice) {
                    closing { device.close() }
                    fail(gen, "camera disconnected")
                }

                override fun onError(device: CameraDevice, error: Int) {
                    closing { device.close() }
                    fail(gen, "camera error $error")
                }
            }, handler)
        } catch (e: Exception) {
            fail(gen, e.message ?: e.javaClass.simpleName)
        }
    }

    /** The back camera with the largest sensor: the main one (a logical multi-camera reports its main sensor). */
    private fun mainBackCamera(mgr: CameraManager): String? = mgr.cameraIdList
        .map { it to mgr.getCameraCharacteristics(it) }
        .filter { it.second.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
        .maxByOrNull { (_, c) -> c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.let { it.width * it.height } ?: 0f }
        ?.first

    private fun startSession(device: CameraDevice, handler: Handler, gen: Int, w: Int, h: Int, fps: Pair<Int, Int>?) {
        try {
            val ir = ImageReader.newInstance(w, h, ImageFormat.YUV_420_888, 4)
            ir.setOnImageAvailableListener({ r -> onImage(r, gen) }, handler)
            reader = ir // closed by closeAll, also when a stop came meanwhile (its close is queued behind this)
            val executor = Executor { handler.post(it) }
            val cfg = SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR, listOf(OutputConfiguration(ir.surface)), executor,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        if (!current(gen)) {
                            closing { s.close() }
                            return
                        }
                        session = s
                        try {
                            val req = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                addTarget(ir.surface)
                                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                if (fps != null) set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(fps.first, fps.second))
                            }.build()
                            s.setRepeatingRequest(req, object : CameraCaptureSession.CaptureCallback() {
                                override fun onCaptureCompleted(
                                    session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult,
                                ) {
                                    afState = result.get(CaptureResult.CONTROL_AF_STATE)
                                    lensState = result.get(CaptureResult.LENS_STATE)
                                    synchronized(lock) { // with the check, so a stop's null is never overwritten
                                        if (gen == generation) {
                                            _focus.value = if (focusUsable) focusUpdate(_focus.value, result.get(CaptureResult.LENS_FOCUS_DISTANCE), afState, lensState) else null
                                        }
                                    }
                                }
                            }, handler)
                        } catch (e: Exception) {
                            fail(gen, e.message ?: e.javaClass.simpleName)
                        }
                    }

                    override fun onConfigureFailed(s: CameraCaptureSession) = fail(gen, "session configuration failed")
                },
            )
            device.createCaptureSession(cfg)
        } catch (e: Exception) {
            fail(gen, e.message ?: e.javaClass.simpleName)
        }
    }

    /** Camera thread: the newest image into a free ring slot, no allocation per frame. */
    private fun onImage(r: ImageReader, gen: Int) {
        val img = r.acquireLatestImage() ?: return
        try {
            if (!current(gen)) return
            val raw = img.timestamp
            val t = if (realtime) raw else unknownClock.toElapsed(raw, SystemClock.elapsedRealtimeNanos())
            if (lastTimeNs != 0L && t - lastTimeNs > frameNs * 3 / 2) dropped += ((t - lastTimeNs + frameNs / 2) / frameNs - 1).toInt()
            lastTimeNs = t
            val slot = frames.beginWrite()
            if (slot < 0) {
                dropped++
            } else {
                val p = img.planes
                val c0 = System.nanoTime()
                // Native first (same pixels, no plane copies); Kotlin when it cannot take the buffers.
                val native = NativeYuv.convert(
                    p[0].buffer, p[0].rowStride, p[1].buffer, p[2].buffer, p[1].rowStride, p[1].pixelStride,
                    img.width, img.height, frames.pixels(slot),
                )
                if (!native) {
                    yBytes = copyPlane(p[0].buffer, yBytes)
                    uBytes = copyPlane(p[1].buffer, uBytes)
                    vBytes = copyPlane(p[2].buffer, vBytes)
                    YuvToArgb.convert(
                        yBytes, p[0].rowStride, uBytes, vBytes, p[1].rowStride, p[1].pixelStride, img.width, img.height, frames.pixels(slot),
                    )
                }
                nativeConvert = native
                convertNs += System.nanoTime() - c0
                frames.endWrite(slot, img.width, img.height, t)
                count++
            }
        } finally {
            img.close()
        }
        val now = clock()
        if (now - lastLog >= 1000) {
            log.event("phonecam", mapOf(
                "fps" to count * 1000.0 / (now - lastLog), "dropped" to dropped,
                "convertMs" to if (count > 0) convertNs / 1e6 / count else null,
                "convert" to if (nativeConvert) "native" else "kotlin",
                "focusM" to _focus.value?.takeIf { it.isFinite() }, "af" to afState, "lens" to lensState,
            ))
            lastLog = now; count = 0; dropped = 0; convertNs = 0L
        }
    }

    /** Copies [b] (from its start) into [into], or into a new array when it is too small. */
    private fun copyPlane(b: java.nio.ByteBuffer, into: ByteArray): ByteArray {
        b.rewind()
        val n = b.remaining()
        val a = if (into.size >= n) into else ByteArray(n)
        b.get(a, 0, n)
        return a
    }

    /** Reports the problem and tears everything down, so the next [start] begins clean. */
    @Volatile override var onFailed: (() -> Unit)? = null

    /** [gen]: the start the error belongs to; an error from an older start (stopped since) is ignored. */
    @androidx.annotation.VisibleForTesting
    internal fun fail(gen: Int, msg: String) {
        if (!end(gen)) return
        log.event("phonecam_error", mapOf("error" to msg))
        onFailed?.invoke()
    }

    @androidx.annotation.VisibleForTesting
    internal fun currentGenerationForTest(): Int = synchronized(lock) { generation }

    override fun stop() {
        end(null)
    }

    /** Ends the start [gen] (null: whichever runs); false when it was over already. The camera closes on its own thread. */
    private fun end(gen: Int?): Boolean {
        synchronized(lock) {
            if (gen != null && gen != generation) return false
            generation++
            started = false
            _focus.value = null
            frames.clear()
            // Inside the lock, so a start right after this queues its open behind this close.
            handler?.post { closeAll() }
        }
        return true
    }

    /** Camera thread: closes what is open, each part whatever happened to the others. */
    private fun closeAll() {
        closing { session?.close() }
        closing { camera?.close() }
        closing { reader?.close() }
        session = null
        camera = null
        reader = null
        afState = null
        lensState = null
        // A frame converted while stop() ran was published after its clear(). Any newer start opens after this.
        frames.clear()
    }

    private inline fun closing(f: () -> Unit) {
        try { f() } catch (_: Exception) { }
    }
}
