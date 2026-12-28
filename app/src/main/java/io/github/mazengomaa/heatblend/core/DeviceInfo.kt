package io.github.mazengomaa.heatblend.core

import java.util.Locale

/** device_info entries that hold NUL-padded ASCII (row 0 reads); 0 and 4 are binary. */
private val INFO_TEXT = setOf(1, 2, 3, 5, 6, 7)

/** TPD ids the Device info screen reads back: gain, ε, distance, ambient. */
val INFO_TPD_IDS = listOf(TPD_GAIN, TPD_EMS, TPD_DISTANCE, TPD_TU)

/** SHUTTER ids the Device info screen reads: auto shutter, min / max interval, id 6 ("any interval", unit unknown). */
val INFO_SHUTTER_IDS = listOf(0, 1, 2, 6)

private const val NO_ANSWER = "no answer"

/** What the Device info screen read from the camera, as the camera gave it; null = no answer. */
class DeviceInfo(
    /** device_info 0..7. */
    val info: List<ByteArray?>,
    /** By TPD id ([INFO_TPD_IDS]). */
    val tpd: Map<Int, Int?>,
    /** By SHUTTER id ([INFO_SHUTTER_IDS]). */
    val shutter: Map<Int, Int?>,
    /** `cur_vtemp`, the raw count (no °C scale known). */
    val vtemp: Int?,
)

/** A titled group of label/value rows on the Device info screen. */
data class InfoSection(val title: String, val rows: List<Pair<String, String>>)

fun hexBytes(b: ByteArray): String = b.joinToString(" ") { "%02x".format(it.toInt() and 0xFF) }

/**
 * One device_info answer as text: the text entries up to their first NUL, with any non-zero bytes after it in hex
 * ("SENSOR1 + cb 00 04 01 c0 00 00 01"); the binary entries, and a text entry that is not printable ASCII, in hex.
 */
fun decodeInfo(t: Int, data: ByteArray): String {
    if (t !in INFO_TEXT) return hexBytes(data)
    val end = data.indexOf(0).let { if (it < 0) data.size else it }
    if (end == 0 || (0 until end).any { data[it] !in 0x20..0x7E }) return hexBytes(data)
    val text = String(data, 0, end, Charsets.US_ASCII)
    val first = (end until data.size).firstOrNull { data[it] != 0.toByte() } ?: return text
    val last = (data.size - 1 downTo first).first { data[it] != 0.toByte() }
    return "$text + " + hexBytes(data.copyOfRange(first, last + 1))
}

/** The screen's sections: camera (or "Not read" without a read), its settings, shutter, vtemp, then stream and app. */
fun deviceInfoSections(d: DeviceInfo?, stats: StreamStats.Snapshot?, appVersion: String): List<InfoSection> {
    val out = mutableListOf<InfoSection>()
    if (d == null) {
        out += InfoSection("Camera", listOf("Camera" to "Not read: connect the camera and wait for the picture, then Refresh"))
    } else {
        fun info(t: Int) = d.info.getOrNull(t)?.let { decodeInfo(t, it) } ?: NO_ANSWER
        out += InfoSection("Camera", listOf(
            "Vendor" to info(2), "Firmware" to info(5), "Build date" to info(1), "Serial" to info(7),
            "Sensor id" to info(3), "Project" to info(6), "Version block" to info(0), "Info 4" to info(4),
        ))
        fun tpd(id: Int, f: (Int) -> String) = d.tpd[id]?.let(f) ?: NO_ANSWER
        out += InfoSection("Settings in the camera", listOf(
            "Gain" to tpd(TPD_GAIN) { v ->
                when (v) {
                    1 -> "1 = HIGH gain (${rangeLabelOf(Gain.HIGH)} range)"
                    0 -> "0 = LOW gain (${rangeLabelOf(Gain.LOW)} range)"
                    else -> "$v"
                }
            },
            "Emissivity" to tpd(TPD_EMS) { String.format(Locale.US, "%.2f (%d/128)", it / 128.0, it) },
            "Distance" to tpd(TPD_DISTANCE) { String.format(Locale.US, "%.2f m (%d)", it / 128.0, it) },
            "Ambient" to tpd(TPD_TU) { String.format(Locale.US, "%.2f °C (%d K)", it - 273.15, it) },
        ))
        fun sh(id: Int, f: (Int) -> String) = d.shutter[id]?.let(f) ?: NO_ANSWER
        out += InfoSection("Shutter", listOf(
            "Auto shutter" to sh(0) { if (it == 1) "On (1)" else if (it == 0) "Off (0)" else "$it" },
            "Min interval" to sh(1) { "$it s" },
            "Max interval" to sh(2) { "$it s" },
            "Id 6 interval" to sh(6) { "$it" },
        ))
        out += InfoSection("Internal temperature", listOf("cur_vtemp" to (d.vtemp?.let { "$it (raw count)" } ?: NO_ANSWER)))
    }
    if (stats != null) {
        out += InfoSection("Stream", listOf(
            "Frame rate" to String.format(Locale.US, "%.1f fps", stats.fps),
            "Frames" to "${stats.framesTotal}",
            "Shutter events" to "${stats.ffcEvents}",
            "Blank frames" to "${stats.blankFrames}",
        ))
    }
    out += InfoSection("App", listOf("App version" to appVersion))
    return out
}

/** Fields of the `device_info` log line. */
fun DeviceInfo.logFields(): Map<String, Any?> =
    info.indices.associate { "info$it" to info[it]?.let { b -> decodeInfo(it, b) } } +
        mapOf("gain" to tpd[TPD_GAIN], "ems" to tpd[TPD_EMS], "distanceRaw" to tpd[TPD_DISTANCE], "tu" to tpd[TPD_TU]) +
        INFO_SHUTTER_IDS.associate { "shutter$it" to shutter[it] } +
        mapOf("vtemp" to vtemp)
