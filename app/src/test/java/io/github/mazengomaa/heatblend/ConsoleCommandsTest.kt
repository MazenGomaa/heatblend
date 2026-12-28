package io.github.mazengomaa.heatblend

import org.junit.Assert.assertTrue
import org.junit.Test

class ConsoleCommandsTest {
    /** L-M12: a gain write from the console went round the connection: wrong calibration and range label in Live. */
    @Test
    fun theConsoleHasNoGainSwitch() {
        assertTrue(COMMAND_ITEMS.flatMap { it.build() }.none { it.isGainWrite })
    }
}
