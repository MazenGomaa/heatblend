package io.github.mazengomaa.heatblend.core

import io.github.mazengomaa.heatblend.usb.UsbIoException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CommandExecutorTest {
    private fun clock(stepMs: Long = 1): () -> Long {
        var t = 0L
        return { t += stepMs; t }
    }

    @Test
    fun getPropWithStaleError() {
        val t = FakeTransport(statuses = listOf(0x0A, 0x01, 0x00), result = byteArrayOf(0, 0x5A))
        val r = execute(t, Commands.getProp(PropKind.SHUTTER, 2), clock())
        assertEquals(90, decodeProp(checkNotNull(r.data)))
        assertEquals("in 0200", t.log[0])
        assertEquals("out 9D00", t.log[1])
    }

    @Test
    fun deviceErrorThrows() {
        val t = FakeTransport(statuses = listOf(0x00, 0x01, 0x0E))
        try {
            execute(t, Commands.manualFfc(), clock())
            fail("expected CommandError")
        } catch (e: CommandError) {
            assertEquals(0x0E, e.status)
        }
    }

    /** U9: a control reply may come back shorter than asked, also empty. */
    @Test
    fun shortReplyIsAnIoError() {
        for ((statusBytes, resultBytes) in listOf(0 to 2, 1 to 0, 1 to 1)) {
            val t = object : ControlTransport {
                override fun controlOut(wIndex: Int, data: ByteArray) = Unit
                override fun controlIn(wIndex: Int, n: Int) = ByteArray(if (wIndex == WIN_STATUS) statusBytes else resultBytes)
            }
            try {
                execute(t, Commands.curVtemp(), clock())
                fail("expected UsbIoException for $statusBytes status and $resultBytes result bytes")
            } catch (e: UsbIoException) {
                assertTrue(e.message, e.message!!.contains("short"))
            }
        }
    }

    @Test
    fun busyTimeout() {
        val t = FakeTransport(statuses = listOf(0x01))
        try {
            execute(t, Commands.manualFfc(), clock(stepMs = 100), busyTimeoutMs = 5_000)
            fail("expected CommandTimeout")
        } catch (_: CommandTimeout) {
        }
    }

    @Test
    fun busyMillisCountsOnlyPostPolls() {
        val t = FakeTransport(statuses = listOf(0x00, 0x01, 0x01, 0x00))
        val r = execute(t, Commands.manualFfc(), clock(stepMs = 10))
        assertTrue("busyMillis=${r.busyMillis}", r.busyMillis in 1..200)
        assertNull(r.data)
    }
}
