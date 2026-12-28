package io.github.mazengomaa.heatblend.core

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.ceil

/**
 * One logged series. [key] says what it follows: "hot", "cold", "centre", "tool:<id>" (the tool's main value) or
 * "delta" (the Δ row, of the tools [pair]). [label] is its column name. A [difference] (the Δ row) converts to F without
 * the +32.
 */
data class LogSource(val key: String, val label: String, val difference: Boolean = false, val pair: Pair<Int, Int>? = null)

/**
 * A series' lowest, highest and latest value in shown C (+Inf = over range, NaN = none yet). A bound flag: the true value
 * is at least this one. The highest is one as soon as any sample is (that sample may have been higher).
 */
data class LogStats(
    val min: Double, val max: Double, val last: Double,
    val minBound: Boolean = false, val maxBound: Boolean = false, val lastBound: Boolean = false,
)

/** Follows a [TempLog] as it grows ([io.github.mazengomaa.heatblend.live.TempLogFile]). Called under the log's lock: must not block. */
interface TempLogSink {
    /** The arrays are the sink's own. */
    fun sample(elapsedMs: Long, gapBefore: Boolean, values: FloatArray, lowerBound: BooleanArray)
    fun note(elapsedMs: Long, text: String)
}

/**
 * What the Log tab draws: [xs] in seconds since the start, one [ys] row per source (shown C), NaN in both where the
 * line breaks (a gap, no value, or an over-range sample among those averaged into the point); [stats] per source over every sample kept; [samples] kept.
 */
class TempLogView(
    val sources: List<LogSource>, val xs: FloatArray, val ys: Array<FloatArray>, val stats: List<LogStats>,
    val samples: Int, val elapsedMs: Long,
)

/**
 * Temperature log: every [intervalMs] the first [offer] at or after the due time becomes a sample of each
 * source's value (shown C, calibrated; +Inf over range, NaN no value). Keeps the last [capacityMs] (24 h) in a ring.
 * [startMs] is the clock [offer] uses (elapsedRealtime), [startWallMs] the wall clock at that moment (for time_iso).
 * A [gap] (disconnect, Freeze) breaks the line and is written into the CSV; the next offer is taken at once, unless its
 * frame is from before the gap. [meta] is the settings line at the start (emissivity, calibration, range); an offer with
 * another one adds it as a note, so every sample's settings are the last ones written above it.
 * Thread-safe: the render thread offers, the UI views and the IO thread writes the CSV.
 */
class TempLog(
    val sources: List<LogSource>,
    val intervalMs: Long,
    val startWallMs: Long,
    private val startMs: Long,
    capacityMs: Long = MAX_SPAN_MS,
    val meta: String = "",
) {
    private val cap = (capacityMs / intervalMs).toInt().coerceAtLeast(1)
    private var times = LongArray(minOf(cap, 64))
    private var gaps = BooleanArray(times.size)
    private var values = Array(sources.size) { FloatArray(times.size) }
    private var bounds = Array(sources.size) { BooleanArray(times.size) } // the value is a lower bound ("at least")
    private var head = 0 // index of the oldest sample
    private val notes = ArrayList<Pair<Long, String>>() // (elapsed ms, text), in time order
    private var nextDue = Long.MIN_VALUE
    private var pendingGap = false
    private var gapMs = Long.MIN_VALUE // the last gap's time: a frame from before it may still arrive
    private var lastMeta = meta

    /** Told of every sample and note from now on. */
    @get:Synchronized @set:Synchronized var sink: TempLogSink? = null

    /** Samples kept (at most the ring's capacity). */
    @get:Synchronized var size = 0
        private set

    /** Samples taken since the start, including those the ring dropped. */
    @get:Synchronized var taken = 0
        private set

    /** True if an [offer] at [nowMs] would take a sample (so the caller fills the values only then). */
    @Synchronized fun due(nowMs: Long): Boolean = nowMs >= nextDue && nowMs > gapMs

    /** A comment line for the CSV at [nowMs] ("High range (gain LOW)"). */
    @Synchronized
    fun note(nowMs: Long, text: String) {
        if (notes.size >= MAX_NOTES) return
        notes.add(nowMs - startMs to text)
        sink?.note(nowMs - startMs, text)
    }

    /**
     * Takes a sample from [v] (one value per source) if one is due at [nowMs]; true if it did. [lowerBound] (optional,
     * per source): the value is only a lower bound (a mean that includes saturated pixels), written as ">60.20".
     * [meta]: the settings line [v] was measured with (null = as before).
     */
    @Synchronized
    fun offer(nowMs: Long, v: DoubleArray, lowerBound: BooleanArray? = null, meta: String? = null): Boolean {
        if (!due(nowMs)) return false
        // The next one is due an interval after the previous due time; after a stall, an interval from now (no burst).
        nextDue = if (nextDue == Long.MIN_VALUE || nowMs - nextDue >= intervalMs) nowMs + intervalMs else nextDue + intervalMs
        if (meta != null && meta != lastMeta) {
            lastMeta = meta
            note(nowMs, meta)
        }
        val gapBefore = pendingGap && taken > 0
        pendingGap = false
        val values = FloatArray(sources.size) { v[it].toFloat() }
        val bound = BooleanArray(sources.size) { lowerBound?.get(it) == true }
        store(nowMs - startMs, gapBefore, values, bound)
        sink?.sample(nowMs - startMs, gapBefore, values, bound)
        return true
    }

    /** Puts back a sample read from the log's file, whatever its time. */
    @Synchronized
    internal fun restore(elapsedMs: Long, gapBefore: Boolean, v: FloatArray, lowerBound: BooleanArray) =
        store(elapsedMs, gapBefore, v, lowerBound)

    private fun store(elapsedMs: Long, gapBefore: Boolean, v: FloatArray, lowerBound: BooleanArray) {
        if (size == times.size && size < cap) grow()
        val i: Int
        if (size < cap) {
            i = (head + size) % times.size
            size++
        } else {
            i = head
            head = (head + 1) % times.size
        }
        times[i] = elapsedMs
        gaps[i] = gapBefore
        for (s in sources.indices) {
            values[s][i] = v[s]
            bounds[s][i] = lowerBound[s]
        }
        taken++
    }

    /** The camera stopped giving readings at [nowMs] ([reason], for the CSV): the line breaks before the next sample. */
    @Synchronized
    fun gap(nowMs: Long, reason: String) {
        gapMs = maxOf(gapMs, nowMs)
        if (pendingGap || taken == 0) return
        pendingGap = true
        nextDue = Long.MIN_VALUE
        note(nowMs, "gap: $reason")
    }

    @Synchronized fun elapsedMs(i: Int): Long = times[idx(i)]

    @Synchronized fun gapBefore(i: Int): Boolean = gaps[idx(i)]

    @Synchronized fun value(source: Int, i: Int): Double = values[source][idx(i)].toDouble()

    @Synchronized fun lowerBound(source: Int, i: Int): Boolean = bounds[source][idx(i)]

    private fun idx(i: Int) = (head + i) % times.size

    private fun grow() {
        val n = minOf(cap, times.size * 2)
        val t = LongArray(n)
        val g = BooleanArray(n)
        val v = Array(sources.size) { FloatArray(n) }
        val b = Array(sources.size) { BooleanArray(n) }
        for (k in 0 until size) {
            val j = idx(k)
            t[k] = times[j]
            g[k] = gaps[j]
            for (s in sources.indices) {
                v[s][k] = values[s][j]
                b[s][k] = bounds[s][j]
            }
        }
        times = t
        gaps = g
        values = v
        bounds = b
        head = 0
    }

    /**
     * The CSV in [unit]: "# " comment lines ([meta] lines, interval, unit, start), the header
     * `time_iso,elapsed_s,<label>...`, then one row per sample (2 decimals; over range as ">185", a lower bound as ">60.20";
     * no value empty) and a comment line at each gap. The samples are copied under the lock and formatted outside it,
     * so a long log never holds up [offer] / [due] on the render thread.
     */
    fun csv(unit: TempUnit, meta: List<String>, zone: TimeZone = TimeZone.getDefault()): String {
        val n: Int
        val t: LongArray
        val v: Array<FloatArray>
        val lb: Array<BooleanArray>
        val nt: List<Pair<Long, String>>
        synchronized(this) {
            n = size
            t = LongArray(n) { elapsedMs(it) }
            v = Array(sources.size) { s -> FloatArray(n) { values[s][idx(it)] } }
            lb = Array(sources.size) { s -> BooleanArray(n) { bounds[s][idx(it)] } }
            nt = ArrayList(notes)
        }
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US).apply { timeZone = zone }
        fun iso(elapsed: Long) = fmt.format(Date(startWallMs + elapsed))
        val sb = StringBuilder(64 + n * (32 + 8 * sources.size))
        sb.append("# HeatBlend temperature log\n")
        for (m in meta) sb.append("# ").append(m).append('\n')
        sb.append("# interval ").append(intervalText(intervalMs)).append(", unit ").append(unit.name)
            .append(", started ").append(iso(0)).append('\n')
        sb.append("time_iso,elapsed_s")
        for (s in sources) sb.append(',').append(s.label)
        sb.append('\n')
        val first = if (n > 0) t[0] else 0L
        var note = nt.indexOfFirst { it.first >= first }.let { if (it < 0) nt.size else it }
        fun noteLine(k: Int) = sb.append("# ").append(nt[k].second).append(" at ").append(iso(nt[k].first)).append('\n')
        for (i in 0 until n) {
            while (note < nt.size && nt[note].first <= t[i]) noteLine(note++)
            sb.append(iso(t[i])).append(',').append(String.format(Locale.US, "%.1f", t[i] / 1000.0))
            for (s in sources.indices) {
                val x = v[s][i].toDouble()
                sb.append(',')
                when {
                    x.isNaN() -> Unit
                    x.isInfinite() -> sb.append(overText(unit))
                    else -> {
                        if (lb[s][i]) sb.append('>')
                        sb.append(fixed(shown(x, unit, sources[s].difference), 2))
                    }
                }
            }
            sb.append('\n')
        }
        while (note < nt.size) noteLine(note++)
        return sb.toString()
    }

    /** The graph's points (at most about [maxPoints], averaged in buckets) and each source's min / max / last. */
    @Synchronized
    fun view(maxPoints: Int): TempLogView {
        // The render thread calls this at every sample, and a full ring is 172,800 samples by up to nine sources: the
        // arrays are read directly (the lock is held once, by this function), each value once.
        val size = size
        val len = times.size
        val head = head
        val gaps = gaps
        var gapCount = 0
        for (i in 1 until size) if (gaps[(head + i) % len]) gapCount++
        val bucket = ceil(size.toDouble() / (maxPoints - 2 * gapCount).coerceAtLeast(1)).toInt().coerceAtLeast(1)
        val xs = FloatArray(size / bucket + 2 * gapCount + 2)
        val ys = Array(sources.size) { FloatArray(xs.size) }
        val lo = DoubleArray(sources.size) { Double.NaN }
        val hi = DoubleArray(sources.size) { Double.NaN }
        val loBound = BooleanArray(sources.size)
        val hiBound = BooleanArray(sources.size)
        var n = 0
        var i = 0
        while (i < size) {
            if (i > 0 && gaps[(head + i) % len]) { // pen up
                xs[n] = Float.NaN
                for (s in sources.indices) ys[s][n] = Float.NaN
                n++
            }
            var end = i + 1
            while (end < size && end - i < bucket && !gaps[(head + end) % len]) end++
            xs[n] = times[(head + i) % len] / 1000f
            for (s in sources.indices) {
                val row = values[s]
                val bound = bounds[s]
                var over = false
                var sum = 0.0
                var c = 0
                var l = lo[s]
                var h = hi[s]
                var j = (head + i) % len
                for (k in i until end) {
                    val v = row[j].toDouble()
                    val b = bound[j]
                    if (++j == len) j = 0
                    if (v.isNaN()) continue
                    if (l.isNaN() || v < l) { l = v; loBound[s] = b }
                    if (h.isNaN() || v > h) h = v
                    if (b) hiBound[s] = true
                    if (v.isInfinite()) over = true else { sum += v; c++ }
                }
                lo[s] = l
                hi[s] = h
                ys[s][n] = if (c > 0 && !over) (sum / c).toFloat() else Float.NaN
            }
            n++
            i = end
        }
        val last = (head + size - 1) % len
        val stats = sources.indices.map { s ->
            LogStats(
                lo[s], hi[s], if (size > 0) values[s][last].toDouble() else Double.NaN,
                loBound[s], hiBound[s], size > 0 && bounds[s][last],
            )
        }
        return TempLogView(
            sources, xs.copyOf(n), Array(sources.size) { ys[it].copyOf(n) }, stats, size,
            if (size > 0) times[last] else 0L,
        )
    }

    companion object {
        const val MAX_SPAN_MS = 24L * 3600 * 1000
        const val DEFAULT_INTERVAL_MS = 1000L
        val INTERVALS_MS = listOf(500L, 1000L, 2000L, 5000L, 10_000L)
        private const val MAX_NOTES = 1000

        /** "0.5 s", "1 s", "10 s". */
        fun intervalText(ms: Long): String =
            if (ms % 1000 == 0L) "${ms / 1000} s" else String.format(Locale.US, "%.1f s", ms / 1000.0)

        private fun shown(c: Double, unit: TempUnit, difference: Boolean): Double = when {
            unit == TempUnit.C -> c
            difference -> c * 9.0 / 5.0
            else -> c * 9.0 / 5.0 + 32.0
        }

        /** ">185" / ">365": the saturation level, as the readings show it. */
        fun overText(unit: TempUnit): String =
            TempScale(Gain.HIGH, unit).text(HIGH_GAIN_RAW_MAX.toDouble(), true).substringBefore(' ')

        /** A value for the panel without the unit: "23.4", "+0.8" (a difference), ">185", "--" (none); a lower [bound] as ">60.2". */
        fun text(c: Double, unit: TempUnit, difference: Boolean, bound: Boolean = false): String = when {
            c.isNaN() -> "--"
            c.isInfinite() -> overText(unit)
            bound -> ">" + text(c, unit, difference)
            difference -> signed(shown(c, unit, true), 1)
            else -> fixed(shown(c, unit, false), 1)
        }
    }
}
