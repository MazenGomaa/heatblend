package io.github.mazengomaa.heatblend.core

/**
 * One frame as CSV: "# " + each of [meta], then [H] rows of [W] shown temperatures in sensor order
 * (row 0 = the sensor's top row), 2 decimals in [scale]'s unit. Each value is [raw] minus the flatten [offsets] (null =
 * none, clamped like the live view), then [scale]'s calibration; over range (HIGH gain, decided on the raw value) is
 * written as ">185" / ">365".
 */
fun frameCsv(raw: ShortArray, offsets: IntArray?, scale: TempScale, meta: List<String>): String {
    val sb = StringBuilder(W * H * 7 + 256)
    for (m in meta) sb.append("# ").append(m).append('\n')
    val over = scale.text(HIGH_GAIN_RAW_MAX.toDouble(), true).substringBefore(' ')
    val f = scale.unit == TempUnit.F
    for (y in 0 until H) {
        for (x in 0 until W) {
            val i = y * W + x
            if (x > 0) sb.append(',')
            val r = raw[i].toInt() and 0xFFFF
            if (scale.isOverRange(r)) {
                sb.append(over)
                continue
            }
            val w = if (offsets == null) r else (r - offsets[i]).coerceIn(0, 65535)
            val c = scale.celsius(w.toDouble())
            sb.append(fixed(if (f) c * 9.0 / 5.0 + 32.0 else c, 2))
        }
        sb.append('\n')
    }
    return sb.toString()
}
