package io.github.mazengomaa.heatblend.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Device info screen's decoding: device_info answers (row 0 reads) and the rows it shows. */
class DeviceInfoTest {
    private fun text(s: String, n: Int) = ByteArray(n).also { s.toByteArray().copyInto(it) }
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test
    fun textEntriesStopAtTheFirstNul() {
        assertEquals("01/02/23", decodeInfo(1, text("01/02/23", 8)))
        assertEquals("EXAMPLE", decodeInfo(2, text("EXAMPLE", 8)))
        assertEquals("Example_V1.00", decodeInfo(5, text("Example_V1.00", 50)))
        assertEquals("123456789012", decodeInfo(7, text("123456789012", 16)))
    }

    @Test
    fun projectInfoIsTextToo() {
        assertEquals("ExampleProject_000000001", decodeInfo(6, text("ExampleProject_000000001", 48)))
    }

    @Test
    fun sensorIdShowsItsBinaryTailAsHex() {
        val d = text("SENSOR1", 26).also { bytes(0xCB, 0x00, 0x04, 0x01, 0xC0, 0x00, 0x00, 0x01).copyInto(it, 18) }
        assertEquals("SENSOR1 + cb 00 04 01 c0 00 00 01", decodeInfo(3, d))
    }

    @Test
    fun binaryEntriesAreHex() {
        assertEquals("01 00 21 00 03 02 02 00", decodeInfo(0, bytes(0x01, 0x00, 0x21, 0x00, 0x03, 0x02, 0x02, 0x00)))
        assertEquals("03 02 00 00", decodeInfo(4, bytes(0x03, 0x02, 0x00, 0x00)))
    }

    @Test
    fun aTextEntryThatIsNotTextFallsBackToHex() {
        assertEquals("ff 41 00", decodeInfo(2, bytes(0xFF, 0x41, 0x00)))
        assertEquals("00 00", decodeInfo(5, bytes(0, 0)))
    }

    private val sample = DeviceInfo(
        info = listOf(
            bytes(0x01, 0x00, 0x21, 0x00, 0x03, 0x02, 0x02, 0x00), text("01/02/23", 8), text("EXAMPLE", 8), null,
            bytes(0x03, 0x02, 0x00, 0x00), text("Example_V1.00", 50), text("ExampleProject_000000001", 48),
            text("123456789012", 16),
        ),
        tpd = mapOf(TPD_GAIN to 1, TPD_EMS to 122, TPD_DISTANCE to 32, TPD_TU to 300),
        shutter = mapOf(0 to 1, 1 to 5, 2 to 90, 6 to null),
        vtemp = 9184,
    )

    private fun rows(d: DeviceInfo?) = deviceInfoSections(d, null, "0.5-a4").flatMap { it.rows }.toMap()

    @Test
    fun rowsShowDecodedValuesAndNoAnswer() {
        val r = rows(sample)
        assertEquals("EXAMPLE", r["Vendor"])
        assertEquals("Example_V1.00", r["Firmware"])
        assertEquals("01/02/23", r["Build date"])
        assertEquals("123456789012", r["Serial"])
        assertEquals("no answer", r["Sensor id"])
        assertEquals("1 = HIGH gain (Normal range)", r["Gain"])
        assertEquals("0.95 (122/128)", r["Emissivity"])
        assertEquals("0.25 m (32)", r["Distance"])
        assertEquals("26.85 °C (300 K)", r["Ambient"])
        assertEquals("On (1)", r["Auto shutter"])
        assertEquals("5 s", r["Min interval"])
        assertEquals("90 s", r["Max interval"])
        assertEquals("no answer", r["Id 6 interval"])
        assertEquals("9184 (raw count)", r["cur_vtemp"])
        assertEquals("0.5-a4", r["App version"])
    }

    @Test
    fun lowGainAndAutoShutterOff() {
        val r = rows(DeviceInfo(sample.info, sample.tpd + (TPD_GAIN to 0), mapOf(0 to 0), null))
        assertEquals("0 = LOW gain (High range)", r["Gain"])
        assertEquals("Off (0)", r["Auto shutter"])
        assertEquals("no answer", r["cur_vtemp"])
    }

    @Test
    fun withoutAReadOnlyTheStreamAndAppShow() {
        val s = deviceInfoSections(null, StreamStats().snapshot(), "0.5-a4")
        assertEquals(listOf("Camera", "Stream", "App"), s.map { it.title })
        assertTrue(s[0].rows.single().second.startsWith("Not read"))
        assertEquals("0.0 fps", s[1].rows.toMap()["Frame rate"])
    }

    @Test
    fun logFieldsCarryEveryValue() {
        val f = sample.logFields()
        assertEquals("EXAMPLE", f["info2"])
        assertEquals(null, f["info3"])
        assertEquals(1, f["gain"])
        assertEquals(300, f["tu"])
        assertEquals(90, f["shutter2"])
        assertEquals(9184, f["vtemp"])
    }
}
