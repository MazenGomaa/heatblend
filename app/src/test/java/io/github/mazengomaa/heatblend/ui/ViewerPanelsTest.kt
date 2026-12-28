package io.github.mazengomaa.heatblend.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** Which facts of an open capture stand beside the temperatures and which have a line of their own. */
class ViewerPanelsTest {
    @Test fun shortFactsBesideLongOnesUnder() {
        val (beside, under) = splitFacts(listOf(
            "Raw data" to "Saved: can be measured again", "Picture" to "Noise filter on, Detail boost on", "Length" to "0:12",
            "Camera range" to "Normal at the start", "Emissivity" to "0.95 (Skin)", "Calibration" to "Yours, 2026-11-09",
            "Files" to "Raw data (781 kB)", "Name" to "x",
        ))
        assertEquals(listOf("Length", "Camera range", "Emissivity", "Calibration"), beside.map { it.first })
        assertEquals(listOf("Picture", "Files", "Name"), under.map { it.first })
    }

    @Test fun aLongValueGetsItsOwnLine() {
        val long = "Emissivity" to "0.95 (Skin), changed during the recording"
        val (beside, under) = splitFacts(listOf(long, "Calibration" to "None", "Name" to "x"))
        assertEquals(listOf("Calibration" to "None"), beside)
        assertEquals(listOf(long, "Name" to "x"), under)
    }

    @Test fun missingSettingsAreSaid() {
        assertEquals(listOf("Settings" to "Not saved"), splitFacts(listOf("Settings" to "Not saved")).first)
    }
}
