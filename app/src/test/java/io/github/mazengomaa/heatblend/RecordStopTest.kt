package io.github.mazengomaa.heatblend

import io.github.mazengomaa.heatblend.capture.RecordResult
import io.github.mazengomaa.heatblend.capture.Recorder
import io.github.mazengomaa.heatblend.live.recordingMessage
import io.github.mazengomaa.heatblend.usb.ConnState
import io.github.mazengomaa.heatblend.usb.REASON_DEVICE_GONE
import io.github.mazengomaa.heatblend.usb.REASON_UNPLUGGED
import org.junit.Assert.assertEquals
import org.junit.Test

/** Why a recording stops when the link drops, and what the screen then says. */
class RecordStopTest {
    @Test fun theStopReasonFollowsTheLinkState() {
        val r = { s: ConnState -> CameraRuntime.recordStopReason(s) }
        assertEquals(null, r(ConnState.Streaming))
        assertEquals(Recorder.UNPLUGGED, r(ConnState.Disconnected(REASON_UNPLUGGED)))
        assertEquals(Recorder.UNPLUGGED, r(ConnState.Disconnected(REASON_DEVICE_GONE)))
        assertEquals(Recorder.UNPLUGGED, r(ConnState.NoCamera))
        assertEquals(Recorder.LINK_LOST, r(ConnState.Disconnected("stream stopped")))
        assertEquals(Recorder.LINK_LOST, r(ConnState.Connecting))
        assertEquals(Recorder.FAILED, r(ConnState.Failed("start failed: -7")))
    }

    private fun res(reason: String, ok: Boolean = true, video: Boolean = ok, raw: Boolean = false, frames: Int = 10) =
        RecordResult("S", reason, frames, 0, 400, ok, video, raw)

    @Test fun theMessageSaysWhyAndWhatWasKept() {
        assertEquals("Saved S", recordingMessage(res(Recorder.USER)))
        assertEquals("Recording stopped: camera unplugged", recordingMessage(res(Recorder.UNPLUGGED)))
        assertEquals("Recording stopped: camera link lost", recordingMessage(res(Recorder.LINK_LOST)))
        assertEquals("Recording stopped: camera failed", recordingMessage(res(Recorder.FAILED)))
        assertEquals("Recording stopped: less than 300 MB free", recordingMessage(res(Recorder.LOW_SPACE)))
        assertEquals(
            "Video not saved: encoder error; raw frames kept as S",
            recordingMessage(res(Recorder.ENCODER_ERROR, ok = false, video = false, raw = true)),
        )
        assertEquals(
            "Recording stopped: could not write the raw file; raw frames lost, video kept as S",
            recordingMessage(res(Recorder.WRITE_ERROR, ok = false, video = true, raw = false)),
        )
        assertEquals("Video not saved: encoder error", recordingMessage(res(Recorder.ENCODER_ERROR, ok = false)))
        assertEquals(
            "Saved S, but its settings failed: in the gallery after the app restarts",
            recordingMessage(res(Recorder.USER, ok = false, video = true, raw = true).copy(sidecarKept = false)),
        )
        assertEquals(
            "Saved S.mp4 in Movies/HeatBlend, but its settings failed: not in the gallery here",
            recordingMessage(res(Recorder.USER, ok = false, video = true).copy(sidecarKept = false)),
        )
        assertEquals("Video not saved: no picture recorded", recordingMessage(res(Recorder.USER, ok = false, frames = 0)))
        // L1: an internal error keeps the whole parts.
        assertEquals(
            "Recording stopped: internal error; saved S",
            recordingMessage(res(Recorder.INTERNAL, ok = false, video = true, raw = true)),
        )
        // A lost raw part is named, and only when raw frames were asked for.
        assertEquals(
            "Recording stopped: internal error; raw frames lost, video kept as S",
            recordingMessage(res(Recorder.INTERNAL, ok = false, video = true)),
        )
        assertEquals(
            "Recording stopped: internal error; video kept as S",
            recordingMessage(res(Recorder.INTERNAL, ok = false, video = true).copy(rawAsked = false)),
        )
        assertEquals("Recording stopped: 3.9 GB, the largest video. Saved S", recordingMessage(res(Recorder.SIZE_LIMIT)))
        assertEquals("Video not saved: internal error", recordingMessage(res(Recorder.INTERNAL, ok = false)))
        // The error came after the user's Stop (reason stays user): both parts kept, so no "without raw frames".
        assertEquals("Recording stopped; saved S", recordingMessage(res(Recorder.USER, ok = false, video = true, raw = true)))
    }
}
