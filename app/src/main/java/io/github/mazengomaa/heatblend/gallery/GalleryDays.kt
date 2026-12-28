package io.github.mazengomaa.heatblend.gallery

import io.github.mazengomaa.heatblend.capture.CaptureItem
import io.github.mazengomaa.heatblend.live.dateText
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone

/** The captures of one day under their [heading]: "Today", "Yesterday" or the date. */
class GalleryDay(val heading: String, val items: List<CaptureItem>)

/** [items] by the day they were taken in [zone], in the order given. */
fun galleryDays(items: List<CaptureItem>, nowMs: Long, zone: ZoneId): List<GalleryDay> {
    fun day(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
    val today = day(nowMs)
    return items.groupBy { day(it.time) }.map { (day, taken) ->
        val heading = when (day) {
            today -> "Today"
            today.minusDays(1) -> "Yesterday"
            else -> dateText(taken[0].time, TimeZone.getTimeZone(zone))
        }
        GalleryDay(heading, taken)
    }
}
