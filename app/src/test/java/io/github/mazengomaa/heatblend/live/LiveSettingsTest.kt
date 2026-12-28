package io.github.mazengomaa.heatblend.live

import io.github.mazengomaa.heatblend.blend.BlendMode
import io.github.mazengomaa.heatblend.blend.BlendSettings
import io.github.mazengomaa.heatblend.core.BlendAlignment
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.PaletteId
import io.github.mazengomaa.heatblend.core.RangeLock
import io.github.mazengomaa.heatblend.core.RangeMode
import io.github.mazengomaa.heatblend.core.TempUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveSettingsTest {
    private class MemStore : KeyValueStore {
        val m = HashMap<String, Any>()
        override fun getInt(k: String, d: Int) = (m[k] as Int?) ?: d
        override fun getBoolean(k: String, d: Boolean) = (m[k] as Boolean?) ?: d
        override fun putInt(k: String, v: Int) { m[k] = v }
        override fun putBoolean(k: String, v: Boolean) { m[k] = v }
        override fun getFloat(k: String, d: Float) = (m[k] as Float?) ?: d
        override fun putFloat(k: String, v: Float) { m[k] = v }
        override fun getString(k: String, d: String) = (m[k] as String?) ?: d
        override fun putString(k: String, v: String) { m[k] = v }
        override fun remove(k: String) { m.remove(k) }
    }

    /** Counts the batches and names the keys written. */
    private class CountingStore : KeyValueStore {
        val m = MemStore()
        val keys = ArrayList<String>()
        var batches = 0
        var inBatch = false
        private fun note(k: String) { check(inBatch) { "$k written outside a batch" }; keys.add(k) }
        override fun getInt(k: String, d: Int) = m.getInt(k, d)
        override fun getBoolean(k: String, d: Boolean) = m.getBoolean(k, d)
        override fun putInt(k: String, v: Int) { note(k); m.putInt(k, v) }
        override fun putBoolean(k: String, v: Boolean) { note(k); m.putBoolean(k, v) }
        override fun getFloat(k: String, d: Float) = m.getFloat(k, d)
        override fun putFloat(k: String, v: Float) { note(k); m.putFloat(k, v) }
        override fun getString(k: String, d: String) = m.getString(k, d)
        override fun putString(k: String, v: String) { note(k); m.putString(k, v) }
        override fun remove(k: String) = m.remove(k)
        override fun batch(block: () -> Unit) { batches++; inBatch = true; try { block() } finally { inBatch = false } }
    }

    /** One batch per save, and only the keys whose value changed. */
    @Test fun aSaveWritesOnlyWhatChangedInOneBatch() {
        val c = CountingStore()
        val st = LiveSettingsStore(c)
        val a = LiveSettings(alarmHighC = null) // NaN is stored for "no alarm": NaN must count as unchanged too
        st.save(a)
        assertEquals(1, c.batches)
        assertEquals(a, st.load())
        c.keys.clear()
        st.save(a)
        assertEquals(emptyList<String>(), c.keys)
        val b = a.copy(blend = a.blend.copy(opacity = 0.35))
        st.save(b)
        assertEquals(listOf("blendOpacity"), c.keys)
        assertEquals(b, st.load())
        // Back to the earlier value: written again.
        c.keys.clear()
        st.save(a)
        assertEquals(listOf("blendOpacity"), c.keys)
        assertEquals(a, st.load())
        // Manual range writes its three keys; back to Auto only the mode.
        c.keys.clear()
        st.save(a.copy(rangeMode = RangeMode.Manual(10.0, 40.0)))
        assertEquals(setOf("rangeMode", "rangeLoC", "rangeHiC"), c.keys.toSet())
        c.keys.clear()
        st.save(a)
        assertEquals(listOf("rangeMode"), c.keys)
        assertEquals(a, st.load())
        assertEquals(6, c.batches)
    }

    /** Keys an older version wrote and no setting reads any more are removed on load; current keys stay. */
    @Test fun orphanKeysRemovedOnLoad() {
        val m = MemStore()
        val st = LiveSettingsStore(m)
        val s = LiveSettings(palette = PaletteId.values().last())
        st.save(s)
        m.putBoolean("blendDistanceAuto", true)
        m.putString("blendManualDistanceM", "3.0")
        m.putString("blendDistancePick", "focus")
        m.putString("blendManualDistance", "3.0")
        val current = m.m.keys.toSet() - setOf("blendDistanceAuto", "blendManualDistanceM", "blendDistancePick", "blendManualDistance")
        assertEquals(s, LiveSettingsStore(m).load())
        assertEquals(current, m.m.keys.toSet())
    }

    @Test fun defaultsWhenEmpty() {
        assertEquals(LiveSettings(), LiveSettingsStore(MemStore()).load())
    }

    @Test fun saveThenLoadRoundTrips() {
        val st = LiveSettingsStore(MemStore())
        val s = LiveSettings(Orientation(3, true), showHot = false, showCold = true, showCentre = false, mirrorCamera = true)
        st.save(s)
        assertEquals(s, st.load())
    }

    @Test fun outOfRangeQuarterTurnsAreNormalised() {
        val m = MemStore()
        m.putInt("quarterTurnsCw", 5)
        assertEquals(1, LiveSettingsStore(m).load().orientation.quarterTurnsCw)
        m.putInt("quarterTurnsCw", -1)
        assertEquals(3, LiveSettingsStore(m).load().orientation.quarterTurnsCw)
    }

    @Test fun newFieldsDefault() {
        val s = LiveSettingsStore(MemStore()).load()
        assertEquals(PaletteId.IRON, s.palette); assertEquals(TempUnit.C, s.unit)
        assertEquals(RangeMode.Auto, s.rangeMode)
        assertEquals(null, s.alarmHighC); assertEquals(null, s.alarmLowC)
    }

    @Test fun rangeLockRoundTripsAndDefaultsToAuto() {
        val m = MemStore(); val st = LiveSettingsStore(m)
        assertEquals(RangeLock.Auto, st.load().rangeLock)
        for (l in RangeLock.entries) {
            st.save(LiveSettings(rangeLock = l))
            assertEquals(l, st.load().rangeLock)
        }
        m.putString("rangeLock", "Bogus")
        assertEquals(RangeLock.Auto, st.load().rangeLock)
    }

    @Test fun recordSwitchesRoundTrip() {
        val st = LiveSettingsStore(MemStore())
        assertEquals(false, st.load().recordRaw); assertEquals(false, st.load().recordAudio)
        val s = LiveSettings(recordRaw = true, recordAudio = true)
        st.save(s)
        assertEquals(s, st.load())
    }

    @Test fun focusEdgesFromRoundTripsAndRejectsOddValues() {
        val st = LiveSettingsStore(MemStore())
        assertEquals(80, st.load().focusEdgesFrom)
        st.save(LiveSettings(focusEdgesFrom = 65))
        assertEquals(65, st.load().focusEdgesFrom)
        st.save(LiveSettings(focusEdgesFrom = 7))
        assertEquals(80, st.load().focusEdgesFrom)
    }

    @Test fun focusLimitHighRoundTripsAndRejectsOddValues() {
        val st = LiveSettingsStore(MemStore())
        assertEquals(0.6, st.load().focusLimitHigh, 0.0)
        st.save(LiveSettings(focusLimitHigh = 0.8))
        assertEquals(0.8, st.load().focusLimitHigh, 0.0)
        st.save(LiveSettings(focusLimitHigh = 7.0))
        assertEquals(0.6, st.load().focusLimitHigh, 0.0)
    }

    @Test fun smoothingRoundTripsAndRejectsOddValues() {
        val m = MemStore(); val st = LiveSettingsStore(m)
        assertEquals(1, st.load().smoothing)
        st.save(LiveSettings(smoothing = 4))
        assertEquals(4, st.load().smoothing)
        m.putInt("smoothing", 3)
        assertEquals(1, st.load().smoothing)
    }

    @Test fun noiseFilterAndDetailBoostAreOnAtFirstAndRoundTrip() {
        val st = LiveSettingsStore(MemStore())
        assertTrue(st.load().noiseFilter && st.load().detailBoost)
        st.save(LiveSettings(noiseFilter = false))
        assertTrue(!st.load().noiseFilter && st.load().detailBoost)
        st.save(LiveSettings(detailBoost = false))
        assertTrue(st.load().noiseFilter && !st.load().detailBoost)
    }

    @Test fun newFieldsRoundTrip() {
        val m = MemStore(); val st = LiveSettingsStore(m)
        val s = LiveSettings(palette = PaletteId.ARCTIC, unit = TempUnit.F, rangeMode = RangeMode.Manual(-5.0, 80.5),
            alarmHighC = 60.0, alarmLowC = null)
        st.save(s)
        assertEquals(s, st.load())
        assertEquals(true, (m.m["alarmLowC"] as Float).isNaN())
        st.save(s.copy(rangeMode = RangeMode.Auto, alarmHighC = null))
        assertEquals(RangeMode.Auto, st.load().rangeMode)
        assertEquals(null, st.load().alarmHighC)
    }

    @Test fun cameraParamsRoundTrip() {
        val st = LiveSettingsStore(MemStore())
        assertEquals(0.95, st.load().emissivity, 0.0); assertEquals(1.0, st.load().distanceM, 0.0)
        assertEquals(25.0, st.load().ambientC, 0.0); assertEquals(null, st.load().materialName)
        val s = LiveSettings(emissivity = 0.95, distanceM = 3.25, ambientC = 21.5, materialName = "Skin")
        st.save(s)
        assertEquals(s, st.load())
        st.save(s.copy(materialName = null))
        assertEquals(null, st.load().materialName)
    }

    @Test fun unknownPaletteNameFallsBackToIron() {
        val m = MemStore(); m.putString("palette", "NOPE")
        assertEquals(PaletteId.IRON, LiveSettingsStore(m).load().palette)
    }

    @Test fun blendRoundTrips() {
        val st = LiveSettingsStore(MemStore())
        val b = BlendSettings(
            mode = BlendMode.Mix, opacity = 0.35, syncMs = -40,
            alignment = BlendAlignment(0.62, 0.01, -0.02), thermalBelow = false, pipCorner = 2,
        )
        st.save(LiveSettings(blend = b))
        assertEquals(b, st.load().blend)
    }

    /** Up to 0.9.5 the alignment had a reference distance and a parallax, and Blend a distance: position and size stay. */
    @Test fun anOldAlignmentKeepsItsPositionAndSize() {
        val m = MemStore()
        m.putString("blendAlignment", """{"scale":0.596,"dx":-0.037,"dy":0.02,"refDioptres":1.33,"parallax":0.11,"axisX":-0.059,"axisY":0.998}""")
        m.putString("blendDistancePick", "focus"); m.putString("blendManualDistance", "0.75")
        m.putString("blendMode", "Mix"); m.putString("blendOpacity", "0.35"); m.putInt("blendSyncMs", 120)
        assertEquals(
            BlendSettings(mode = BlendMode.Mix, opacity = 0.35, syncMs = 120, alignment = BlendAlignment(0.596, -0.037, 0.02)),
            LiveSettingsStore(m).load().blend,
        )
    }

    @Test fun blendBadValuesFallBack() {
        val m = MemStore()
        m.putString("blendMode", "Sepia"); m.putString("blendOpacity", "1.7");
        m.putInt("blendSyncMs", 900); m.putString("blendAlignment", "{not json"); m.putInt("blendPipCorner", 7)
        val b = LiveSettingsStore(m).load().blend
        assertEquals(BlendMode.Thermal, b.mode)
        assertEquals(1.0, b.opacity, 0.0)
        assertEquals(300, b.syncMs)
        assertEquals(null, b.alignment)
        assertEquals(3, b.pipCorner)
    }
}
