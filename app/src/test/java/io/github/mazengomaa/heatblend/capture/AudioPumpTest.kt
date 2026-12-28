package io.github.mazengomaa.heatblend.capture

import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The microphone-to-AAC loop on a simulated clock. The microphone makes 44.1 kHz in real (virtual) time into a
 * buffer of fixed size and drops what does not fit (like AudioRecord's overflow); the encoder holds a few input and
 * output buffers, turns 1024 samples into one output, and takes no input while its outputs are full (back-pressure).
 */
class AudioPumpTest {
    private val rate = 44_100

    private class Sim(val rate: Int, val micCapSamples: Long) {
        var t = 0L // µs
        var buffered = 0L
        var lost = 0L
        var produced = 0L
        /** A timed wait in MediaCodec: on a phone it overshoots by a few ms (scheduling). */
        fun stall(timeoutUs: Long) = advance(timeoutUs + 7_000)
        fun advance(dt: Long) {
            t += dt
            val p = t * rate / 1_000_000L
            buffered += p - produced
            produced = p
            if (buffered > micCapSamples) { lost += buffered - micCapSamples; buffered = micCapSamples }
        }
    }

    private class Mic(val sim: Sim) : PcmSource {
        var reads = 0
        override fun read(buf: ByteBuffer, bytes: Int): Int {
            var want = bytes / 2L // a blocking read takes the samples as they come, so it can outlast the buffer
            while (true) {
                val take = minOf(want, sim.buffered)
                sim.buffered -= take
                want -= take
                if (want == 0L) break
                sim.advance(1_000)
            }
            sim.advance(100) // the call's own cost
            reads++
            buf.position(buf.position() + bytes)
            return bytes
        }
    }

    private class Codec(val sim: Sim, val inSlots: Int = 4, val outSlots: Int = 4) : AacCodec {
        private val inBufs = Array(inSlots) { ByteBuffer.allocate(16384) }
        private val freeIn = ArrayDeque((0 until inSlots).toList())
        private class Held(val slot: Int, var left: Long, val timeUs: Long, var used: Long = 0)
        private val held = ArrayDeque<Held>()
        private var pcm = 0L
        private var eosQueued = false
        private var eosOut = false
        private class Out(val size: Int, val timeUs: Long, val flags: Int)
        private val outs = arrayOfNulls<Out>(outSlots)
        private val ready = ArrayDeque<Int>()
        private var formatSent = false
        var frames = 0L

        private fun usedOut() = outs.count { it != null }

        private fun process() {
            while (usedOut() < outSlots) {
                if (pcm >= 1024) {
                    val h = held.first()
                    val time = h.timeUs + h.used * 1_000_000L / 44_100
                    var need = 1024L
                    pcm -= 1024
                    while (need > 0) {
                        val head = held.first()
                        val take = minOf(need, head.left)
                        head.left -= take; head.used += take; need -= take
                        if (head.left == 0L) { held.removeFirst(); freeIn.addLast(head.slot) }
                    }
                    put(Out(100, time, 0))
                    frames++
                } else if (eosQueued && !eosOut) {
                    held.forEach { freeIn.addLast(it.slot) }
                    held.clear()
                    pcm = 0
                    put(Out(0, 0, EOS_FLAG))
                    eosOut = true
                } else return
            }
        }

        private fun put(o: Out) {
            val i = outs.indexOfFirst { it == null }
            outs[i] = o
            ready.addLast(i)
        }

        override fun dequeueInput(timeoutUs: Long): Int {
            process()
            if (freeIn.isEmpty()) { sim.stall(timeoutUs); process() }
            return freeIn.removeFirstOrNull() ?: -1
        }

        override fun inputBuffer(idx: Int): ByteBuffer = inBufs[idx]

        override fun queueInput(idx: Int, size: Int, timeUs: Long, eos: Boolean) {
            val s = size / 2L
            if (s > 0) { held.addLast(Held(idx, s, timeUs)); pcm += s } else freeIn.addLast(idx)
            if (eos) eosQueued = true
            process()
        }

        override fun dequeueOutput(out: AacSample, timeoutUs: Long): Int {
            if (!formatSent) { formatSent = true; return AudioPump.FORMAT_CHANGED }
            process()
            if (ready.isEmpty() && timeoutUs > 0) { sim.stall(timeoutUs); process() }
            val i = ready.removeFirstOrNull() ?: return AudioPump.TRY_AGAIN
            val o = outs[i]!!
            out.size = o.size; out.timeUs = o.timeUs; out.flags = o.flags
            return i
        }

        override fun outputBuffer(idx: Int): ByteBuffer = ByteBuffer.allocate(outs[idx]!!.size)

        override fun releaseOutput(idx: Int) { outs[idx] = null; process() }
    }

    private class Result(val times: List<Long>, val formats: Int, val samples: Long)

    private fun run(sim: Sim, codec: Codec, mic: Mic, stopAtUs: Long): Result {
        val times = ArrayList<Long>()
        var formats = 0
        var samples = 0L
        val pump = AudioPump(mic, codec, AudioClock(rate), nowUs = { sim.t },
            onFormat = { formats++ },
            onSample = { _, s -> times += s.timeUs; samples += 1024 })
        pump.run(running = { sim.t < stopAtUs })
        return Result(times, formats, samples)
    }

    @Test(timeout = 30_000) fun thirtySecondsLoseNoSamples() {
        // The AudioRecord buffer the app asked for (8192 B = 4096 samples = 93 ms): the loop must keep up with it.
        val sim = Sim(rate, micCapSamples = 4096)
        val codec = Codec(sim)
        val mic = Mic(sim)
        val r = run(sim, codec, mic, stopAtUs = 30_000_000L)
        assertEquals("samples dropped by the microphone", 0L, sim.lost)
        assertEquals(1, r.formats)
        // Everything read went into the file (all but the last partial frame).
        val read = sim.produced - sim.buffered
        assertTrue("encoded ${r.samples} of $read", read - r.samples in 0 until 1024 + 4096)
        assertTrue("about 30 s encoded: ${r.samples}", r.samples > 29L * rate)
    }

    @Test(timeout = 30_000) fun outputTimesFollowTheSamplesAndOnlyGrow() {
        val sim = Sim(rate, micCapSamples = 44_100)
        val r = run(sim, Codec(sim), Mic(sim), stopAtUs = 5_000_000L)
        assertTrue(r.times.zipWithNext().all { (a, b) -> b > a })
        // 1024 samples = 23.2 ms apart (within rounding), no gaps since nothing was lost.
        val steps = r.times.zipWithNext { a, b -> b - a }
        assertTrue(steps.toString(), steps.all { it in 23_000L..23_500L })
    }

    @Test(timeout = 30_000) fun readsAreShortSoOneTurnNeverBlocksLong() {
        val sim = Sim(rate, micCapSamples = 44_100)
        val mic = Mic(sim)
        run(sim, Codec(sim), mic, stopAtUs = 2_000_000L)
        // 2 s at no more than 2048 samples (46 ms) per read: at least 43 reads.
        assertTrue("${mic.reads} reads", mic.reads >= 43)
    }

    private companion object { const val EOS_FLAG = 4 }
}
