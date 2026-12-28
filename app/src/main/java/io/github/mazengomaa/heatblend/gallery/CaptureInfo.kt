package io.github.mazengomaa.heatblend.gallery

import io.github.mazengomaa.heatblend.capture.CaptureItem
import io.github.mazengomaa.heatblend.capture.CapturePart
import io.github.mazengomaa.heatblend.capture.CaptureStore
import io.github.mazengomaa.heatblend.capture.isDamaged
import io.github.mazengomaa.heatblend.core.CHANGED_DETAIL
import io.github.mazengomaa.heatblend.core.CHANGED_NOISE
import io.github.mazengomaa.heatblend.core.CaptureMeta
import io.github.mazengomaa.heatblend.core.fixed
import io.github.mazengomaa.heatblend.core.rangeLabelOf
import io.github.mazengomaa.heatblend.live.ToolList
import io.github.mazengomaa.heatblend.live.dateText
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToLong

/** The info card: [title], a photo's temperatures ([temps], empty without raw data) and the [lines], as label to text. */
class CaptureInfo(val title: String, val temps: List<Pair<String, String>>, val lines: List<Pair<String, String>>)

/** The parts the Files line names, in its order; the settings file only counts in the size. */
private val FILE_NAMES = listOf(
    CapturePart.RENDERED to "Picture", CapturePart.VIDEO to "Video", CapturePart.RAW to "Raw data", CapturePart.RAW_VIDEO to "Raw data",
    CapturePart.REF to "Reference", CapturePart.PHONE to "Phone photo",
)

/** What the card says of [item] saved with [meta]; [bytes] = all its files together, null when unknown. Unknown things are left out. */
fun captureInfo(item: CaptureItem, meta: CaptureMeta, temps: List<Pair<String, String>>, bytes: Long?): CaptureInfo {
    val video = item.kind == "video"
    fun changed(vararg what: String) = if (what.any { it in meta.changedDuring }) ", changed during the recording" else ""
    val lines = buildList {
        add("Raw data" to if (item.hasRaw) "Saved: can be measured again" else "Not saved")
        if (CapturePart.RENDERED in item.parts || CapturePart.VIDEO in item.parts) {
            val filters = listOfNotNull(
                meta.noiseFilter?.let { "Noise filter ${onOff(it)}" }, meta.detailBoost?.let { "Detail boost ${onOff(it)}" },
            )
            add("Picture" to when {
                meta.difference -> "Not filtered (Difference mode)"
                filters.isEmpty() -> "Filters not recorded"
                else -> filters.joinToString(", ") + changed(CHANGED_NOISE, CHANGED_DETAIL)
            })
        }
        if (video && meta.durationMs > 0) add("Length" to lengthText(meta.durationMs))
        // Every capture names its app: without it the settings here are only CaptureMeta's defaults.
        if (meta.app.isEmpty()) {
            add("Settings" to "Not saved")
        } else {
            add("Camera range" to rangeLabelOf(meta.gain) + if (video) " at the start" else "")
            add("Emissivity" to fixed(meta.emissivity, 2) + (meta.material?.let { " ($it)" } ?: "") + changed("emissivity"))
            add("Calibration" to (meta.calibration?.let { "Yours, ${dateText(it.savedAtMs)}" } ?: "None") + changed("calibration"))
        }
        val files = FILE_NAMES.filter { it.first in item.parts }.map { it.second }
        if (files.isNotEmpty()) {
            val names = files.mapIndexed { i, n -> if (i == 0) n else n.lowercase(Locale.US) }.joinToString(", ")
            add("Files" to names + (bytes?.let { " (${sizeText(it)})" } ?: ""))
        }
        add("Name" to item.stem)
    }
    val kind = if (isDamaged(item)) "Damaged capture" else if (video) "Video" else "Photo"
    val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(item.time))
    return CaptureInfo("$kind, ${dateText(item.time)}, $time", temps, lines)
}

/** Reads [item]'s files for its card. Blocking file work; never throws: what cannot be read only costs its own lines. */
fun readCaptureInfo(store: CaptureStore, item: CaptureItem): CaptureInfo {
    val temps = if (item.kind == "video" || CapturePart.RAW !in item.parts) emptyList() else runCatching {
        CaptureViewer.open(store, item) { null }.use { v ->
            v.render(ViewerOptions.of(v.meta), ToolList(), withProfile = false)
                ?.let { listOf("Hottest" to it.hotText, "Coldest" to it.coldText, "Centre" to it.centreText) }
        }
    }.getOrNull().orEmpty()
    val bytes = runCatching { item.parts.keys.sumOf { p -> store.openSeekable(item, p).use { it.length() } } }.getOrNull()
    return captureInfo(item, CaptureViewer.readMeta(store, item), temps, bytes)
}

/** "0:12", "1:05", "1:02:05": whole seconds, rounded down. */
fun lengthText(ms: Long): String {
    val s = ms / 1000
    return if (s < 3600) String.format(Locale.US, "%d:%02d", s / 60, s % 60)
    else String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
}

private fun sizeText(bytes: Long): String {
    val kb = (bytes / 1000.0).roundToLong().coerceAtLeast(1)
    return if (kb < 1000) "$kb kB" else "${fixed(bytes / 1e6, 1)} MB"
}

private fun onOff(on: Boolean) = if (on) "on" else "off"
