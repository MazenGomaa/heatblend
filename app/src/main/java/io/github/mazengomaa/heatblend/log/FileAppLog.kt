package io.github.mazengomaa.heatblend.log

import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/**
 * JSONL log in [dir]: `heatblend.log` (current) and `heatblend.1.log` (previous, one rotation kept).
 * The new file after a rotation starts with the latest `session` line again (plus `rotated`), so the header outlives it.
 * Thread-safe. Buffered, flushed at least every second and on [close]. Logging never throws.
 */
class FileAppLog(
    private val dir: File,
    private val capBytes: Long = 5_000_000,
    private val clock: () -> Long = System::currentTimeMillis,
    header: Map<String, Any?> = emptyMap(),
) : AppLog, Closeable {
    private val current = File(dir, "heatblend.log")
    private val previous = File(dir, "heatblend.1.log")
    private val lock = Any()
    private var out: OutputStream
    private var size: Long
    private var session = header // guarded by lock: the fields of the latest "session" line
    private val flusher = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "applog-flush").apply { isDaemon = true } }

    init {
        dir.mkdirs()
        size = current.length()
        out = BufferedOutputStream(FileOutputStream(current, true))
        if (header.isNotEmpty()) event("session", header)
        flusher.scheduleWithFixedDelay({ flush() }, 1, 1, TimeUnit.SECONDS)
    }

    override fun event(name: String, fields: Map<String, Any?>) {
        try {
            val bytes = line(name, fields)
            synchronized(lock) {
                if (size > 0 && size + bytes.size > capBytes) rotate()
                if (name == "session") session = fields
                out.write(bytes)
                size += bytes.size
            }
        } catch (_: Exception) {
            // a failing log must never take the app down
        }
    }

    fun flush() {
        try {
            synchronized(lock) { out.flush() }
        } catch (_: Exception) {
        }
    }

    /**
     * Writes the previous file, then the current one, to [target]. Only a snapshot is taken under the lock (flush, open
     * both files, note their lengths); the copy itself runs outside it, so a slow target never blocks [event].
     */
    fun copyTo(target: OutputStream) {
        var prevIn: java.io.InputStream? = null
        var curIn: java.io.InputStream? = null
        var prevLen = 0L
        var curLen = 0L
        synchronized(lock) {
            out.flush()
            if (previous.exists()) {
                prevIn = previous.inputStream()
                prevLen = previous.length()
            }
            curIn = current.inputStream()
            curLen = current.length()
        }
        try {
            prevIn?.let { copyExactly(it, target, prevLen) }
            curIn?.let { copyExactly(it, target, curLen) }
        } finally {
            prevIn?.close()
            curIn?.close()
        }
    }

    private fun copyExactly(src: java.io.InputStream, dst: OutputStream, length: Long) {
        val buf = ByteArray(16 * 1024)
        var left = length
        while (left > 0) {
            val n = src.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) break
            dst.write(buf, 0, n)
            left -= n
        }
    }

    /** Records uncaught exceptions (stack included) synchronously, then hands them to the previous handler. */
    fun installCrashHandler() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                event("crash", mapOf("thread" to t.name, "stack" to sw.toString()))
                flush()
            } catch (_: Throwable) {
            }
            prev?.uncaughtException(t, e)
        }
    }

    override fun close() {
        flusher.shutdown()
        synchronized(lock) {
            try {
                out.flush()
                out.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun line(name: String, fields: Map<String, Any?>): ByteArray {
        val o = JSONObject()
        o.put("t", clock())
        o.put("ev", name)
        for ((k, v) in fields) o.put(k, jsonValue(v))
        return (o.toString() + "\n").toByteArray(Charsets.UTF_8)
    }

    private fun rotate() {
        out.flush()
        out.close()
        previous.delete()
        current.renameTo(previous)
        out = BufferedOutputStream(FileOutputStream(current, false))
        size = 0
        if (session.isEmpty()) return
        val head = line("session", session + ("rotated" to true))
        out.write(head)
        size += head.size
    }

    private fun jsonValue(v: Any?): Any = when (v) {
        null -> JSONObject.NULL
        is Double -> if (v.isFinite()) v else JSONObject.NULL
        is Float -> if (v.isFinite()) v else JSONObject.NULL
        is Number, is Boolean, is String -> v
        is Map<*, *> -> JSONObject().also { o -> v.forEach { (k, x) -> o.put(k.toString(), jsonValue(x)) } }
        is Collection<*> -> org.json.JSONArray().also { a -> v.forEach { a.put(jsonValue(it)) } }
        is FloatArray -> org.json.JSONArray().also { a -> v.forEach { a.put(jsonValue(it)) } }
        else -> v.toString()
    }
}
