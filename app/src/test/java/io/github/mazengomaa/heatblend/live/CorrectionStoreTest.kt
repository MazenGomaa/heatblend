package io.github.mazengomaa.heatblend.live

import io.github.mazengomaa.heatblend.core.Correction
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.SavedCalibration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CorrectionStoreTest {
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

    private val cal = SavedCalibration(
        Correction(0.5, 1.025), 122, 298,
        listOf(20.0 to 21.0, 100.0 to 103.0), 1_700_000_000_123L,
    )

    @Test fun storeRoundTripsPerGain() {
        val s = CorrectionStore(MemStore())
        s.save(Gain.HIGH, cal)
        assertEquals(cal, s.load(Gain.HIGH))
        assertNull(s.load(Gain.LOW))
    }

    @Test fun roundTripOfOnePointWithoutPoints() {
        val s = CorrectionStore(MemStore())
        val c = SavedCalibration(Correction(-1.25, 1.0), 64, 300, listOf(30.0 to 28.75), 5L)
        s.save(Gain.LOW, c)
        assertEquals(c, s.load(Gain.LOW))
        val e = c.copy(points = emptyList())
        s.save(Gain.LOW, e)
        assertEquals(e, s.load(Gain.LOW))
    }

    @Test fun resetRemoves() {
        val s = CorrectionStore(MemStore())
        s.save(Gain.HIGH, cal)
        s.reset(Gain.HIGH)
        assertNull(s.load(Gain.HIGH))
    }

    @Test fun corruptTextLoadsNull() {
        val m = MemStore()
        val s = CorrectionStore(m)
        for (bad in listOf("garbage", "v1;x;1.0;1;2;3;", "v1;1.0", "v1;NaN;1.0;1;2;3;", "v1;1;0;1;2;3;")) {
            m.putString("cal_HIGH", bad)
            assertNull(bad, s.load(Gain.HIGH))
        }
    }
}
