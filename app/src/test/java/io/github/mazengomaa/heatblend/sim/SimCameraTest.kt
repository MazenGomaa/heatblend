package io.github.mazengomaa.heatblend.sim

import io.github.mazengomaa.heatblend.core.Commands
import io.github.mazengomaa.heatblend.core.CommandError
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.PropKind
import io.github.mazengomaa.heatblend.core.THERMAL_OFFSET
import io.github.mazengomaa.heatblend.core.TPD_GAIN
import io.github.mazengomaa.heatblend.core.VendorCommand
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.core.decodeProp
import io.github.mazengomaa.heatblend.core.execute
import io.github.mazengomaa.heatblend.usb.UsbIoException
import io.github.mazengomaa.heatblend.usb.UsbTransport
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The simulated camera's gain, shutter and read behaviour, driven with the app's own command builders. */
class SimCameraTest {
    private fun run(sim: SimCamera, c: VendorCommand) = execute(UsbTransport(sim), c, System::currentTimeMillis).data
    private fun prop(sim: SimCamera, k: PropKind, id: Int) = decodeProp(checkNotNull(run(sim, Commands.getProp(k, id))))
    private fun info(sim: SimCamera, t: Int) = checkNotNull(run(sim, Commands.deviceInfo(t)))
    private fun text(b: ByteArray) = String(b).trimEnd('\u0000')

    private fun streaming(sim: SimCamera) = sim.also { it.startStream(4, 1536) }

    /** Reads one frame as raw values (the app's thermal half, little-endian). */
    private fun frame(sim: SimCamera): ShortArray {
        sim.emit()
        val buf = ByteBuffer.allocate(THERMAL_OFFSET + 2 * W * H)
        assertTrue(sim.awaitFrame(buf, 100) > 0)
        return ShortArray(W * H) { i ->
            ((buf.get(THERMAL_OFFSET + 2 * i).toInt() and 0xFF) or (buf.get(THERMAL_OFFSET + 2 * i + 1).toInt() shl 8)).toShort()
        }
    }

    private fun hot(sim: SimCamera) {
        sim.noiseC = 0.0
        sim.scene = SimCamera.Scene { x, _ -> (if (x < 128) 40.0 else 250.0) to 1.0 }
    }

    @Test fun gainSwitchFreezesThenGivesLowGainAboveTheHighCeiling() {
        val sim = streaming(SimCamera()); hot(sim)
        assertEquals(1, prop(sim, PropKind.TPD, TPD_GAIN))
        val before = frame(sim)
        assertEquals("HIGH saturates at the ceiling", 29_328, before[200].toInt() and 0xFFFF)
        run(sim, Commands.setProp(PropKind.TPD, TPD_GAIN, 0))
        assertEquals(0, prop(sim, PropKind.TPD, TPD_GAIN))
        repeat(100) { assertTrue("frozen frame $it", frame(sim).contentEquals(before)) }
        val low = frame(sim)
        val c = (low[200].toInt() and 0xFFFF) / 64.0 - 273.15
        assertEquals(250.0, c, 0.6)
        assertTrue("above the HIGH ceiling", (low[200].toInt() and 0xFFFF) > 29_328)
        assertEquals("quantised to 32 raw", 0, (low[200].toInt() and 0xFFFF) % 32)
        assertEquals(40.0, (low[10].toInt() and 0xFFFF) / 64.0 - 273.15, 0.6)
    }

    @Test fun gainWriteWithoutAStreamIsRefused() {
        val sim = SimCamera()
        try {
            run(sim, Commands.setProp(PropKind.TPD, TPD_GAIN, 0))
            fail("expected a transfer error")
        } catch (_: UsbIoException) {
        }
        assertEquals(1, sim.gain)
    }

    @Test fun gainBackToHighRestoresTheCeiling() {
        val sim = streaming(SimCamera()); hot(sim)
        run(sim, Commands.setProp(PropKind.TPD, TPD_GAIN, 0))
        repeat(101) { frame(sim) }
        run(sim, Commands.setProp(PropKind.TPD, TPD_GAIN, 1))
        repeat(101) { frame(sim) }
        assertEquals(29_328, frame(sim)[200].toInt() and 0xFFFF)
    }

    @Test fun manualShutterRefusedAtStartThenAccepted() {
        val sim = streaming(SimCamera())
        try {
            run(sim, Commands.manualFfc())
            fail("expected 0x0E")
        } catch (e: CommandError) {
            assertEquals(0x0E, e.status)
        }
        repeat(750) { frame(sim) }
        run(sim, Commands.manualFfc())
        val a = frame(sim); val b = frame(sim)
        assertTrue("the accepted shutter freezes the picture", a.contentEquals(b))
    }

    @Test fun shutterRefusedFramesIsConfigurable() {
        val sim = streaming(SimCamera(shutterRefusedFrames = 0))
        run(sim, Commands.manualFfc())
    }

    @Test fun autoShutterFiresOnlyWhenSwitchedOn() {
        val sim = streaming(SimCamera(autoFfcFrames = 10)); sim.noiseC = 1.0
        assertEquals(1, prop(sim, PropKind.SHUTTER, 0))
        var repeats = 0
        var prev = frame(sim)
        repeat(30) { val f = frame(sim); if (f.contentEquals(prev)) repeats++; prev = f }
        assertTrue("auto FFC freezes frames ($repeats)", repeats >= 3)
        run(sim, Commands.setProp(PropKind.SHUTTER, 0, 0))
        assertEquals(0, prop(sim, PropKind.SHUTTER, 0))
        repeat(5) { frame(sim) } // let a started FFC finish
        repeats = 0
        repeat(40) { val f = frame(sim); if (f.contentEquals(prev)) repeats++; prev = f }
        assertEquals(0, repeats)
    }

    @Test fun deviceInfoAnswersTheProtocolTable() {
        val sim = SimCamera()
        assertEquals(listOf(1, 0, 0x21, 0, 3, 2, 2, 0), info(sim, 0).map { it.toInt() })
        assertEquals("01/02/23", text(info(sim, 1)))
        assertEquals("EXAMPLE", text(info(sim, 2)))
        assertEquals(26, info(sim, 3).size)
        assertEquals("SENSOR1", text(info(sim, 3).copyOf(7)))
        assertEquals(listOf(3, 2, 0, 0), info(sim, 4).map { it.toInt() })
        assertEquals("Example_V1.00", text(info(sim, 5)))
        assertEquals("ExampleProject_000000001", text(info(sim, 6)))
        assertEquals("123456789012", text(info(sim, 7)))
    }

    @Test fun propReadsAnswerTheProtocolTable() {
        val sim = SimCamera()
        assertEquals(listOf(32, 298, 300, 128, 128, 1), (0..5).map { prop(sim, PropKind.TPD, it) })
        assertEquals(listOf(1, 5, 90, 360, 5, 0, 4, 100, 50, 4, 4, 3, 4), (0..12).map { prop(sim, PropKind.SHUTTER, it) })
        assertEquals(listOf(2, 2, 2, 128, 128, 2, 12, 96, 1, 0), (0..9).map { prop(sim, PropKind.IMAGE, it) })
        run(sim, Commands.setProp(PropKind.TPD, 3, 100))
        assertEquals(100, prop(sim, PropKind.TPD, 3))
        run(sim, Commands.setProp(PropKind.IMAGE, 9, 2))
        assertEquals(2, prop(sim, PropKind.IMAGE, 9))
    }

    @Test fun unsupportedIdAnswersStatus0x0A() {
        val sim = SimCamera()
        try {
            run(sim, Commands.getProp(PropKind.IMAGE, 10))
            fail("expected 0x0A")
        } catch (e: CommandError) {
            assertEquals(0x0A, e.status)
        }
        assertEquals("the next command clears it", 128, prop(sim, PropKind.IMAGE, 3))
    }

    @Test fun curVtempFallsWithTheStream() {
        val sim = SimCamera()
        fun vtemp() = decodeProp(checkNotNull(run(sim, Commands.curVtemp())))
        assertEquals(9184, vtemp())
        streaming(sim)
        assertEquals(9278, vtemp())
        repeat(300) { frame(sim) }
        assertEquals(9275, vtemp())
    }
}
