package io.github.mazengomaa.heatblend.capture

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import io.github.mazengomaa.heatblend.log.AppLog
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAudioRecord
import org.robolectric.shadows.ShadowMediaCodec

/** The real [MediaCodecSink] with a microphone that hangs after its first sound: the recording ends without waiting for it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [MicTimeoutTest.TwoSampleCodec::class])
class MicTimeoutTest {
    private val dir: File = Files.createTempDirectory("mic").toFile()
    private val events: MutableList<String> = Collections.synchronizedList(ArrayList())
    private val log = object : AppLog {
        override fun event(name: String, fields: Map<String, Any?>) { events += name }
    }
    private val pictureIn = CountDownLatch(1)
    private val micHangs = CountDownLatch(1)
    private val micBack = CountDownLatch(1)

    @After fun after() {
        pictureIn.countDown()
        micBack.countDown()
        ShadowAudioRecord.clearSource()
        dir.deleteRecursively()
    }

    /** Either encoder: its format and a sample, nothing for now, then a last sample and the end of the stream. */
    @Implements(MediaCodec::class)
    class TwoSampleCodec : ShadowMediaCodec() {
        private var step = 0

        @Implementation fun createInputSurface(): Surface = Surface(SurfaceTexture(0))
        @Implementation fun signalEndOfInputStream() = Unit
        @Implementation fun dequeueOutputBuffer(info: MediaCodec.BufferInfo, timeoutUs: Long): Int {
            when (step++) {
                0 -> return MediaCodec.INFO_OUTPUT_FORMAT_CHANGED
                1, 3 -> info.set(0, 100, 1_000_000L * step, 0)
                2 -> return MediaCodec.INFO_TRY_AGAIN_LATER
                else -> info.set(0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
            return 0
        }
        @Implementation public override fun getOutputFormat(): MediaFormat =
            MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 768, 892)
        @Implementation fun getOutputBuffer(index: Int): ByteBuffer = ByteBuffer.allocateDirect(100)
        @Implementation public override fun releaseOutputBuffer(index: Int, render: Boolean) = Unit
    }

    @Test fun aMicrophoneThatNeverReturnsIsLeftBehindAndTheVideoIsKept() {
        ShadowAudioRecord.setSource(object : ShadowAudioRecord.AudioRecordSource {
            private var reads = 0
            override fun readInDirectBuffer(buffer: ByteBuffer, sizeInBytes: Int, isBlocking: Boolean): Int {
                pictureIn.await() // sound from before the first picture is dropped
                if (reads++ > 0) { micHangs.countDown(); micBack.await() }
                return sizeInBytes
            }
        })
        val sink = MediaCodecSink(log)
        val target = FileCaptureStore(dir).openVideo("HeatBlend_20261226_120000", raw = false)
        sink.begin(768, 892, 25, true, target)
        sink.frame(0) {}
        pictureIn.countDown()
        assertTrue("the microphone was never read twice", micHangs.await(30, TimeUnit.SECONDS))
        val mic = Thread.getAllStackTraces().keys.single { it.name == "rec-audio" }

        assertTrue("the video is kept", sink.end())
        assertTrue("end() waited for the microphone", mic.isAlive)
        assertEquals(1, events.count { it == "record_audio_join_timeout" })

        // The microphone comes back after the end: its thread finishes and its last sample is not written.
        assertEquals("two pictures and one sound", 300, sink.bytes)
        micBack.countDown()
        mic.join(30_000)
        assertFalse("the sound thread did not end", mic.isAlive)
        assertEquals(300, sink.bytes)
        assertNull("a late write was refused by the muxer, not by us", sink.audioError)
        target.finish("{}", keepVideo = true, keepRaw = false)
    }
}
