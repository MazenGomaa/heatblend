package io.github.mazengomaa.heatblend.live

import io.github.mazengomaa.heatblend.core.LogSource
import io.github.mazengomaa.heatblend.core.TempLog
import io.github.mazengomaa.heatblend.core.TempLogSink
import io.github.mazengomaa.heatblend.log.AppLog
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import org.json.JSONArray
import org.json.JSONObject

/**
 * The temperature log on disk (app-private [dir]), so a crash or a killed app does not lose it: every sample and note is
 * appended as it is taken, and [load] gives a log that no saved CSV holds back after a restart.
 *
 * Text lines, tab-separated: a JSON header, `s <elapsed ms> <1 = gap before> <value>...` (">" before a lower bound),
 * `n <elapsed ms> <text>` and `c <samples>` (a saved CSV holds that many). Each line is one write, so only the last one
 * can be cut, and a line without its newline is dropped. After [segmentSamples] samples (by default the log's 24 h) the
 * file becomes the previous one and a new one starts, so at most two spans are kept.
 *
 * All file work runs in order on one thread of its own; nothing here blocks the caller except waiting for [load]'s
 * result. A write error ends the writing (logged once), never the log in memory.
 */
class TempLogFile(private val dir: File, private val log: AppLog, private val segmentSamples: Int? = null) {
    private val current = File(dir, "templog.txt")
    private val previous = File(dir, "templog.1.txt")
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "templog-file").apply { isDaemon = true } }
    private var writer: Writer? = null // io thread only
    private var loaded: TempLog? = null // io thread only: the log [load] gave back, still on disk

    /** Starts the file of [lg] (dropping the last one) and follows it from here on. */
    fun start(lg: TempLog) {
        val w = Writer(lg)
        io.execute {
            deleteFiles()
            writer = w
            w.guarded { w.open() }
        }
        lg.sink = w
    }

    /** A saved CSV holds the first [taken] samples of [lg]: without newer ones it does not come back. */
    fun saved(lg: TempLog, taken: Int) = io.execute {
        val w = writer
        if (w != null && w.lg === lg) w.write("c\t$taken") else if (loaded === lg) deleteFiles()
    }

    /** The log was dropped: so is its file. */
    fun clear() = io.execute { deleteFiles() }

    /** Reads the log left by the last run, stopped; null when there is none or a CSV holds all of it (its file goes). */
    fun load(): Future<TempLog?> = io.submit(Callable {
        writer?.close()
        writer = null
        val lg = try { read() } catch (e: Exception) {
            log.event("templog_file", mapOf("ok" to false, "op" to "read", "error" to e.toString()))
            null
        }
        if (lg == null) deleteFiles()
        loaded = lg
        lg
    })

    /** Tests only: the process dies here. What was queued is written, the handle goes (Windows deletes no open file). */
    internal fun dieForTest() {
        io.submit { writer?.close() }.get()
    }

    private fun deleteFiles() {
        writer?.close()
        writer = null
        loaded = null
        current.delete()
        previous.delete()
    }

    private inner class Writer(val lg: TempLog) : TempLogSink {
        private val cap = segmentSamples ?: (TempLog.MAX_SPAN_MS / lg.intervalMs).toInt()
        private var out: FileOutputStream? = null
        private var inFile = 0
        private var written = 0

        fun open() {
            dir.mkdirs()
            out = FileOutputStream(current, false)
            inFile = 0
            write(header(lg, written))
        }

        fun close() {
            runCatching { out?.close() }
            out = null
        }

        fun write(line: String) = guarded { out?.write((line + "\n").toByteArray(Charsets.UTF_8)) }

        fun guarded(f: () -> Unit) {
            try { f() } catch (e: Exception) {
                close()
                log.event("templog_file", mapOf("ok" to false, "op" to "write", "error" to e.toString()))
            }
        }

        /** Runs [f] on the file thread unless another log has the file by then, or writing has failed. */
        private fun post(f: () -> Unit) = io.execute { if (writer === this && out != null) f() }

        override fun sample(elapsedMs: Long, gapBefore: Boolean, values: FloatArray, lowerBound: BooleanArray) = post {
            if (inFile >= cap) guarded {
                out?.close()
                previous.delete()
                check(current.renameTo(previous)) { "could not rename ${current.name}" }
                open()
            }
            val sb = StringBuilder("s\t").append(elapsedMs).append(if (gapBefore) "\t1" else "\t0")
            for (i in values.indices) {
                sb.append('\t')
                if (lowerBound[i]) sb.append('>')
                sb.append(values[i])
            }
            write(sb.toString())
            inFile++
            written++
        }

        override fun note(elapsedMs: Long, text: String) = post { write("n\t$elapsedMs\t${text.replace('\n', ' ')}") }
    }

    private fun header(lg: TempLog, base: Int): String = JSONObject()
        .put("v", 1).put("wall", lg.startWallMs).put("interval", lg.intervalMs).put("meta", lg.meta).put("base", base)
        .put("sources", JSONArray().also { a ->
            for (s in lg.sources) a.put(
                JSONObject().put("key", s.key).put("label", s.label).put("diff", s.difference)
                    .also { o -> s.pair?.let { o.put("a", it.first).put("b", it.second) } },
            )
        }).toString()

    private fun read(): TempLog? {
        var lg: TempLog? = null
        var count = 0 // samples since the log's start, also those of dropped files
        var saved = 0
        for (f in listOf(previous, current)) {
            if (!f.exists()) continue
            var first = true
            var usable = true
            forEachWholeLine(f) { line ->
                if (first) {
                    first = false
                    val o = try { JSONObject(line) } catch (_: Exception) { usable = false; return@forEachWholeLine }
                    if (lg == null) {
                        lg = fromHeader(o)
                        count = o.getInt("base")
                    }
                    return@forEachWholeLine
                }
                val l = lg
                if (!usable || l == null) return@forEachWholeLine
                try {
                    val p = line.split('\t')
                    when (p[0]) {
                        "s" -> {
                            val v = p.drop(3)
                            require(v.size == l.sources.size)
                            l.restore(
                                p[1].toLong(), p[2] == "1",
                                FloatArray(v.size) { v[it].removePrefix(">").toFloat() }, BooleanArray(v.size) { v[it].startsWith(">") },
                            )
                            count++
                        }
                        "n" -> l.note(p[1].toLong(), p[2])
                        "c" -> saved = p[1].toInt()
                    }
                } catch (_: IllegalArgumentException) { // a damaged line: the others still count
                } catch (_: IndexOutOfBoundsException) {
                }
            }
        }
        return lg?.takeIf { it.taken > 0 && count > saved }
    }

    private fun fromHeader(o: JSONObject): TempLog {
        val a = o.getJSONArray("sources")
        val sources = List(a.length()) { i ->
            val s = a.getJSONObject(i)
            LogSource(s.getString("key"), s.getString("label"), s.getBoolean("diff"), if (s.has("a")) s.getInt("a") to s.getInt("b") else null)
        }
        return TempLog(sources, o.getLong("interval"), o.getLong("wall"), startMs = 0, meta = o.getString("meta"))
    }

    /** Every line of [f] that ends in a newline. */
    private fun forEachWholeLine(f: File, action: (String) -> Unit) {
        val whole = java.io.RandomAccessFile(f, "r").use { r ->
            if (r.length() == 0L) return
            r.seek(r.length() - 1)
            r.read() == '\n'.code
        }
        var held: String? = null
        f.useLines { lines -> for (l in lines) { held?.let(action); held = l } }
        if (whole) held?.let(action)
    }
}
