package io.github.mazengomaa.heatblend.live

import io.github.mazengomaa.heatblend.core.Correction
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.SavedCalibration

/** One string key per gain: "v1;a;b;ems;tu;savedAtMs;c1,t1|c2,t2". Corrupt or empty text loads as null. */
class CorrectionStore(private val store: KeyValueStore) {
    private fun key(g: Gain) = "cal_${g.name}"

    fun load(g: Gain): SavedCalibration? {
        val s = store.getString(key(g), "")
        if (s.isEmpty()) return null
        return try { parse(s) } catch (e: RuntimeException) { null }
    }

    fun save(g: Gain, c: SavedCalibration) = store.putString(key(g), format(c))

    fun reset(g: Gain) = store.putString(key(g), "")

    private fun format(c: SavedCalibration): String =
        listOf(
            "v1", c.correction.a, c.correction.b, c.emsAt, c.tuAt, c.savedAtMs,
            c.points.joinToString("|") { "${it.first},${it.second}" },
        ).joinToString(";")

    private fun parse(s: String): SavedCalibration? {
        val f = s.split(";")
        if (f.size != 7 || f[0] != "v1") return null
        val a = f[1].toDouble()
        val b = f[2].toDouble()
        if (!a.isFinite() || !b.isFinite() || b == 0.0) return null
        val pts = if (f[6].isEmpty()) emptyList() else f[6].split("|").map {
            val p = it.split(",")
            if (p.size != 2) return null
            val x = p[0].toDouble(); val y = p[1].toDouble()
            if (!x.isFinite() || !y.isFinite()) return null
            x to y
        }
        return SavedCalibration(Correction(a, b), f[3].toInt(), f[4].toInt(), pts, f[5].toLong())
    }
}
