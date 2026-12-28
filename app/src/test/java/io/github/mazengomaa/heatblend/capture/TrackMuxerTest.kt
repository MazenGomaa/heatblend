package io.github.mazengomaa.heatblend.capture

import android.media.MediaCodec
import android.media.MediaFormat
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** M1: the MP4 never waits for good for the microphone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TrackMuxerTest {
    private class FakeMuxer : SampleMuxer {
        val tracks = ArrayList<String>()
        val written = ArrayList<Pair<Int, Long>>()
        var started = false
        var stopped = false
        override fun addTrack(format: MediaFormat): Int {
            check(!started) { "track after start" }
            tracks += format.getString(MediaFormat.KEY_MIME)!!
            return tracks.size - 1
        }
        override fun start() { check(!started); started = true }
        override fun write(track: Int, buf: ByteBuffer, info: MediaCodec.BufferInfo) {
            check(started && !stopped && track >= 0)
            written += track to info.presentationTimeUs
        }
        override fun stop() { check(started); stopped = true }
        override fun release() {}
    }

    private val out = FakeMuxer()
    private val video = MediaFormat.createVideoFormat("video/avc", 64, 64)
    private val audio = MediaFormat.createAudioFormat("audio/mp4a-latm", 44_100, 1)

    private fun TrackMuxer.put(isVideo: Boolean, t: Long) =
        write(isVideo, ByteBuffer.allocate(10), MediaCodec.BufferInfo().also { it.set(0, 10, t, 0) })

    @Test fun aMicrophoneThatNeverStartsCostsOnlyTheSound() {
        val m = TrackMuxer(out, wantAudio = true)
        m.addTrack(video, isVideo = true)
        for (i in 0L until 20) m.put(true, i)
        assertFalse(out.started)
        assertTrue(m.finish())
        assertEquals((0L until 20).map { 0 to it }, out.written)
        assertTrue(m.audioDropped)
        assertEquals(200L, m.bytes)
    }

    @Test fun aLongRecordingWithAHungMicrophoneKeepsEveryPicture() {
        val m = TrackMuxer(out, wantAudio = true)
        m.addTrack(video, isVideo = true)
        for (i in 0L until 1000) m.put(true, i)
        assertTrue("does not keep the whole recording in memory", out.written.size > 800)
        // The microphone wakes up after all: too late for this file, and harmless.
        m.addTrack(audio, isVideo = false)
        m.put(false, 1000)
        assertTrue(m.finish())
        assertEquals((0L until 1000).map { 0 to it }, out.written)
        assertEquals(listOf("video/avc"), out.tracks)
    }

    @Test fun soundAndPicturesFromBeforeTheStartAreWrittenInOrder() {
        val m = TrackMuxer(out, wantAudio = true)
        m.addTrack(video, isVideo = true)
        m.put(true, 0)
        m.put(false, -5) // from before the first picture
        m.addTrack(audio, isVideo = false)
        m.put(false, 1)
        m.put(true, 2)
        assertTrue(m.finish())
        assertEquals(listOf(0 to 0L, 1 to 1L, 0 to 2L), out.written)
        assertFalse(m.audioDropped)
        m.put(true, 3) // a thread left behind: nothing after the end
        assertEquals(3, out.written.size)
    }

    @Test fun aMicrophoneThatFailsLaterKeepsItsTrack() {
        val m = TrackMuxer(out, wantAudio = true)
        m.addTrack(video, isVideo = true)
        m.addTrack(audio, isVideo = false)
        m.put(true, 0)
        m.audioLost()
        m.put(true, 1)
        assertTrue(m.finish())
        assertFalse(m.audioDropped)
        assertEquals(2, out.written.size)
    }

    @Test fun noPictureIsNoVideo() {
        assertFalse(TrackMuxer(out, wantAudio = true).finish())
        assertFalse(out.started)
    }
}
