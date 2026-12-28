package io.github.mazengomaa.heatblend.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class EmissivityTest {
    private fun k(c: Double) = c + 273.15

    /** What the camera shows (degrees C) for a surface of true temperature trueC, emissivity eps, when set to epsUsed. */
    private fun shownFor(trueC: Double, eps: Double, epsUsed: Double, ambientC: Double): Double {
        val t = k(trueC); val tu = k(ambientC)
        val tm4 = eps * t.pow(4) + (1 - eps) * tu.pow(4)
        val shown4 = (tm4 - (1 - epsUsed) * tu.pow(4)) / epsUsed
        return shown4.pow(0.25) - 273.15
    }

    @Test fun blackbodyAtEpsilonOneIsTheReading() {
        assertEquals(k(63.2), blackbodyKelvin(63.2, 1.0, 25.0), 1e-9)
    }

    @Test fun solveRecoversKnownEmissivity() {
        val shown = shownFor(80.0, 0.6, 0.95, 25.0)
        val r = solveEmissivity(shown, 0.95, 25.0, 80.0)
        assertNotNull(r.emissivity)
        assertEquals(0.60, r.emissivity!!, 0.005)
        assertNull(r.warning)
    }

    @Test fun solveWithEpsilonUsedOneMatchesFormula() {
        val shown = 60.0; val ambient = 20.0; val trueC = 90.0
        val expected = (k(shown).pow(4) - k(ambient).pow(4)) / (k(trueC).pow(4) - k(ambient).pow(4))
        assertEquals(expected, solveEmissivity(shown, 1.0, ambient, trueC).emissivity!!, 1e-9)
    }

    @Test fun nearAmbientWarns() {
        val r = solveEmissivity(shownFor(30.0, 0.9, 1.0, 25.0), 1.0, 25.0, 30.0)
        assertEquals("Too close to ambient: result unreliable", r.warning)
        assertNotNull(r.emissivity)
    }

    @Test fun equalToAmbientGivesNullWithReason() {
        val r = solveEmissivity(25.0, 1.0, 25.0, 25.0)
        assertNull(r.emissivity)
        assertNotNull(r.warning)
    }

    @Test fun outOfRangeResultIsNull() {
        val r = solveEmissivity(100.0, 1.0, 25.0, 50.0)
        assertNull(r.emissivity)
        assertTrue(r.warning!!.isNotEmpty())
        val low = solveEmissivity(25.5, 1.0, 25.0, 100.0)
        assertNull(low.emissivity)
        assertNotNull(low.warning)
    }

    @Test fun tapeAtSameEpsilonIsUnchanged() {
        assertEquals(70.0, trueFromTape(70.0, 0.95, 25.0), 1e-9)
    }

    @Test fun tapeAtDifferentEpsilonIsCorrected() {
        val shown = shownFor(70.0, 0.95, 0.5, 25.0)
        assertEquals(70.0, trueFromTape(shown, 0.5, 25.0), 1e-9)
        assertEquals(70.0, trueFromTape(shownFor(70.0, 0.8, 1.0, 25.0), 1.0, 25.0, 0.8), 1e-9)
    }

    @Test fun materialsCoverTheSpecList() {
        val names = MATERIALS.map { it.name.lowercase() }
        val required = listOf("steel", "aluminium", "copper", "water", "wood", "concrete", "brick", "plaster", "paint",
            "glass", "plastic", "rubber", "skin", "electrical tape", "solder mask")
        for (r in required) assertTrue("missing $r", names.any { r in it })
        for (m in listOf("steel", "aluminium", "copper")) {
            assertTrue("$m polished", names.any { m in it && "polished" in it })
            assertTrue("$m oxidised", names.any { m in it && "oxidised" in it })
        }
        assertTrue(MATERIALS.all { it.emissivity in 0.01..1.0 && !it.user })
        assertEquals(MATERIALS.size, MATERIALS.map { it.name }.toSet().size)
        assertEquals(0.07, MATERIALS.first { it.name == "Steel, polished" }.emissivity, 0.0)
    }

    @Test fun userMaterialsRoundTrip() {
        val list = listOf(
            Material("Pipe, \"hot\" 1/2\"", 0.42, true),
            Material("a=b;c%d\\e\nf ünï", 0.9, true),
            Material("plain", 1.0, true),
        )
        assertEquals(list, decodeUserMaterials(encodeUserMaterials(list)))
        assertEquals(emptyList<Material>(), decodeUserMaterials(""))
    }

    @Test fun badUserEntriesAreSkipped() {
        val good = encodeUserMaterials(listOf(Material("ok", 0.5, true)))
        val s = "garbage,x=abc,=0.5,zero=0.0,big=2.0,nan=NaN,$good"
        assertEquals(listOf(Material("ok", 0.5, true)), decodeUserMaterials(s))
    }
}
