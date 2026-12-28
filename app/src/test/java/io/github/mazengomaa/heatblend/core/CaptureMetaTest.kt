package io.github.mazengomaa.heatblend.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CaptureMetaTest {
    private val full = CaptureMeta(
        kind = "video", stem = "HeatBlend_20261109_101500", timeIso = "2026-11-09T10:15:00+01:00", app = "0.5.0-a3",
        gain = Gain.LOW, emissivity = 0.92, emsSent = 118, distanceM = 1.5, ambientC = 21.5, material = "Skin",
        calibration = SavedCalibration(Correction(-1.25, 1.04), 122, 294, listOf(30.0 to 31.5, 80.0 to 84.0), 1_700_000_000_123L),
        flattenB = 0.75, orientation = Orientation(3, true), palette = PaletteId.ARCTIC, rangeMode = RangeMode.Manual(10.5, 60.0),
        unit = TempUnit.F, tools = listOf(MeasureTool(1, "S1", Shape.Spot(10, 20))),
        markers = MarkerFlags(hot = true, cold = false, centre = true), deltaPair = 1 to 3,
        blend = BlendMeta(
            "outline", 0.6, BlendAlignment(1.1, -3.0, 2.5), -40L, "HeatBlend_20261109_101500_phone.jpg",
        ),
        msSinceStreamStart = 12_345L, ffc = true, settling = true, rawFile = "a.trv", renderedFile = "a.jpg", videoFile = "a.mp4",
        frames = 250, durationMs = 10_000L, audio = true, difference = true,
        otherCalibration = SavedCalibration(Correction(2.0, 1.0), 120, 295, emptyList(), 5L), otherFlattenB = -0.4,
        changedDuring = listOf("calibration", "flatten"),
    )

    @Test
    fun roundTripsEveryField() {
        assertEquals(full, parseCaptureMeta(full.toJson()))
        val minimal = CaptureMeta(kind = "photo", stem = "x")
        assertEquals(minimal, parseCaptureMeta(minimal.toJson()))
    }

    /** Up to 0.9.5 an alignment had a reference distance and a parallax, and the blend a distance. */
    @Test
    fun anOldBlendStillParses() {
        val old = """{"kind":"photo","blend":{"mode":"Mix","opacity":0.5,"distanceM":0.75,"syncMs":90,"alignment":
            {"scale":0.596,"dx":-0.037,"dy":0.02,"refDioptres":1.33,"parallax":0.11,"axisX":-0.059,"axisY":0.998}}}"""
        assertEquals(BlendMeta("Mix", 0.5, BlendAlignment(0.596, -0.037, 0.02), 90L), parseCaptureMeta(old).blend)
    }

    /** "gain" is the camera's (HIGH = the Normal range); "range" says what the app showed. */
    @Test
    fun sidecarNamesTheRangeNextToTheGain() {
        assertEquals("Normal", org.json.JSONObject(CaptureMeta(kind = "photo", gain = Gain.HIGH).toJson()).getString("range"))
        assertEquals("High", org.json.JSONObject(CaptureMeta(kind = "photo", gain = Gain.LOW).toJson()).getString("range"))
    }

    @Test
    fun oldFileWithoutBlendStillParses() {
        val old = """{"kind":"photo","stem":"s","gain":"HIGH","emissivity":0.95,"futureField":{"x":1},"tools":[{"id":1,"label":"S1","shape":"hexagon"}]}"""
        val m = parseCaptureMeta(old)
        assertNull(m.blend)
        assertEquals(false, m.frozen)
        assertEquals(true, parseCaptureMeta(CaptureMeta(frozen = true).toJson()).frozen)
        assertNull(m.calibration)
        assertEquals("s", m.stem)
        assertEquals(0.95, m.emissivity, 0.0)
        assertEquals(emptyList<MeasureTool>(), m.tools) // unknown shape skipped
        assertEquals(CaptureMeta(), parseCaptureMeta("{}"))
    }

    @Test
    fun filterSwitchesRoundTrip() {
        val m = CaptureMeta(noiseFilter = true, detailBoost = false)
        assertEquals(m, parseCaptureMeta(m.toJson()))
    }

    @Test
    fun oldSidecarHasNoFilterSwitches() {
        val m = parseCaptureMeta("{\"kind\":\"photo\"}")
        assertNull(m.noiseFilter)
        assertNull(m.detailBoost)
        val json = org.json.JSONObject(CaptureMeta().toJson())
        assertEquals(false, json.has("noiseFilter") || json.has("detailBoost"))
    }

    @Test
    fun toolsOfEveryShapeRoundTrip() {
        val tools = listOf(
            MeasureTool(1, "S1", Shape.Spot(0, 191)),
            MeasureTool(2, "L1", Shape.Line(5, 6, 250, 180)),
            MeasureTool(3, "B1", Shape.Box(200, 100, 10, 20)),
            MeasureTool(4, "C1", Shape.Circle(128, 96, 40)),
        )
        assertEquals(tools, parseCaptureMeta(CaptureMeta(tools = tools).toJson()).tools)
    }

    @Test
    fun incompleteRangeOrToolDoesNotFailTheParse() {
        val m = parseCaptureMeta(
            """{"stem":"s","rangeMode":{"type":"manual","loC":5},"tools":[{"id":1,"label":"S1","shape":"spot","x":3},{"id":2,"label":"S2","shape":"spot","x":4,"y":5}]}""",
        )
        assertEquals(RangeMode.Auto, m.rangeMode)
        assertEquals(listOf(MeasureTool(2, "S2", Shape.Spot(4, 5))), m.tools)
    }
}
