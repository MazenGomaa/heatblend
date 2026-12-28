package io.github.mazengomaa.heatblend.ui

import kotlin.math.roundToInt

private const val MIN_SPAN_RAW = 3 * 64 // 3 degrees C in raw units (raw / 64 = kelvin)

/**
 * Grey preview of the raw thermal frame: percentile 1/99 % stretch with a 3 degree minimum span,
 * so one hot pixel cannot flatten the picture and a uniform scene is not stretched.
 * Shown unrotated and unmirrored, exactly as received, so the sensor orientation can be seen.
 */
fun grayPreview(raw: ShortArray, outArgb: IntArray) {
    val hist = IntArray(65_536)
    for (v in raw) hist[v.toInt() and 0xFFFF]++
    val n = raw.size
    val loTarget = (n * 0.01).toInt()
    val hiTarget = (n * 0.99).toInt()
    var lo = 0
    var hi = 65_535
    var acc = 0
    var haveLo = false
    for (v in hist.indices) {
        acc += hist[v]
        if (!haveLo && acc > loTarget) {
            lo = v
            haveLo = true
        }
        if (acc > hiTarget) {
            hi = v
            break
        }
    }
    if (hi - lo < MIN_SPAN_RAW) {
        val mid = (hi + lo) / 2
        lo = mid - MIN_SPAN_RAW / 2
        hi = mid + MIN_SPAN_RAW / 2
    }
    val span = (hi - lo).toFloat()
    for (i in raw.indices) {
        val t = ((raw[i].toInt() and 0xFFFF) - lo) / span
        val g = (t.coerceIn(0f, 1f) * 255f).roundToInt()
        outArgb[i] = (0xFF shl 24) or (g shl 16) or (g shl 8) or g
    }
}
