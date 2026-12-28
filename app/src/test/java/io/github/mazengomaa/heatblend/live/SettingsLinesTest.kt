package io.github.mazengomaa.heatblend.live

import io.github.mazengomaa.heatblend.core.Correction
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.SavedCalibration
import io.github.mazengomaa.heatblend.core.TempUnit
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsLinesTest {
    private val s = LiveSettings()
    private val zone = TimeZone.getTimeZone("Africa/Cairo")

    private fun saved(day: Int) = SavedCalibration(
        Correction(1.0), 122, 298, emptyList(),
        GregorianCalendar(zone).apply { clear(); set(2026, Calendar.DECEMBER, day, 0, 30) }.timeInMillis, // still the day before in UTC
    )

    @Test fun measuring() = assertEquals("Emissivity 0.95, 1.00 m, 25.0 °C", measuringLine(s))

    @Test fun measuringInF() = assertEquals("Emissivity 0.95, 1.00 m, 77.0 °F", measuringLine(s.copy(unit = TempUnit.F)))

    @Test fun measuringBelowZero() = assertEquals("Emissivity 0.95, 1.00 m, −10.0 °C", measuringLine(s.copy(ambientC = -10.0)))

    @Test fun picture() = assertEquals(
        "Smooth 4x, Noise filter, Detail boost, 90°",
        pictureLine(s.copy(smoothing = 4, noiseFilter = true, detailBoost = true, orientation = Orientation(1, false))),
    )

    private val plain = s.copy(smoothing = 1, noiseFilter = false, detailBoost = false, orientation = Orientation(1, false))

    @Test fun pictureAllOff() = assertEquals("90°", pictureLine(plain))

    @Test fun pictureTurned() = assertEquals(
        "90°, flipped, turned 180° in the camera", pictureLine(plain.copy(orientation = Orientation(1, true), mirrorCamera = true)),
    )

    @Test fun focus() = assertEquals("Green edges from 80 %", focusLine(s.copy(focusEdgesFrom = 80)))

    @Test fun video() = assertEquals(
        "Raw data on, microphone off", videoLine(s.copy(recordRaw = true, recordAudio = false), rawAllowed = true, micBlocked = false),
    )

    @Test fun videoNoRaw() = assertEquals(
        "Microphone on", videoLine(s.copy(recordRaw = true, recordAudio = true), rawAllowed = false, micBlocked = false),
    )

    @Test fun videoBlocked() = assertEquals(
        "Raw data off, microphone blocked", videoLine(s.copy(recordRaw = false), rawAllowed = true, micBlocked = true),
    )

    @Test fun notCalibrated() = assertEquals("Camera values", calibrationLine(emptyMap(), zone))

    @Test fun calibratedBoth() = assertEquals(
        "Normal 12 Dec 2026, High 14 Dec 2026", calibrationLine(mapOf(Gain.LOW to saved(14), Gain.HIGH to saved(12)), zone),
    )

    @Test fun calibratedOne() = assertEquals(
        "Normal 12 Dec 2026, High: camera values", calibrationLine(mapOf(Gain.HIGH to saved(12)), zone),
    )
}
