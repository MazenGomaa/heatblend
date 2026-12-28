package io.github.mazengomaa.heatblend.log

import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class FileAppLogTest {
    private lateinit var dir: File
    private var previousHandler: Thread.UncaughtExceptionHandler? = null

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("applog").toFile()
        previousHandler = Thread.getDefaultUncaughtExceptionHandler()
    }

    @After
    fun tearDown() {
        Thread.setDefaultUncaughtExceptionHandler(previousHandler)
        dir.deleteRecursively()
    }

    private fun lines(f: File) = f.readLines().filter { it.isNotBlank() }

    @Test
    fun writesJsonLines() {
        val log = FileAppLog(dir, clock = { 1234L })
        log.event("one", mapOf("a" to 1, "b" to "x"))
        log.event("two")
        log.close()
        val ls = lines(File(dir, "heatblend.log"))
        assertEquals(2, ls.size)
        val first = JSONObject(ls[0])
        assertEquals("one", first.getString("ev"))
        assertEquals(1234L, first.getLong("t"))
        assertEquals(1, first.getInt("a"))
        assertEquals("two", JSONObject(ls[1]).getString("ev"))
    }

    @Test
    fun headerIsFirstLine() {
        val log = FileAppLog(dir, clock = { 1L }, header = mapOf("app" to "0.1-a0", "device" to "phone-model"))
        log.event("x")
        log.close()
        val ls = lines(File(dir, "heatblend.log"))
        assertEquals("session", JSONObject(ls[0]).getString("ev"))
        assertEquals("phone-model", JSONObject(ls[0]).getString("device"))
        assertEquals(2, ls.size)
    }

    @Test
    fun rotatesAtCap() {
        val cap = 10_000L
        val log = FileAppLog(dir, capBytes = cap, clock = { 1L })
        val payload = "p".repeat(100)
        repeat(500) { log.event("e", mapOf("payload" to payload)) } // about 60 KB in total
        log.close()
        val current = File(dir, "heatblend.log")
        val old = File(dir, "heatblend.1.log")
        assertTrue(old.exists())
        assertTrue("current ${current.length()}", current.length() < cap + 400)
        assertEquals(setOf("heatblend.log", "heatblend.1.log"), dir.list()!!.toSet())
    }

    /** L-M7: the header outlives rotations, as the latest session line had it. */
    @Test
    fun everyFileStartsWithTheSessionLine() {
        val log = FileAppLog(dir, capBytes = 2_000, clock = { 1L }, header = mapOf("app" to "x"))
        log.event("session", mapOf("app" to "x", "relaunch" to 2))
        repeat(100) { log.event("e", mapOf("pad" to "z".repeat(50))) }
        log.close()
        for (f in listOf("heatblend.1.log", "heatblend.log")) {
            val o = JSONObject(lines(File(dir, f)).first())
            assertEquals("session", o.getString("ev"))
            assertEquals(2, o.getInt("relaunch"))
            assertTrue(o.getBoolean("rotated"))
        }
    }

    @Test
    fun concurrentWritesStayWhole() {
        val log = FileAppLog(dir, clock = { 1L })
        val threads = List(4) { t -> Thread { repeat(500) { i -> log.event("c", mapOf("t" to t, "i" to i)) } } }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        log.close()
        val ls = lines(File(dir, "heatblend.log"))
        assertEquals(2000, ls.size)
        ls.forEach { assertEquals("c", JSONObject(it).getString("ev")) }
    }

    @Test
    fun nonFiniteNumbersDoNotBreakALine() {
        val log = FileAppLog(dir, clock = { 1L })
        log.event("n", mapOf("fps" to Double.NaN, "inf" to Double.POSITIVE_INFINITY, "none" to null))
        log.close()
        val o = JSONObject(lines(File(dir, "heatblend.log")).single())
        assertTrue(o.isNull("fps"))
        assertTrue(o.isNull("inf"))
    }

    @Test
    fun crashHandlerWritesStackThenChains() {
        var chained = false
        Thread.setDefaultUncaughtExceptionHandler { _, _ -> chained = true }
        val log = FileAppLog(dir, clock = { 1L })
        log.installCrashHandler()
        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), RuntimeException("boom"))
        assertTrue(chained)
        // written synchronously: readable before close()
        val text = File(dir, "heatblend.log").readText()
        assertTrue(text.contains("\"crash\""))
        assertTrue(text.contains("boom"))
        log.close()
    }

    @Test
    fun copyToConcatenatesOldThenCurrent() {
        val log = FileAppLog(dir, capBytes = 2_000, clock = { 1L })
        repeat(100) { i -> log.event("e", mapOf("i" to i, "pad" to "z".repeat(50))) }
        val out = java.io.ByteArrayOutputStream()
        log.copyTo(out)
        log.close()
        val ls = out.toString().lines().filter { it.isNotBlank() }
        assertFalse(ls.isEmpty())
        val idx = ls.map { JSONObject(it).getInt("i") }
        assertEquals(idx.sorted(), idx) // chronological: old file first
        assertEquals(99, idx.last())
    }

    @Test
    fun nestedStructuresBecomeJson() {
        val log = FileAppLog(dir, clock = { 1L })
        log.event("cams", mapOf("cameras" to listOf(mapOf("id" to "0", "fov" to listOf(74.6, 120.0)), mapOf("id" to "1"))))
        log.close()
        val o = JSONObject(lines(File(dir, "heatblend.log")).single())
        val cams = o.getJSONArray("cameras")
        assertEquals(2, cams.length())
        assertEquals("0", cams.getJSONObject(0).getString("id"))
        assertEquals(120.0, cams.getJSONObject(0).getJSONArray("fov").getDouble(1), 0.0)
    }

    @Test
    fun copyToDoesNotBlockWriters() {
        val log = FileAppLog(dir, clock = { 1L })
        repeat(50) { log.event("e", mapOf("i" to it)) }
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val slow = object : java.io.OutputStream() {
            override fun write(b: Int) { entered.countDown(); release.await() }
            override fun write(b: ByteArray, off: Int, len: Int) { entered.countDown(); release.await() }
        }
        val copier = Thread { log.copyTo(slow) }
        copier.start()
        assertTrue(entered.await(2, java.util.concurrent.TimeUnit.SECONDS))
        val done = java.util.concurrent.CountDownLatch(1)
        Thread { log.event("while_copying"); done.countDown() }.start()
        val finished = done.await(1, java.util.concurrent.TimeUnit.SECONDS)
        release.countDown()
        copier.join()
        log.close()
        assertTrue("a slow export must not block log.event", finished)
    }
}
