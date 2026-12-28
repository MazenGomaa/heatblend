package io.github.mazengomaa.heatblend.live

import io.github.mazengomaa.heatblend.core.LogSource
import io.github.mazengomaa.heatblend.core.TempLog
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.log.AppLog
import java.io.File
import java.nio.file.Files
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** M2: the temperature log survives a process death. A second [TempLogFile] on the same folder is the next process. */
class TempLogFileTest {
    private val dir = Files.createTempDirectory("templog").toFile()
    private val events = ArrayList<String>()
    private val appLog = object : AppLog { override fun event(name: String, fields: Map<String, Any?>) { synchronized(events) { events += "$name $fields" } } }
    private val sources = listOf(LogSource("hot", "Hottest"), LogSource("delta", "S1-S2", difference = true, pair = 1 to 2))
    private val file = File(dir, "templog.txt")

    @After fun tearDown() { dir.deleteRecursively() }

    private fun store(segment: Int? = null) = TempLogFile(dir, appLog, segment)
    private fun newLog() = TempLog(sources, 1000, startWallMs = 1_794_312_000_000L, startMs = 10_000, meta = "A")
    private fun TempLog.csvC() = csv(TempUnit.C, listOf(meta), TimeZone.getTimeZone("UTC"))
    private fun TempLog.samples(from: Int, n: Int) {
        for (k in from until from + n) offer(10_000L + k * 1000, doubleArrayOf(20.0 + k, 0.1 * k))
    }

    @Test fun aKilledAppsLogComesBackWhole() {
        val st = store()
        val lg = newLog()
        st.start(lg)
        lg.samples(0, 3)
        lg.gap(13_100, "Freeze")
        lg.offer(20_000, doubleArrayOf(Double.POSITIVE_INFINITY, Double.NaN), meta = "B")
        lg.offer(21_000, doubleArrayOf(60.2, 1.0), booleanArrayOf(true, false), meta = "B")
        st.dieForTest()
        val back = store().load().get()!!
        assertEquals(lg.csvC(), back.csvC())
        assertEquals(lg.taken, back.taken)
        assertEquals(sources, back.sources)
        assertTrue(back.gapBefore(3))
        assertNotNull("still there after a second crash", store().load().get())
    }

    @Test fun aCutLastLineIsDropped() {
        val st = store()
        val lg = newLog()
        st.start(lg)
        lg.samples(0, 5)
        st.dieForTest()
        file.writeText(file.readText().dropLast(3)) // the fifth sample lost its end and its newline
        assertEquals(4, store().load().get()!!.taken)
        file.writeText("{\"v\":1,\"wa") // killed while the header was written
        assertNull(store().load().get())
    }

    @Test fun aSavedLogDoesNotComeBackUnlessItGrew() {
        val st = store()
        val lg = newLog()
        st.start(lg)
        lg.samples(0, 5)
        st.saved(lg, 5)
        lg.samples(5, 1)
        st.dieForTest()
        assertEquals(6, store().load().get()!!.taken)
        file.appendText("c\t6\n")
        assertNull(store().load().get())
        assertFalse(file.exists())
    }

    @Test fun savingARestoredLogDeletesItsFile() {
        val st = store()
        val lg = newLog()
        st.start(lg)
        lg.samples(0, 2)
        st.dieForTest()
        val next = store()
        val back = next.load().get()!!
        next.saved(back, back.taken)
        assertNull(next.load().get())
        assertFalse(file.exists())
    }

    @Test fun clearDeletesTheFileAndEndsTheWriting() {
        val st = store()
        val lg = newLog()
        st.start(lg)
        lg.samples(0, 2)
        st.clear()
        lg.samples(2, 2)
        assertNull(st.load().get())
        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test fun aNewLogReplacesTheOldOne() {
        val st = store()
        val old = newLog()
        st.start(old)
        old.samples(0, 5)
        val lg = newLog()
        st.start(lg)
        old.samples(5, 5) // a late frame of the old log
        lg.samples(0, 2)
        st.dieForTest()
        assertEquals(2, store().load().get()!!.taken)
    }

    @Test fun twoSegmentsAtMostAndTheLastSpanIsWhole() {
        val st = store(segment = 10)
        val lg = newLog()
        st.start(lg)
        lg.samples(0, 35)
        st.saved(lg, 34)
        st.dieForTest()
        val back = store().load().get()!!
        assertEquals(15, back.taken) // the full file before (20 to 29) and the current one (30 to 34)
        assertEquals(20_000L, back.elapsedMs(0))
        file.appendText("c\t35\n")
        assertNull(store().load().get())
    }

    @Test fun aWriteErrorIsLoggedOnceAndTheLogGoesOn() {
        dir.deleteRecursively()
        dir.writeText("a file where the folder should be")
        val st = store()
        val lg = newLog()
        st.start(lg)
        lg.samples(0, 5)
        assertNull(st.load().get())
        assertEquals(5, lg.taken)
        assertEquals(1, events.size)
    }
}
