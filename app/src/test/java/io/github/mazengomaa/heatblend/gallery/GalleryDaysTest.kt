package io.github.mazengomaa.heatblend.gallery

import io.github.mazengomaa.heatblend.capture.CaptureItem
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class GalleryDaysTest {
    private val cairo = ZoneId.of("Africa/Cairo")

    private fun ms(local: String) = LocalDateTime.parse(local).atZone(cairo).toInstant().toEpochMilli()

    /** The days of captures taken at [times], seen at [now]: heading to how many. */
    private fun days(now: String, vararg times: String) =
        galleryDays(times.map { CaptureItem(it, "photo", ms(it), emptyMap()) }, ms(now), cairo).map { it.heading to it.items.map { i -> i.stem } }

    @Test fun todayYesterdayThenTheDate() = assertEquals(
        listOf(
            "Today" to listOf("2026-12-28T09:00", "2026-12-28T08:00"),
            "Yesterday" to listOf("2026-12-27T20:00"),
            "12 Nov 2026" to listOf("2026-11-12T10:00"),
        ),
        days("2026-12-28T12:00", "2026-12-28T09:00", "2026-12-28T08:00", "2026-12-27T20:00", "2026-11-12T10:00"),
    )

    @Test fun midnightSplitsTwoDays() = assertEquals(
        listOf("Today" to listOf("2026-12-28T00:01"), "Yesterday" to listOf("2026-12-27T23:59")),
        days("2026-12-28T00:02", "2026-12-28T00:01", "2026-12-27T23:59"),
    )

    /** 24 Apr 2026 has 23 hours in Cairo: 24 h before 25 Apr 00:30 is already 23 Apr. */
    @Test fun yesterdayAcrossAClockChange() = assertEquals(
        listOf("Yesterday" to listOf("2026-04-24T12:00"), "23 Apr 2026" to listOf("2026-04-23T23:50")),
        days("2026-04-25T00:30", "2026-04-24T12:00", "2026-04-23T23:50"),
    )

    @Test fun yesterdayAcrossANewYear() = assertEquals(
        listOf("Yesterday" to listOf("2026-12-31T23:00"), "30 Dec 2026" to listOf("2026-12-30T23:00")),
        days("2027-01-01T08:00", "2026-12-31T23:00", "2026-12-30T23:00"),
    )

    @Test fun noCapturesNoDays() = assertEquals(emptyList<Any>(), days("2026-12-28T12:00"))
}
