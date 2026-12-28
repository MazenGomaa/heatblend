package io.github.mazengomaa.heatblend.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class VendorCommandTest {
    private fun hex(b: ByteArray) = b.joinToString(" ") { "%02x".format(it.toInt() and 0xFF) }

    @Test
    fun framingMatchesDeviceLog() {
        val rows = checkNotNull(javaClass.getResourceAsStream("/cmd_log/commands.jsonl")).bufferedReader().readLines()
        val outs = rows.filter { it.isNotBlank() }.map { JSONObject(it) }.filter { it.optString("op") == "out" }
            .map { it.getString("wIndex").removePrefix("0x").toInt(16) to it.getString("data").lowercase() }.toSet()
        val cmds = listOf(
            Commands.deviceInfo(0), Commands.getProp(PropKind.TPD, 5), Commands.setProp(PropKind.TPD, 5, 0),
            Commands.setProp(PropKind.TPD, 3, 64), Commands.setProp(PropKind.SHUTTER, 2, 30),
            Commands.setProp(PropKind.IMAGE, 9, 3), Commands.manualFfc(),
        )
        for (c in cmds) for (s in c.steps) if (s is Step.Out) {
            assertTrue("${c.name}: %04X ${hex(s.data)}".format(s.wIndex), (s.wIndex to hex(s.data)) in outs)
        }
    }

    @Test
    fun unapprovedWritesRefused() {
        for ((kind, id, v) in listOf(Triple(PropKind.TPD, 5, 2), Triple(PropKind.TPD, 2, 300))) {
            try {
                Commands.setProp(kind, id, v)
                fail("setProp($kind,$id,$v) should be refused")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    /** Every write the app can build. Change it only for a command known to be safe. */
    @Test
    fun writesAreExactlyTheApprovedOnes() {
        val approved = mapOf(
            (PropKind.TPD to 0) to 0..25600, // distance
            (PropKind.TPD to 1) to 230..500, // ambient
            (PropKind.TPD to 3) to 1..128, // emissivity
            (PropKind.TPD to 5) to 0..1, // gain
            (PropKind.SHUTTER to 0) to 0..1, // auto shutter
            (PropKind.SHUTTER to 1) to 0..655,
            (PropKind.SHUTTER to 2) to 0..655,
            (PropKind.SHUTTER to 6) to 0..655,
            (PropKind.IMAGE to 2) to 0..4, // detail
            (PropKind.IMAGE to 9) to 0..3, // mirror
        )
        assertEquals(approved, APP_WRITES)
        val headers = approved.flatMap { (k, r) -> listOf(r.first, r.last).map { Commands.setProp(k.first, k.second, it) } }
            .plus(Commands.manualFfc()).map { c -> hex((c.steps.first() as Step.Out).data) }
        assertEquals(
            listOf(
                "14 c5 00 00 00 00 00 00", "14 c5 00 00 00 00 64 00",
                "14 c5 00 01 00 00 00 e6", "14 c5 00 01 00 00 01 f4",
                "14 c5 00 03 00 00 00 01", "14 c5 00 03 00 00 00 80",
                "14 c5 00 05 00 00 00 00", "14 c5 00 05 00 00 00 01",
                "14 c2 00 00 00 00 00 00", "14 c2 00 00 00 00 00 01",
                "14 c2 00 01 00 00 00 00", "14 c2 00 01 00 00 02 8f",
                "14 c2 00 02 00 00 00 00", "14 c2 00 02 00 00 02 8f",
                "14 c2 00 06 00 00 00 00", "14 c2 00 06 00 00 02 8f",
                "14 c3 00 02 00 00 00 00", "14 c3 00 02 00 00 00 04",
                "14 c3 00 09 00 00 00 00", "14 c3 00 09 00 00 00 03",
                "0d c1 00 00 00 00 00 00",
            ),
            headers,
        )
        for ((k, r) in approved) for (v in listOf(r.first - 1, r.last + 1)) {
            assertTrue("$k=$v", runCatching { Commands.setProp(k.first, k.second, v) }.isFailure)
        }
    }

    /** A new builder must be added to the test above; nothing outside [Commands] can make a command. */
    @Test
    fun onlyTheKnownBuildersMakeCommands() {
        val builders = Commands::class.java.declaredMethods.filter { it.returnType == VendorCommand::class.java }.map { it.name }.toSet()
        assertEquals(setOf("deviceInfo", "getProp", "setProp", "curVtemp", "manualFfc"), builders)
        val open = VendorCommand::class.java.declaredConstructors
            .filter { !it.isSynthetic && !java.lang.reflect.Modifier.isPrivate(it.modifiers) }
        assertTrue(open.toString(), open.isEmpty())
    }

    @Test
    fun gainWriteIsFlagged() {
        assertTrue(Commands.setProp(PropKind.TPD, 5, 0).isGainWrite)
        assertFalse(Commands.setProp(PropKind.TPD, 3, 64).isGainWrite)
        assertFalse(Commands.getProp(PropKind.TPD, 5).isGainWrite)
    }

    @Test
    fun encodings() {
        assertEquals(128, emissivityToEms(1.0))
        assertEquals(64, emissivityToEms(0.5))
        assertEquals(122, emissivityToEms(0.95))
        assertEquals(32, distanceToRaw(0.25))
        assertEquals(300, ambientToTu(26.85))
    }

    @Test
    fun sentEmissivityQuantises() {
        assertEquals(0.953125, sentEmissivity(0.95), 0.0)
        assertEquals(1 / 128.0, sentEmissivity(0.001), 0.0)
    }

    @Test
    fun wIndexProbe() {
        val header = byteArrayOf(5, 0x84.toByte(), 0, 0, 0, 0, 0, 8)
        assertFalse(wIndexProbeOk(header, header.copyOf()))
        assertTrue(wIndexProbeOk(header, byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)))
    }

    @Test
    fun decodePropIsBigEndian() {
        assertEquals(90, decodeProp(byteArrayOf(0, 0x5A)))
        assertEquals(0x1234, decodeProp(byteArrayOf(0x12, 0x34)))
    }
}
