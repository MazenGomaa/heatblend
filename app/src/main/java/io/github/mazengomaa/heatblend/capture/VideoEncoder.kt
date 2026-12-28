package io.github.mazengomaa.heatblend.capture

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.os.SystemClock
import android.view.Surface
import io.github.mazengomaa.heatblend.log.AppLog
import java.nio.ByteBuffer

/**
 * Where the [Recorder] sends the composed video frames. [begin] once (size, nominal frame rate, whether to record the
 * microphone, the files), then [frame] per frame from the Recorder's writer thread: [draw] paints the whole frame onto
 * the canvas it is given, and [timeNs] (SystemClock.elapsedRealtimeNanos when the frame was rendered) becomes its
 * presentation time. [end] finishes the file; false when it is not a playable video. All calls come from one thread;
 * after a [begin] that threw, [end] still releases whatever was made. A microphone that fails does not fail the video:
 * the recording goes on without sound and [audioError] says why (null while the sound is fine or off).
 */
interface FrameSink {
    fun begin(w: Int, h: Int, fps: Int, audio: Boolean, target: VideoTarget)
    fun frame(timeNs: Long, draw: (Canvas) -> Unit)
    fun end(): Boolean
    val audioError: String? get() = null
    /** Encoded bytes in the file so far. */
    val bytes: Long get() = 0L
    /** After [end] of a recording with sound: how much was written and lost; null without sound. */
    val audioStats: AudioStats? get() = null
}

/**
 * The thermal frame times of the frames posted to the encoder and not yet out of it, oldest first. The encoder gets
 * no B-frames ([MediaFormat.KEY_MAX_B_FRAMES] 0), so it outputs the frames in the order they went in: each output
 * buffer takes the oldest time. More outputs than inputs (never expected) get the last time plus 1 µs, so the times
 * only ever grow. Grows when full (not in steady state: the encoder holds only a few frames). One thread only.
 */
class FrameTimeFifo(capacity: Int = 16) {
    private var buf = LongArray(capacity)
    private var head = 0
    private var size = 0
    private var last = Long.MIN_VALUE

    /** Frames posted and not output yet. */
    val count: Int get() = size

    fun push(timeUs: Long) {
        if (size == buf.size) {
            val old = buf
            buf = LongArray(old.size * 2).also { n -> for (i in 0 until size) n[i] = old[(head + i) % old.size] }
            head = 0
        }
        buf[(head + size) % buf.size] = timeUs
        size++
    }

    /** The time of the next output buffer. */
    fun next(): Long {
        val t = if (size > 0) {
            buf[head].also { head = (head + 1) % buf.size; size-- }
        } else if (last == Long.MIN_VALUE) 0L else last + 1
        last = t
        return t
    }
}

/**
 * The phone's [FrameSink]: H.264 (AVC) from an input surface ([MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface],
 * 8 Mbit/s, an I-frame every second, no B-frames) drawn with `lockHardwareCanvas`, and, when audio is on, the
 * microphone through [AudioRecord] (44.1 kHz mono) into AAC-LC at 96 kbit/s, both muxed into the target's MP4
 * ([MediaMuxer], MPEG-4) by a [TrackMuxer], which starts the file without sound when the microphone never comes.
 *
 * Presentation times: each posted frame's thermal time ([timeNs]) goes into a [FrameTimeFifo]; with no B-frames the
 * encoder outputs frames in post order, so each output buffer takes the oldest time (the surface's own stamps, on
 * another clock, are not used). The audio carries the same clock (elapsedRealtime, from the [AudioRecord] position).
 * Times are written relative to the first video frame; audio from before it is dropped. A microphone failure ends only
 * the sound ([FrameSink.audioError]).
 *
 * An audio thread still running 2 s after [end] asked it to finish is left behind (`record_audio_join_timeout` in
 * [log]): nothing is written after [TrackMuxer.finish].
 *
 * Android only (MediaCodec); JVM tests use a fake sink. Compiled here, exercised on the emulator.
 */
class MediaCodecSink(private val log: AppLog? = null) : FrameSink {
    private lateinit var video: MediaCodec
    private lateinit var surface: Surface
    @Volatile private var tracks: TrackMuxer? = null // set by begin
    private val videoInfo = MediaCodec.BufferInfo()
    @Volatile private var baseUs = -1L // the first video frame's time: 0 in the file
    private val times = FrameTimeFifo() // writer thread only
    private var begun = false

    private var audio: AudioThread? = null
    @Volatile private var audioFailure: Throwable? = null

    override val audioError: String?
        get() = audioFailure?.toString() ?: if (tracks?.audioDropped == true) "the microphone did not start" else null

    override val bytes: Long get() = tracks?.bytes ?: 0L

    override fun begin(w: Int, h: Int, fps: Int, audio: Boolean, target: VideoTarget) {
        val vf = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, VIDEO_BIT_RATE)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0) // output in input order: the frame times map in order
        }
        try {
            video = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            video.configure(vf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            surface = video.createInputSurface()
            video.start()
            tracks = TrackMuxer(AndroidMuxer(MediaMuxer(target.fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)), audio)
            if (audio) this.audio = AudioThread().also { it.start() }
            begun = true
        } catch (e: Exception) {
            releaseAll()
            throw e
        }
    }

    override fun frame(timeNs: Long, draw: (Canvas) -> Unit) {
        val us = timeNs / 1000
        if (baseUs < 0) baseUs = us
        val canvas = surface.lockHardwareCanvas()
        try {
            draw(canvas)
        } finally {
            times.push(us) // before the post, so its output can never come first
            surface.unlockCanvasAndPost(canvas)
        }
        drainVideo(false)
    }

    override fun end(): Boolean {
        if (!begun) {
            releaseAll()
            return false
        }
        // A failed microphone does not fail the video (audioError). A thread that does not end in time is left behind:
        // TrackMuxer.finish (below) keeps it from writing.
        if (audio?.finish() == false) log?.event("record_audio_join_timeout", mapOf("waitedMs" to END_TIMEOUT_MS))
        try {
            video.signalEndOfInputStream()
            drainVideo(true)
        } catch (e: Exception) {
            log?.event("record_end_error", mapOf("error" to e.toString())) // what was encoded before is still in the file
        }
        runCatching { video.stop() }
        runCatching { video.release() }
        runCatching { surface.release() }
        return tracks!!.finish()
    }

    /** After a failed [begin] (or an [end] after one): releases whatever was made, skipping what was not. */
    private fun releaseAll() {
        runCatching { audio?.finish() }
        if (::video.isInitialized) {
            runCatching { video.stop() }
            runCatching { video.release() }
        }
        if (::surface.isInitialized) runCatching { surface.release() }
        runCatching { tracks?.finish() }
    }

    private fun drainVideo(toEnd: Boolean) {
        val deadline = SystemClock.elapsedRealtime() + END_TIMEOUT_MS
        while (true) {
            val idx = video.dequeueOutputBuffer(videoInfo, if (toEnd) DRAIN_WAIT_US else 0)
            when {
                idx == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!toEnd || SystemClock.elapsedRealtime() > deadline) return
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> tracks!!.addTrack(video.outputFormat, isVideo = true)
                idx >= 0 -> {
                    val buf = video.getOutputBuffer(idx)
                    val eos = videoInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    val config = videoInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    // Each frame's output takes its input's time, in order; an empty end-of-stream buffer had no input.
                    if (!config && (videoInfo.size > 0 || !eos)) {
                        videoInfo.presentationTimeUs = times.next() - baseUs
                        if (buf != null && videoInfo.size > 0) tracks!!.write(isVideo = true, buf, videoInfo)
                    }
                    video.releaseOutputBuffer(idx, false)
                    if (eos) return
                }
            }
        }
    }

    override val audioStats: AudioStats?
        get() = audio?.let { a -> a.clock.let { AudioStats(it.writtenUs / 1000, it.lostUs / 1000) } }

    /**
     * Reads the microphone and feeds the AAC encoder on its own thread until [finish], through an [AudioPump]. Sample
     * times come from the sample count since the first read, anchored at the elapsedRealtime of that read, with a gap
     * where the microphone dropped samples ([AudioClock]). The AudioRecord buffer holds about a second, so a slow turn
     * does not overflow it. A failure ends the sound only ([TrackMuxer.audioLost]).
     */
    private inner class AudioThread : Thread("rec-audio") {
        @Volatile private var running = true
        val clock = AudioClock(SAMPLE_RATE) // read by audioStats after finish (join)

        /** Tells the thread to stop and waits up to 2 s; false when it is still running. */
        fun finish(): Boolean {
            running = false
            join(END_TIMEOUT_MS)
            return !isAlive
        }

        @SuppressLint("MissingPermission") // asked for by the Mic switch; the recording is audio-free without it
        override fun run() {
            var rec: AudioRecord? = null
            var aac: MediaCodec? = null
            try {
                val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                val r = AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(min * 2, SAMPLE_RATE * 2)) // ~1 s of 16-bit mono
                rec = r
                check(r.state == AudioRecord.STATE_INITIALIZED) { "microphone not available" }
                val af = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 1).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BIT_RATE)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
                }
                val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
                aac = c
                c.configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                c.start()
                r.startRecording()
                val info = MediaCodec.BufferInfo()
                val mic = object : PcmSource {
                    override fun read(buf: ByteBuffer, bytes: Int) = r.read(buf, bytes) // an error ends the sound
                }
                val codec = object : AacCodec {
                    override fun dequeueInput(timeoutUs: Long) = c.dequeueInputBuffer(timeoutUs)
                    override fun inputBuffer(idx: Int): ByteBuffer = c.getInputBuffer(idx)!!
                    override fun queueInput(idx: Int, size: Int, timeUs: Long, eos: Boolean) =
                        c.queueInputBuffer(idx, 0, size, timeUs, if (eos) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    override fun dequeueOutput(out: AacSample, timeoutUs: Long): Int {
                        val i = c.dequeueOutputBuffer(info, timeoutUs)
                        out.size = info.size; out.timeUs = info.presentationTimeUs; out.flags = info.flags
                        return i
                    }
                    override fun outputBuffer(idx: Int): ByteBuffer = c.getOutputBuffer(idx)!!
                    override fun releaseOutput(idx: Int) = c.releaseOutputBuffer(idx, false)
                }
                AudioPump(mic, codec, clock, nowUs = { SystemClock.elapsedRealtimeNanos() / 1000 },
                    onFormat = { tracks!!.addTrack(c.outputFormat, isVideo = false) },
                    onSample = { buf, s ->
                        val base = baseUs
                        if (base >= 0) {
                            info.presentationTimeUs = s.timeUs - base // before the first video frame: negative, dropped by write
                            tracks!!.write(isVideo = false, buf, info)
                        }
                    },
                ).run(running = { running })
            } catch (e: Throwable) {
                audioFailure = e
                runCatching { tracks!!.audioLost() }
            } finally {
                runCatching { rec?.stop() }
                runCatching { rec?.release() }
                runCatching { aac?.stop() }
                runCatching { aac?.release() }
            }
        }
    }

    private companion object {
        const val VIDEO_BIT_RATE = 8_000_000
        const val SAMPLE_RATE = 44_100
        const val AUDIO_BIT_RATE = 96_000
        const val DRAIN_WAIT_US = 10_000L
        const val END_TIMEOUT_MS = 2_000L
    }
}

/** [n] bytes from AudioRecord.read; a negative result is an error code (dead microphone), thrown so the audio thread ends the sound. */
internal fun checkedAudioRead(n: Int): Int = if (n < 0) throw IllegalStateException("microphone read error $n") else n
