package io.github.mazengomaa.heatblend.live

import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.SavedCalibration
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.core.fixed
import io.github.mazengomaa.heatblend.core.rangeLabelOf
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** The pages behind the Settings menu, in its order. */
enum class SettingsPage(val title: String) {
    Measuring("Measuring"), Picture("Picture"), Focus("Focus aid"), Video("Video"), App("App and camera")
}

/** "Emissivity 0.95, 1.00 m, 25.0 °C": the camera parameters, ambient in the display unit. */
fun measuringLine(s: LiveSettings): String = "Emissivity ${fixed(s.emissivity, 2)}, ${fixed(s.distanceM, 2)} m, ${ambientText(s)}"

/** "25.0 °C", in the display unit. */
fun ambientText(s: LiveSettings): String {
    val f = s.unit == TempUnit.F
    return fixed(if (f) s.ambientC * 9.0 / 5.0 + 32.0 else s.ambientC, 1).replace('-', '−') + if (f) " °F" else " °C"
}

/** What is on, then the rotation (always there, so the line is never empty). */
fun pictureLine(s: LiveSettings): String = listOfNotNull(
    if (s.smoothing > 1) "Smooth ${s.smoothing}x" else null,
    if (s.noiseFilter) "Noise filter" else null,
    if (s.detailBoost) "Detail boost" else null,
    "${s.orientation.quarterTurnsCw * 90}°",
    if (s.orientation.flipX) "flipped" else null,
    if (s.mirrorCamera) "turned 180° in the camera" else null,
).joinToString(", ")

fun focusLine(s: LiveSettings): String = "Green edges from ${s.focusEdgesFrom} %"

/** Without [rawAllowed] (Mix / Photo blend) raw data is left out; [micBlocked]: Android refuses the microphone for good. */
fun videoLine(s: LiveSettings, rawAllowed: Boolean, micBlocked: Boolean): String {
    val mic = "icrophone " + if (micBlocked) "blocked" else onOff(s.recordAudio)
    return if (rawAllowed) "Raw data ${onOff(s.recordRaw)}, m$mic" else "M$mic"
}

private fun onOff(on: Boolean) = if (on) "on" else "off"

/** Which camera ranges have the user's calibration and since when; the Normal range (gain HIGH) first. */
fun calibrationLine(saved: Map<Gain, SavedCalibration>, zone: TimeZone = TimeZone.getDefault()): String {
    if (saved.isEmpty()) return "Camera values"
    return listOf(Gain.HIGH, Gain.LOW).joinToString(", ") { g ->
        rangeLabelOf(g) + (saved[g]?.let { " " + dateText(it.savedAtMs, zone) } ?: ": camera values")
    }
}

/** "12 Dec 2026". */
fun dateText(ms: Long, zone: TimeZone = TimeZone.getDefault()): String =
    SimpleDateFormat("d MMM yyyy", Locale.US).apply { timeZone = zone }.format(Date(ms))
