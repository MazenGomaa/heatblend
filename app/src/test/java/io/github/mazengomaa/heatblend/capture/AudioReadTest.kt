package io.github.mazengomaa.heatblend.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A negative AudioRecord.read is an error that ends the sound, not "0 bytes" to queue forever. */
class AudioReadTest {
    @Test fun aReadCountPassesThrough() {
        assertEquals(0, checkedAudioRead(0))
        assertEquals(4096, checkedAudioRead(4096))
    }

    @Test fun aNegativeReadIsAnError() {
        val e = runCatching { checkedAudioRead(-3) }.exceptionOrNull()
        assertTrue(e is IllegalStateException)
        assertEquals("microphone read error -3", e!!.message)
    }
}
