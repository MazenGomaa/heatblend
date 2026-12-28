package io.github.mazengomaa.heatblend.core

import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.math.abs
import kotlin.math.pow

data class Material(val name: String, val emissivity: Double, val user: Boolean = false)

/** Standard-table emissivities (long-wave infrared). */
val MATERIALS: List<Material> = listOf(
    Material("Steel, polished", 0.07),
    Material("Steel, oxidised", 0.79),
    Material("Stainless steel", 0.16),
    Material("Aluminium, polished", 0.05),
    Material("Aluminium, oxidised", 0.30),
    Material("Anodised aluminium", 0.77),
    Material("Copper, polished", 0.03),
    Material("Copper, oxidised", 0.65),
    Material("Brass, oxidised", 0.61),
    Material("Water", 0.96),
    Material("Ice", 0.97),
    Material("Wood", 0.90),
    Material("Concrete", 0.92),
    Material("Brick", 0.90),
    Material("Plaster", 0.91),
    Material("Paint (matt)", 0.94),
    Material("Glass", 0.92),
    Material("Plastic (opaque)", 0.94),
    Material("Rubber", 0.95),
    Material("Human skin", 0.98),
    Material("Black electrical tape", 0.95),
    Material("PCB solder mask", 0.91),
    Material("Ceramic", 0.94),
    Material("Paper", 0.93),
    Material("Fabric", 0.90),
    Material("Asphalt", 0.93),
    Material("Soil", 0.92),
    Material("Snow", 0.80),
)

/** Format: entries joined by ",", each "urlEncodedName=emissivity". URL encoding escapes commas, quotes, "=" and newlines. */
fun encodeUserMaterials(list: List<Material>): String =
    list.joinToString(",") { URLEncoder.encode(it.name, "UTF-8") + "=" + it.emissivity }

fun decodeUserMaterials(s: String): List<Material> =
    s.split(',').mapNotNull { entry ->
        val i = entry.lastIndexOf('=')
        if (i <= 0) return@mapNotNull null
        try {
            val name = URLDecoder.decode(entry.substring(0, i), "UTF-8")
            val e = entry.substring(i + 1).toDouble()
            if (name.isBlank() || !(e in 0.01..1.0)) null else Material(name, e, true)
        } catch (_: Exception) {
            null
        }
    }

private fun k4(c: Double) = (c + 273.15).pow(4)

/** T_m (kelvin) the camera measured, from what it showed after applying eps: T_m^4 = eps*T^4 + (1-eps)*TU^4. */
fun blackbodyKelvin(shownC: Double, eps: Double, ambientC: Double): Double =
    (eps * k4(shownC) + (1 - eps) * k4(ambientC)).pow(0.25)

data class EmissivityResult(val emissivity: Double?, val warning: String?)

const val NEAR_AMBIENT_C = 15.0

fun solveEmissivity(shownC: Double, epsUsed: Double, ambientC: Double, trueC: Double): EmissivityResult {
    val near = if (abs(trueC - ambientC) < NEAR_AMBIENT_C) "Too close to ambient: result unreliable" else null
    val den = k4(trueC) - k4(ambientC)
    if (abs(trueC - ambientC) < 0.5 || den == 0.0) {
        return EmissivityResult(null, "True temperature equals ambient: cannot solve")
    }
    val tm4 = blackbodyKelvin(shownC, epsUsed, ambientC).pow(4)
    val e = (tm4 - k4(ambientC)) / den
    if (e.isNaN() || e < 0.01 || e > 1.0) {
        return EmissivityResult(null, "Result outside 0.01-1.00: check the values")
    }
    return EmissivityResult(e, near)
}

/** True degrees C of a tape spot read at epsUsed, assuming the tape has emissivity tapeEps. */
fun trueFromTape(tapeShownC: Double, epsUsed: Double, ambientC: Double, tapeEps: Double = 0.95): Double {
    val tm4 = blackbodyKelvin(tapeShownC, epsUsed, ambientC).pow(4)
    val t4 = (tm4 - (1 - tapeEps) * k4(ambientC)) / tapeEps
    return t4.pow(0.25) - 273.15
}
