package io.github.mazengomaa.heatblend.ui

import io.github.mazengomaa.heatblend.blend.BlendSettings
import io.github.mazengomaa.heatblend.blend.EdgeAlign
import io.github.mazengomaa.heatblend.core.BlendAlignment
import io.github.mazengomaa.heatblend.live.AlignView
import io.github.mazengomaa.heatblend.live.SyncMeasure
import org.junit.Assert.assertEquals
import org.junit.Test

/** The Blend panel and the Align screen (G2) say how the photo is aligned and what goes on. */
class BlendHintsTest {
    @Test fun theBlendPanelSaysHowItIsAligned() {
        assertEquals("Default alignment", alignedText(BlendSettings()))
        assertEquals("Aligned by hand", alignedText(BlendSettings(alignment = BlendAlignment(0.6, 0.01, 0.02))))
    }

    private fun message(
        failed: Boolean = false, ready: Boolean = true, auto: String? = null, sync: SyncMeasure = SyncMeasure.Idle, open: Boolean = false,
        view: AlignView = AlignView.Both,
    ) = alignMessage(failed, ready, auto, sync, open, view)

    /** One line, the first that applies. */
    @Test fun theAlignMessages() {
        val recording = SyncMeasure.Recording(0)
        val hint = "Drag to move the photo, pinch to size it."
        val finished = "Sync measurement finished: open Sync."
        assertEquals("Phone camera not available, trying again.", message(failed = true, ready = false, auto = "x", sync = recording))
        assertEquals("Waiting for the phone's picture…", message(ready = false, auto = "x", sync = recording))
        assertEquals("Measuring sync: wave a hand in front of both cameras.", message(auto = "x", sync = recording, view = AlignView.Thermal))
        assertEquals(finished, message(auto = "x", sync = SyncMeasure.Measured(120, 0.9)))
        assertEquals(finished, message(auto = "x", sync = SyncMeasure.Failed(SyncMeasure.TIMEOUT)))
        assertEquals("the menu says it itself", hint, message(sync = recording, open = true))
        assertEquals("x", message(auto = "x", sync = recording, open = true, view = AlignView.Thermal))
        assertEquals("Thermal only: choose Both or Photo to align.", message(view = AlignView.Thermal))
        assertEquals(hint, message())
        assertEquals(hint, message(view = AlignView.Photo))
    }

    @Test fun whatAutoAlignFound() {
        assertEquals("No phone picture yet.", autoAlignText(null))
        assertEquals("Auto-aligned. Check it, then Save.", autoAlignText(EdgeAlign.Result.Ok(BlendAlignment(), 0.82, 0.5, 2.0)))
        assertEquals("Not enough outlines. Point at something with clear edges.", autoAlignText(EdgeAlign.Result.Refused(EdgeAlign.TOO_FEW_EDGES)))
        assertEquals("No clear match. Align by hand.", autoAlignText(EdgeAlign.Result.Refused(EdgeAlign.AMBIGUOUS)))
    }
}
