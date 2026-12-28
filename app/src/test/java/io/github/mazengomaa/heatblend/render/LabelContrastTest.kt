package io.github.mazengomaa.heatblend.render

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/**
 * G4: the red hot label was hard to read over the white / yellow hot area (its box let ~37 % of the picture through).
 * Worst case is the box over white: every marker colour must reach WCAG AA (4.5:1) there.
 */
class LabelContrastTest {
    private fun lin(c: Int): Double { val s = c / 255.0; return if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4) }
    private fun lum(r: Int, g: Int, b: Int) = 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b)
    private fun lum(argb: Int) = lum(argb shr 16 and 255, argb shr 8 and 255, argb and 255)

    /** [LABEL_BG] (black at its alpha) over a white picture. */
    private fun boxOverWhite(): Double {
        val a = (LABEL_BG ushr 24) / 255.0
        val v = (255 * (1 - a)).toInt()
        return lum(v, v, v)
    }

    private fun contrast(fg: Int): Double { val l1 = lum(fg); val l2 = boxOverWhite(); return (maxOf(l1, l2) + 0.05) / (minOf(l1, l2) + 0.05) }

    @Test fun everyMarkerColourIsReadableOnItsBoxOverWhite() {
        for ((name, c) in listOf("hot" to HOT, "cold" to COLD, "centre" to CENTRE)) {
            assertTrue("$name contrast ${contrast(c)}", contrast(c) >= 4.5)
        }
    }
}
