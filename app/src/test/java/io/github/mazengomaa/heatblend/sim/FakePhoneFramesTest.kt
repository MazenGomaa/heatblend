package io.github.mazengomaa.heatblend.sim

import io.github.mazengomaa.heatblend.blend.BlendGeometry
import io.github.mazengomaa.heatblend.core.Orientation
import io.github.mazengomaa.heatblend.core.displayHeight
import io.github.mazengomaa.heatblend.core.displayWidth
import io.github.mazengomaa.heatblend.core.toDisplay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FakePhoneFramesTest {
    /** 20 °C room with a 50 °C square around sensor pixel (60, 50). */
    private val scene = SimCamera.Scene { x, y -> (if (x in 50..70 && y in 40..60) 50.0 else 20.0) to 0.95 }

    private fun greyAtThermalPoint(fake: FakePhoneFrames, slot: Int, sx: Int, sy: Int): Int {
        val o = Orientation.DEFAULT
        val d = IntArray(2); o.toDisplay(sx, sy, d)
        val p = DoubleArray(2)
        BlendGeometry.mapPoint(fake.truth, (d[0] + 0.5) / o.displayWidth(), (d[1] + 0.5) / o.displayHeight(), p)
        // upright display (portrait, 240 x 320) back to the 320 x 240 sensor picture: one clockwise turn undone
        val dispX = (p[0] * fake.height).toInt(); val dispY = (p[1] * fake.width).toInt()
        val photoX = dispY; val photoY = fake.height - 1 - dispX
        return fake.frames.pixels(slot)[photoY * fake.width + photoX] and 0xFF
    }

    @Test fun theHotSquareLandsWhereTheAlignmentSays() {
        val fake = FakePhoneFrames(scale = 0.8, dx = 0.05, dy = -0.03)
        val slot = fake.shoot(scene, thermalArrivalNs = 1_000_000_000L)
        assertEquals(fake.grey(50.0), greyAtThermalPoint(fake, slot, 60, 50))
        assertEquals(fake.grey(20.0), greyAtThermalPoint(fake, slot, 150, 150))
    }

    @Test fun photoIsStampedTheLatencyBeforeTheThermalFrame() {
        val fake = FakePhoneFrames(latencyNs = 90_000_000L)
        val slot = fake.shoot(scene, thermalArrivalNs = 1_000_000_000L)
        assertEquals(910_000_000L, fake.frames.timeNs(slot))
        assertEquals(320, fake.frames.width(slot)); assertEquals(240, fake.frames.height(slot))
    }

    @Test fun startPublishesInfoStopForgetsFrames() {
        val fake = FakePhoneFrames()
        fake.start()
        assertTrue(fake.running); assertEquals(90, fake.info.value!!.sensorOrientation)
        fake.shoot(scene, 0)
        fake.stop()
        assertEquals(-1, fake.frames.acquireNearest(0))
    }
}
