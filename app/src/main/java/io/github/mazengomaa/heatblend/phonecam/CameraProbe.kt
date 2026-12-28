package io.github.mazengomaa.heatblend.phonecam

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import io.github.mazengomaa.heatblend.log.AppLog
import kotlin.math.atan

/** Names of the Camera2 characteristics we read; the Android adapter maps them, tests feed plain values. */
object CameraKeys {
    const val FACING = "facing"                      // Int, 1 = back
    const val FOCAL_LENGTHS = "focalLengths"         // FloatArray, mm
    const val SENSOR_SIZE = "sensorSize"             // Pair<Float, Float>, mm (width, height)
    const val FOCUS_CALIBRATION = "focusCalibration" // Int, 0 uncalibrated, 1 approximate, 2 calibrated
    const val MIN_FOCUS = "minFocus"                 // Float, diopters
    const val FPS_RANGES = "fpsRanges"               // List<Pair<Int, Int>>
    const val PHYSICAL_IDS = "physicalIds"           // Set<String>
}

data class CameraFacts(
    val id: String,
    val facingBack: Boolean,
    val focalLengthsMm: List<Float>,
    val sensorWidthMm: Float?,
    val sensorHeightMm: Float?,
    val hFovDeg: List<Double>,
    val focusCalibration: String,
    val minFocusDistanceDiopters: Float?,
    val fpsRanges: List<String>,
    val supports25fps: Boolean,
    val physicalIds: List<String>,
) {
    fun toFields(): Map<String, Any?> = mapOf(
        "id" to id, "facingBack" to facingBack, "focalLengthsMm" to focalLengthsMm,
        "sensorWidthMm" to sensorWidthMm, "sensorHeightMm" to sensorHeightMm, "hFovDeg" to hFovDeg,
        "focusCalibration" to focusCalibration, "minFocusDiopters" to minFocusDistanceDiopters,
        "fpsRanges" to fpsRanges, "supports25fps" to supports25fps, "physicalIds" to physicalIds,
    )
}

/** Horizontal field of view of a lens: 2 * atan(sensorWidth / (2 * focalLength)), in degrees. */
fun hFovDeg(focalMm: Float, sensorWidthMm: Float): Double =
    Math.toDegrees(2.0 * atan(sensorWidthMm / (2.0 * focalMm)))

fun metersFromDiopters(diopters: Float?): Float? = if (diopters != null && diopters > 0f) 1f / diopters else null

private val CALIBRATION_NAMES = listOf("UNCALIBRATED", "APPROXIMATE", "CALIBRATED")

fun factsFrom(id: String, get: (key: String) -> Any?): CameraFacts {
    val focal = (get(CameraKeys.FOCAL_LENGTHS) as? FloatArray)?.toList() ?: emptyList()
    val size = get(CameraKeys.SENSOR_SIZE) as? Pair<*, *>
    val w = size?.first as? Float
    val h = size?.second as? Float
    val ranges = (get(CameraKeys.FPS_RANGES) as? List<*>)?.mapNotNull { r ->
        val p = r as? Pair<*, *>
        val lo = p?.first as? Int
        val hi = p?.second as? Int
        if (lo != null && hi != null) lo to hi else null
    } ?: emptyList()
    val calibration = (get(CameraKeys.FOCUS_CALIBRATION) as? Int)?.let { CALIBRATION_NAMES.getOrNull(it) } ?: "not reported"
    return CameraFacts(
        id = id,
        facingBack = (get(CameraKeys.FACING) as? Int) == 1,
        focalLengthsMm = focal,
        sensorWidthMm = w,
        sensorHeightMm = h,
        hFovDeg = if (w != null) focal.map { hFovDeg(it, w) } else emptyList(),
        focusCalibration = calibration,
        minFocusDistanceDiopters = get(CameraKeys.MIN_FOCUS) as? Float,
        fpsRanges = ranges.map { "${it.first}-${it.second}" },
        supports25fps = ranges.any { 25 in it.first..it.second },
        physicalIds = (get(CameraKeys.PHYSICAL_IDS) as? Set<*>)?.map { it.toString() } ?: emptyList(),
    )
}

/** Reads every camera's characteristics. Needs no CAMERA permission. */
fun readAllFacts(ctx: Context): List<CameraFacts> {
    val mgr = ctx.getSystemService(CameraManager::class.java) ?: return emptyList()
    return mgr.cameraIdList.map { id ->
        val c = mgr.getCameraCharacteristics(id)
        factsFrom(id) { key ->
            when (key) {
                CameraKeys.FACING -> c.get(CameraCharacteristics.LENS_FACING)
                CameraKeys.FOCAL_LENGTHS -> c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                CameraKeys.SENSOR_SIZE -> c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.let { it.width to it.height }
                CameraKeys.FOCUS_CALIBRATION -> c.get(CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION)
                CameraKeys.MIN_FOCUS -> c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)
                CameraKeys.FPS_RANGES ->
                    c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.map { it.lower to it.upper }
                CameraKeys.PHYSICAL_IDS -> c.physicalCameraIds
                else -> null
            }
        }
    }
}

fun logAllFacts(ctx: Context, log: AppLog): List<CameraFacts> {
    val facts = try {
        readAllFacts(ctx)
    } catch (e: Exception) {
        log.event("camera_facts", mapOf("error" to (e.message ?: e.javaClass.simpleName)))
        return emptyList()
    }
    log.event("camera_facts", mapOf("cameras" to facts.map { it.toFields() }))
    return facts
}
