package io.github.mazengomaa.heatblend.capture

import java.nio.ByteBuffer

/** Sound written and lost in a recording, for the `record_stop` log line. */
data class AudioStats(val writtenMs: Long, val lostMs: Long)

/** The microphone: blocking reads of 16-bit mono PCM (AudioRecord on the phone). */
internal interface PcmSource {
    /** Reads up to [bytes] into [buf] at its position; the byte count, or a negative error code. */
    fun read(buf: ByteBuffer, bytes: Int): Int
}

/** One encoded output's size, time and MediaCodec flags. */
internal class AacSample {
    var size = 0
    var timeUs = 0L
    var flags = 0
}

/** The AAC encoder, as much of MediaCodec as the [AudioPump] uses. */
internal interface AacCodec {
    fun dequeueInput(timeoutUs: Long): Int
    fun inputBuffer(idx: Int): ByteBuffer
    fun queueInput(idx: Int, size: Int, timeUs: Long, eos: Boolean)
    /** An output index, or [AudioPump.TRY_AGAIN] / [AudioPump.FORMAT_CHANGED]; fills [out]. */
    fun dequeueOutput(out: AacSample, timeoutUs: Long): Int
    fun outputBuffer(idx: Int): ByteBuffer
    fun releaseOutput(idx: Int)
}

/**
 * Sample times from the sample count, anchored on the wall clock (elapsedRealtime, µs) at the first read. When a read
 * arrives more than [gapUs] later than its sample count says, the microphone dropped samples (AudioRecord overflow):
 * the clock jumps ahead to the wall time, leaving a gap in the sound instead of pulling all later sound earlier, and
 * [lostUs] counts the jump. Reading late from a full buffer looks the same only while the buffer holds more than
 * [gapUs]; the [AudioPump] reads in short chunks, so it never does in steady state. One thread only.
 */
class AudioClock(private val rate: Int, private val gapUs: Long = 200_000L) {
    private var startUs = -1L
    private var samples = 0L
    private var skippedUs = 0L

    /** Sound handed to the encoder. */
    val writtenUs: Long get() = samples * 1_000_000L / rate
    /** Gaps left for samples the microphone dropped. */
    val lostUs: Long get() = skippedUs
    /** The time of the next sample. */
    val nextUs: Long get() = startUs + skippedUs + writtenUs

    /** [n] samples just read at [nowUs]: the time of their first sample. */
    fun onRead(n: Int, nowUs: Long): Long {
        if (n <= 0) return nextUs
        val wallStart = nowUs - n * 1_000_000L / rate
        if (startUs < 0) startUs = wallStart
        val late = wallStart - nextUs
        if (late > gapUs) skippedUs += late
        val t = nextUs
        samples += n
        return t
    }
}

/**
 * Microphone to AAC encoder until [run]'s `running` turns false, then end of stream and the last outputs. Each turn
 * reads at most [CHUNK_SAMPLES] (46 ms, so no turn blocks long) and then takes every output the encoder has ready
 * (one 186 ms read makes ~8 AAC frames; taking one per turn backed the encoder up, it stopped taking input, and the
 * microphone overflowed: ~14 % of the sound lost and the rest pulled earlier).
 */
internal class AudioPump(
    private val mic: PcmSource,
    private val codec: AacCodec,
    private val clock: AudioClock,
    private val nowUs: () -> Long,
    private val onFormat: () -> Unit,
    private val onSample: (ByteBuffer, AacSample) -> Unit,
) {
    fun run(running: () -> Boolean) {
        val out = AacSample()
        var eosSent = false
        while (true) {
            if (!eosSent) {
                val inIdx = codec.dequeueInput(WAIT_US)
                if (inIdx >= 0) {
                    val buf = codec.inputBuffer(inIdx)
                    buf.clear()
                    val go = running()
                    val n = if (go) checkedAudioRead(mic.read(buf, minOf(buf.capacity(), CHUNK_SAMPLES * 2))) else 0
                    val us = clock.onRead(n / 2, nowUs())
                    if (!go) { codec.queueInput(inIdx, 0, us, true); eosSent = true } else codec.queueInput(inIdx, n, us, false)
                }
            }
            // Every ready output; after the end of stream, wait for the rest.
            while (true) {
                val idx = codec.dequeueOutput(out, if (eosSent) WAIT_US else 0)
                when {
                    idx == FORMAT_CHANGED -> onFormat()
                    idx >= 0 -> {
                        val eos = out.flags and FLAG_EOS != 0
                        if (out.size > 0 && out.flags and FLAG_CONFIG == 0) onSample(codec.outputBuffer(idx), out)
                        codec.releaseOutput(idx)
                        if (eos) return
                    }
                    else -> break // TRY_AGAIN (or the old OUTPUT_BUFFERS_CHANGED): back to the microphone
                }
            }
        }
    }

    companion object {
        const val TRY_AGAIN = -1 // MediaCodec.INFO_TRY_AGAIN_LATER
        const val FORMAT_CHANGED = -2 // MediaCodec.INFO_OUTPUT_FORMAT_CHANGED
        const val FLAG_CONFIG = 2 // MediaCodec.BUFFER_FLAG_CODEC_CONFIG
        const val FLAG_EOS = 4 // MediaCodec.BUFFER_FLAG_END_OF_STREAM
        const val WAIT_US = 10_000L
        const val CHUNK_SAMPLES = 2048
    }
}
