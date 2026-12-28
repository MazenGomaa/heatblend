package io.github.mazengomaa.heatblend.phonecam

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
import io.github.mazengomaa.heatblend.log.AppLog
import java.util.concurrent.Executor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Opens the back camera with continuous autofocus and publishes LENS_FOCUS_DISTANCE (diopters) from the capture
 * results. This is what the phone's focus/laser system reports; whether it is usable as a distance is exactly
 * what the A0 test is meant to find out. The caller must hold the CAMERA permission.
 *
 * The camera needs an output surface to run: a small ImageReader whose images are discarded at once, so buffers are
 * always returned and the camera cannot stall waiting for a consumer. All state changes go through [lock].
 */
class FocusDistanceMeter(private val ctx: Context, private val log: AppLog, private val clock: () -> Long = System::currentTimeMillis) {
    data class Reading(val diopters: Float?, val meters: Float?, val afState: Int?, val lensState: Int?, val error: String? = null)

    private val _reading = MutableStateFlow<Reading?>(null)
    val reading: StateFlow<Reading?> = _reading

    private val lock = Any()
    private var thread: HandlerThread? = null
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var generation = 0 // bumped by stop(); callbacks from an older start() are ignored
    private var lastLog = 0L

    @SuppressLint("MissingPermission")
    fun start() {
        val gen: Int
        val handler: Handler
        synchronized(lock) {
            if (thread != null) return
            val ht = HandlerThread("focus-meter").also { it.start() }
            thread = ht
            handler = Handler(ht.looper)
            gen = ++generation
        }
        try {
            val mgr = ctx.getSystemService(CameraManager::class.java)
            val id = mgr.cameraIdList.firstOrNull {
                mgr.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: throw IllegalStateException("no back camera")
            mgr.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    val keep = synchronized(lock) {
                        if (gen == generation) camera = device
                        gen == generation
                    }
                    if (keep) startSession(device, handler, gen) else device.close() // stopped before it opened
                }

                override fun onDisconnected(device: CameraDevice) {
                    device.close()
                    fail(gen, "camera disconnected")
                }

                override fun onError(device: CameraDevice, error: Int) {
                    device.close()
                    fail(gen, "camera error $error")
                }
            }, handler)
        } catch (e: Exception) {
            fail(gen, e.message ?: e.javaClass.simpleName)
        }
    }

    private fun startSession(device: CameraDevice, handler: Handler, gen: Int) {
        try {
            val ir = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 2)
            ir.setOnImageAvailableListener({ r -> r.acquireLatestImage()?.close() }, handler)
            synchronized(lock) {
                if (gen != generation) {
                    ir.close()
                    return
                }
                reader = ir
            }
            val executor = Executor { handler.post(it) }
            val cfg = SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR, listOf(OutputConfiguration(ir.surface)), executor,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        val keep = synchronized(lock) {
                            if (gen == generation) session = s
                            gen == generation
                        }
                        if (!keep) {
                            s.close()
                            return
                        }
                        try {
                            val req = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                addTarget(ir.surface)
                                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                            }.build()
                            s.setRepeatingRequest(req, object : CameraCaptureSession.CaptureCallback() {
                                override fun onCaptureCompleted(
                                    session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult,
                                ) {
                                    if (synchronized(lock) { gen == generation }) publish(result)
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

    private fun publish(r: TotalCaptureResult) {
        val d = r.get(CaptureResult.LENS_FOCUS_DISTANCE)
        val reading = Reading(d, metersFromDiopters(d), r.get(CaptureResult.CONTROL_AF_STATE), r.get(CaptureResult.LENS_STATE))
        _reading.value = reading
        val now = clock()
        if (now - lastLog >= 1000) {
            lastLog = now
            log.event(
                "focus",
                mapOf("diopters" to reading.diopters, "meters" to reading.meters, "afState" to reading.afState, "lensState" to reading.lensState),
            )
        }
    }

    /** Reports the problem and tears everything down, so the next [start] begins clean. An error of an older start [gen] is ignored. */
    @androidx.annotation.VisibleForTesting
    internal fun fail(gen: Int, msg: String) {
        if (!end(gen)) return
        _reading.value = Reading(null, null, null, null, error = msg)
        log.event("focus_error", mapOf("error" to msg))
    }

    @androidx.annotation.VisibleForTesting
    internal fun currentGenerationForTest(): Int = synchronized(lock) { generation }

    fun stop() {
        end(null)
    }

    /** Ends the start [gen] (null: whichever runs); false when it was over already. */
    private fun end(gen: Int?): Boolean {
        val toClose: Triple<CameraCaptureSession?, CameraDevice?, ImageReader?>
        val ht: HandlerThread?
        synchronized(lock) {
            if (gen != null && gen != generation) return false
            generation++
            toClose = Triple(session, camera, reader)
            ht = thread
            session = null
            camera = null
            reader = null
            thread = null
        }
        try {
            toClose.first?.close()
            toClose.second?.close()
            toClose.third?.close()
        } catch (_: Exception) {
        }
        ht?.quitSafely()
        return true
    }
}
