package io.github.mazengomaa.heatblend.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeUsbParseTest {
    @Test
    fun parsesOpenSuccess() {
        val r = parseOpenResult("""{"ok":true,"kernelDriverWasActive":[1,0],"claimed":[true,true]}""")
        assertTrue(r.ok)
        assertNull(r.error)
        assertEquals(listOf(1, 0), r.kernelDriverWasActive)
        assertEquals(listOf(true, true), r.claimed)
    }

    @Test
    fun parsesOpenError() {
        val r = parseOpenResult("""{"ok":false,"error":"claim_interface(1): LIBUSB_ERROR_BUSY (-6)"}""")
        assertFalse(r.ok)
        assertEquals("claim_interface(1): LIBUSB_ERROR_BUSY (-6)", r.error)
    }

    @Test
    fun parsesStart() {
        val r = parseStartResult("""{"ok":true,"alt":4,"packetBytes":1536,"maxFrame":196608}""")
        assertTrue(r.ok)
        assertEquals(4, r.alt)
        assertEquals(1536, r.packetBytes)
    }

    @Test
    fun garbageBecomesError() {
        val r = parseOpenResult("not json")
        assertFalse(r.ok)
        assertTrue(r.error!!.isNotEmpty())
    }
}
