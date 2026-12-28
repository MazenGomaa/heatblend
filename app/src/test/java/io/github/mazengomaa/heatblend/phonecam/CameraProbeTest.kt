package io.github.mazengomaa.heatblend.phonecam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraProbeTest {
    @Test
    fun fovFromFocalLength() {
        assertEquals(74.6, hFovDeg(6.3f, 9.6f), 0.1)
    }

    @Test
    fun mapsAllKeys() {
        val values: Map<String, Any?> = mapOf(
            CameraKeys.FACING to 1,
            CameraKeys.FOCAL_LENGTHS to floatArrayOf(6.3f, 2.2f),
            CameraKeys.SENSOR_SIZE to (9.6f to 7.2f),
            CameraKeys.FOCUS_CALIBRATION to 2,
            CameraKeys.MIN_FOCUS to 10.0f,
            CameraKeys.FPS_RANGES to listOf(15 to 15, 15 to 30, 30 to 30),
            CameraKeys.PHYSICAL_IDS to setOf("2", "3"),
        )
        val f = factsFrom("0") { values[it] }
        assertEquals("0", f.id)
        assertTrue(f.facingBack)
        assertEquals(listOf(6.3f, 2.2f), f.focalLengthsMm)
        assertEquals(9.6f, f.sensorWidthMm)
        assertEquals(7.2f, f.sensorHeightMm)
        assertEquals(2, f.hFovDeg.size)
        assertEquals(74.6, f.hFovDeg[0], 0.1)
        assertEquals("CALIBRATED", f.focusCalibration)
        assertEquals(10.0f, f.minFocusDistanceDiopters)
        assertEquals(listOf("15-15", "15-30", "30-30"), f.fpsRanges)
        assertTrue(f.supports25fps)
        assertEquals(listOf("2", "3"), f.physicalIds.sorted())
    }

    @Test
    fun missingKeysReportNotAvailable() {
        val f = factsFrom("9") { null }
        assertEquals("not reported", f.focusCalibration)
        assertFalse(f.facingBack)
        assertNull(f.sensorWidthMm)
        assertNull(f.minFocusDistanceDiopters)
        assertTrue(f.focalLengthsMm.isEmpty())
        assertTrue(f.hFovDeg.isEmpty())
        assertTrue(f.fpsRanges.isEmpty())
        assertFalse(f.supports25fps)
        assertTrue(f.physicalIds.isEmpty())
    }

    @Test
    fun fixedFpsRangesOutside25AreNotSupported() {
        val f = factsFrom("1") { if (it == CameraKeys.FPS_RANGES) listOf(30 to 30, 60 to 60) else null }
        assertFalse(f.supports25fps)
    }

    @Test
    fun calibrationNamesCoverAllValues() {
        val names = (0..2).map { v -> factsFrom("x") { if (it == CameraKeys.FOCUS_CALIBRATION) v else null }.focusCalibration }
        assertEquals(listOf("UNCALIBRATED", "APPROXIMATE", "CALIBRATED"), names)
    }

    @Test
    fun metersFromDiopters() {
        assertEquals(0.5f, metersFromDiopters(2.0f)!!, 1e-6f)
        assertNull(metersFromDiopters(0f))
        assertNull(metersFromDiopters(null))
    }
}
