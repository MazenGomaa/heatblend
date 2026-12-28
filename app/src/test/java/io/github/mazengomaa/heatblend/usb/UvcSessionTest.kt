package io.github.mazengomaa.heatblend.usb

import io.github.mazengomaa.heatblend.core.Commands
import io.github.mazengomaa.heatblend.core.PropKind
import io.github.mazengomaa.heatblend.core.execute
import io.github.mazengomaa.heatblend.core.StreamState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

class UvcSessionTest {
    private val fake = FakeNativeUsb()
    private val log = RecordingLog()
    private val session = UvcSession(fake, log)

    @After
    fun tearDown() = session.close()

    private fun frames(blank: Int, normal: Int) {
        var pts = 0L
        repeat(blank) { fake.script += FakeNativeUsb.Item.Frame(true, pts); pts += 600_000 }
        repeat(normal) { fake.script += FakeNativeUsb.Item.Frame(false, pts); pts += 600_000 }
    }

    @Test
    fun thermalSnapshotIsNeverTorn() {
        repeat(1500) { frames(blank = 1, normal = 1) }
        assertTrue(session.open(7).ok)
        session.start()
        val dest = ShortArray(io.github.mazengomaa.heatblend.core.W * io.github.mazengomaa.heatblend.core.H)
        var torn = 0
        val deadline = System.nanoTime() + 20_000_000_000L // fail fast if the stream stalls instead of spinning
        while (session.frameSeq.value < 2900 && System.nanoTime() < deadline) {
            session.snapshotThermal(dest)
            val n = dest.count { (it.toInt() and 0xFFFF) == 0x8000 }
            if (n != 0 && n != dest.size && dest[0].toInt() != 0) torn++
        }
        assertTrue("stream stalled at frame ${session.frameSeq.value}", session.frameSeq.value >= 2900)
        assertEquals(0, torn)
    }

    @Test
    fun timedSnapshotCarriesTheFrameArrivalTime() {
        // The realtime clock ticks 1 ms per call; each frame is stamped once, on arrival, under the frame lock.
        val ticks = java.util.concurrent.atomic.AtomicLong(0)
        val timed = UvcSession(fake, log, realtimeNanos = { ticks.addAndGet(1_000_000L) })
        try {
            frames(blank = 0, normal = 3)
            assertTrue(timed.open(7).ok)
            val dest = ShortArray(io.github.mazengomaa.heatblend.core.W * io.github.mazengomaa.heatblend.core.H)
            val time = LongArray(1)
            timed.snapshotThermalTimed(dest, time)
            assertEquals(0L, time[0]) // no frame yet
            timed.start()
            waitFor { timed.frameSeq.value >= 3L }
            val seen = ticks.get()
            timed.snapshotThermalTimed(dest, time)
            assertTrue("time ${time[0]} of last frame, clock at $seen", time[0] in 1_000_000L..seen)
            assertEquals(seen, ticks.get()) // taking a snapshot never reads the clock
        } finally {
            timed.close()
        }
    }

    @Test
    fun startsThenStreamsThenProbes() {
        frames(blank = 2, normal = 3)
        assertTrue(session.open(7).ok)
        session.start()
        waitFor { session.state.value == StreamState.Streaming }
        waitFor { session.probeOk.value == true }
        val headers = fake.controlOuts.filter { it.second.size == 8 && it.second[0] == 0x05.toByte() }
        assertEquals(1, headers.size) // device info 0 sent exactly once
        assertTrue(session.frameSeq.value >= 1)
    }

    @Test
    fun probeFailureBlocksCommands() {
        fake.echoHeader = true
        frames(blank = 1, normal = 2)
        session.open(7)
        session.start()
        waitFor { session.probeOk.value == false }
        fake.controlOuts.clear()
        val outcome = runBlocking { session.run(Commands.getProp(PropKind.TPD, 5)) }
        assertFalse(outcome.ok)
        assertNotNull(outcome.error)
        assertTrue(fake.controlOuts.isEmpty())
    }

    /** U2: a probe that got no answer says nothing about wIndex: it is tried again; only a real echo blocks the commands. */
    @Test
    fun aProbeWithoutAnAnswerIsRetried() {
        fake.failControlWith = -7 // LIBUSB_ERROR_TIMEOUT
        frames(blank = 1, normal = 2)
        session.open(7)
        session.start()
        waitFor { log.events.any { it.first == "cmd" && it.second["ok"] == false } }
        fake.failControlWith = null
        waitFor { session.probeOk.value != null }
        assertEquals(true, session.probeOk.value)
    }

    @Test
    fun aProbeThatNeverGetsAnAnswerFailsAfterFourTries() {
        fake.failControlWith = -7
        frames(blank = 1, normal = 2)
        session.open(7)
        session.start()
        waitFor { session.probeOk.value == false }
        assertEquals(4, log.events.count { it.first == "cmd" })
    }

    @Test
    fun aRealEchoFailsAtOnce() {
        fake.echoHeader = true
        frames(blank = 1, normal = 2)
        session.open(7)
        session.start()
        waitFor { session.probeOk.value == false }
        assertEquals(1, log.events.count { it.first == "cmd" })
    }

    /** U3: frames that stop without an unplug must not leave the last picture looking live. */
    @Test
    fun aStreamWithoutFramesEndsWithAReason() {
        val s = UvcSession(fake, log, stallMs = 100, startStallMs = 5_000)
        try {
            frames(blank = 1, normal = 3)
            s.open(7)
            s.start()
            waitFor { s.state.value == StreamState.Streaming }
            assertEquals(null, s.endReason)
            waitFor { s.state.value == StreamState.Disconnected }
            assertEquals(REASON_STALLED, s.endReason)
            assertTrue(log.names().contains("stream_stalled"))
            frames(blank = 1, normal = 1)
            s.close()
            assertTrue(s.open(7).ok)
            assertTrue(s.start().ok) // and it can start again
            assertEquals(null, s.endReason)
        } finally {
            s.close()
        }
    }

    @Test
    fun aStartThatStaysBlankEndsWithAReason() {
        val s = UvcSession(fake, log, stallMs = 5_000, startStallMs = 100)
        try {
            frames(blank = 200, normal = 0)
            s.open(7)
            s.start()
            waitFor { s.state.value == StreamState.Disconnected }
            assertEquals(REASON_STALLED, s.endReason)
        } finally {
            s.close()
        }
    }

    @Test
    fun framesThatKeepComingNeverStall() {
        val s = UvcSession(fake, log, stallMs = 150, startStallMs = 150)
        try {
            frames(blank = 1, normal = 1)
            s.open(7)
            s.start()
            repeat(20) { Thread.sleep(25); frames(blank = 0, normal = 1) }
            assertEquals(StreamState.Streaming, s.state.value)
        } finally {
            s.close()
        }
    }

    @Test
    fun deviceGoneStopsStreamAndAllowsRestart() {
        frames(blank = 1, normal = 2)
        fake.script += FakeNativeUsb.Item.Code(-2)
        session.open(7)
        session.start()
        waitFor { session.state.value == StreamState.Disconnected }
        assertTrue(log.names().contains("device_gone"))

        frames(blank = 1, normal = 0) // the camera is back
        assertTrue(session.open(7).ok)
        session.start()
        waitFor { session.state.value != StreamState.Disconnected }
        assertEquals(StreamState.Starting, session.state.value)
    }

    @Test
    fun openFailureReportsReason() {
        fake.openResult = OpenResult(false, "LIBUSB_ERROR_ACCESS", emptyList(), emptyList())
        val r = session.open(7)
        assertFalse(r.ok)
        assertEquals("LIBUSB_ERROR_ACCESS", r.error)
        assertEquals(StreamState.Stopped, session.state.value)
        assertTrue(log.names().contains("open_failed"))
    }

    @Test
    fun gainCommandRefusedWhileStarting() {
        frames(blank = 3, normal = 0)
        session.open(7)
        session.start()
        waitFor { session.state.value == StreamState.Starting }
        fake.controlOuts.clear()
        val outcome = runBlocking { session.run(Commands.setProp(PropKind.TPD, 5, 0)) }
        assertFalse(outcome.ok)
        assertTrue(fake.controlOuts.isEmpty())
    }

    /** The fake stands in for a camera that wedges, so a gain write that slips past the session shows up. */
    @Test
    fun theFakeRefusesAGainWriteWithoutAStream() {
        val gain = Commands.setProp(PropKind.TPD, 5, 0)
        for (streaming in listOf(false, true, false)) {
            if (streaming) fake.startStream(1, 1) else fake.stopStream()
            val sent = runCatching { execute(UsbTransport(fake), gain, System::currentTimeMillis) }
            assertEquals(streaming, sent.isSuccess)
        }
        assertEquals(2, fake.gainWritesWithoutStream.get())
    }

    @Test
    fun startFailureLeavesSessionStopped() {
        fake.startResult = StartResult(false, "SET_CUR probe: LIBUSB_ERROR_IO (-1)", 0, 0)
        session.open(7)
        val r = session.start()
        assertFalse(r.ok)
        assertEquals(StreamState.Stopped, session.state.value)
        assertTrue(log.names().contains("start_failed"))
    }

    // ---- fixes from the final review: lifecycle serialisation, detach handling, queue depth ----

    private fun streamUntilProbed() {
        frames(blank = 1, normal = 3)
        session.open(7)
        session.start()
        waitFor { session.probeOk.value == true }
    }

    @Test
    fun isoQueueStaysBelowTheMediaTekLimit() {
        // A MediaTek host tears every frame at 256+ packets in flight; 32-packet transfers hit ENOMEM on Android 17.
        frames(blank = 1, normal = 1)
        session.open(7)
        session.start()
        assertEquals(16, fake.lastPackets)
        assertEquals(192, fake.lastTransfers * fake.lastPackets)
    }

    @Test
    fun smallerPacketsOnRetryKeepTheSameQueue() {
        frames(blank = 1, normal = 1)
        fake.startResults.add(StartResult(false, "submit iso transfer #0: LIBUSB_ERROR_NO_MEM", 4, 1536))
        session.open(7)
        session.start()
        assertEquals(8, fake.lastPackets)
        assertEquals(192, fake.lastTransfers * fake.lastPackets)
    }

    @Test
    fun doubleStartStartsNativeOnce() {
        frames(blank = 1, normal = 1)
        session.open(7)
        val results = List(2) { AtomicReference<StartResult?>() }
        val threads = results.map { r -> Thread { r.set(session.start()) } }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(1, fake.startCalls.get())
        assertEquals(1, results.count { it.get()!!.ok })
    }

    @Test
    fun concurrentStopsNeverOverlapInNative() {
        streamUntilProbed()
        fake.stopDelayMs = 60
        val threads = List(3) { Thread { session.stop() } } + Thread { session.markDisconnected("test") }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(0, fake.overlapViolations.get())
    }

    @Test
    fun unplugRaceDoesNotStopNativeTwiceAtOnce() {
        frames(blank = 1, normal = 2)
        fake.script += FakeNativeUsb.Item.Code(-2)
        fake.stopDelayMs = 80
        session.open(7)
        session.start()
        waitFor { session.state.value == StreamState.Disconnected }
        session.stop() // what the DETACHED broadcast handler does a few ms later
        assertEquals(0, fake.overlapViolations.get())
        assertEquals(StreamState.Disconnected, session.state.value)
    }

    /** U1: a gain switch without a stream wedges the camera, so the stream stays up until the write has finished. */
    @Test
    fun stopWaitsForARunningGainWrite() {
        streamUntilProbed()
        fake.controlDelayMs = 100 // several transfers per command
        fake.controlOuts.clear()
        val outcome = AtomicReference<CommandOutcome?>()
        var writesAtStop = -1
        var stoppedInControl = -1
        fake.onStop = { writesAtStop = fake.controlOuts.size; stoppedInControl = fake.inControl.get() }
        val cmd = Thread { outcome.set(runBlocking { session.run(Commands.setProp(PropKind.TPD, 5, 0)) }) }
        cmd.start()
        waitFor { fake.inControl.get() > 0 }
        session.stop()
        cmd.join()
        assertTrue(outcome.get()!!.ok)
        assertEquals(fake.controlOuts.size, writesAtStop) // every part of the write came before the native stop
        assertEquals(0, stoppedInControl)
        assertEquals(1, fake.stopCalls.get())
        assertEquals(StreamState.Stopped, session.state.value)
    }

    @Test
    fun stopGivesUpWaitingForAGainWriteThatHangs() {
        val s = UvcSession(fake, log, gainWaitMs = 100)
        try {
            frames(blank = 1, normal = 3)
            s.open(7)
            s.start()
            waitFor { s.probeOk.value == true }
            fake.controlDelayMs = 1_000
            val cmd = Thread { runBlocking { s.run(Commands.setProp(PropKind.TPD, 5, 0)) } }
            cmd.start()
            waitFor { fake.inControl.get() > 0 }
            s.stop()
            assertTrue(fake.inControl.get() > 0) // it did not wait for the write to end
            assertEquals(1, fake.stopCalls.get())
            fake.controlDelayMs = 0
            cmd.join()
        } finally {
            s.close()
        }
    }

    /** U1: the state still says Streaming while the native stop runs: a gain write must not start then. */
    @Test
    fun noGainWriteStartsOnceAStopHasBegun() {
        streamUntilProbed()
        fake.stopDelayMs = 300
        val entered = java.util.concurrent.CountDownLatch(1)
        fake.onStop = { entered.countDown() }
        val stop = Thread { session.stop() }
        stop.start()
        entered.await()
        fake.controlOuts.clear()
        val outcome = runBlocking { session.run(Commands.setProp(PropKind.TPD, 5, 0)) }
        assertTrue(outcome.refused)
        assertTrue(fake.controlOuts.isEmpty())
        stop.join()
    }

    @Test
    fun closeWaitsForARunningCommand() {
        streamUntilProbed()
        fake.controlDelayMs = 300
        val cmd = Thread { runBlocking { session.run(Commands.getProp(PropKind.TPD, 5)) } }
        cmd.start()
        waitFor { fake.inControl.get() > 0 }
        session.close()
        cmd.join()
        assertEquals(0, fake.closedDuringControl.get())
    }

    @Test
    fun sessionIsReusableAfterClose() {
        frames(blank = 1, normal = 1)
        session.open(7)
        session.start()
        waitFor { session.state.value == StreamState.Streaming }
        session.close()
        frames(blank = 1, normal = 1)
        assertTrue(session.open(7).ok)
        assertTrue(session.start().ok)
        waitFor { session.state.value == StreamState.Streaming }
        assertEquals(2, fake.startCalls.get())
    }

    @Test
    fun detachWhileStoppedBlocksCommands() {
        streamUntilProbed()
        session.stop()
        session.markDisconnected("detached")
        assertEquals(StreamState.Disconnected, session.state.value)
        assertEquals(null, session.probeOk.value)
        fake.controlOuts.clear()
        val outcome = runBlocking { session.run(Commands.getProp(PropKind.TPD, 5)) }
        assertFalse(outcome.ok)
        assertTrue(fake.controlOuts.isEmpty())
    }

    @Test
    fun commandOnAGoneDeviceMarksDisconnected() {
        streamUntilProbed()
        fake.failControlWith = -4 // LIBUSB_ERROR_NO_DEVICE
        val outcome = runBlocking { session.run(Commands.getProp(PropKind.TPD, 5)) }
        assertFalse(outcome.ok)
        assertEquals(StreamState.Disconnected, session.state.value)
    }
}
