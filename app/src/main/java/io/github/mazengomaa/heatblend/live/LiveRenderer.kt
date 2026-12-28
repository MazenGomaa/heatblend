package io.github.mazengomaa.heatblend.live

import io.github.mazengomaa.heatblend.core.AutoRange
import io.github.mazengomaa.heatblend.core.DIFF_HIST_BINS
import io.github.mazengomaa.heatblend.core.DiffResult
import io.github.mazengomaa.heatblend.core.Extremes
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.H
import io.github.mazengomaa.heatblend.core.HIGH_GAIN_RAW_MAX
import io.github.mazengomaa.heatblend.core.ISO_HIGH
import io.github.mazengomaa.heatblend.core.MAX_TOOLS
import io.github.mazengomaa.heatblend.core.PictureFilter
import io.github.mazengomaa.heatblend.core.RangeMode
import io.github.mazengomaa.heatblend.core.Shape
import io.github.mazengomaa.heatblend.core.Smoother
import io.github.mazengomaa.heatblend.core.TempScale
import io.github.mazengomaa.heatblend.core.TempUnit
import io.github.mazengomaa.heatblend.core.ToolStats
import io.github.mazengomaa.heatblend.core.W
import io.github.mazengomaa.heatblend.core.applyIsotherm
import io.github.mazengomaa.heatblend.core.ColorTable
import io.github.mazengomaa.heatblend.core.isBlank
import io.github.mazengomaa.heatblend.core.lineProfile
import io.github.mazengomaa.heatblend.core.lut
import io.github.mazengomaa.heatblend.core.measure
import io.github.mazengomaa.heatblend.core.renderDifference

sealed class RenderResult {
    object Rendered : RenderResult()
    object HeldBlank : RenderResult()
    object HeldCalibrating : RenderResult()
}

/**
 * Turns thermal frames into ARGB [pixels] (sensor order) plus every reading of the frame. Meant for a background
 * dispatcher; no allocation per frame.
 *
 * A fresh render first takes an atomic snapshot via [source] (copies a frame into the given array, writes its arrival
 * time (elapsedRealtimeNanos, 0 if unknown) into the given LongArray[0] and returns that frame's calibrating flag). Blank and calibrating frames, and every frame while [ready] is false (before the camera's
 * first FFC), are dropped: pixels, range and readings stay as they were. An accepted snapshot becomes the held frame.
 * `renderFrame(fresh = false)` (Freeze, or a settings change while frozen) re-processes the held frame with the
 * current [config] without touching [source] or [ready].
 *
 * Pipeline: held -> work (held minus flatOffsets, clamped 0..65535) -> range -> colorize -> isotherm -> extremes ->
 * tools and the first Line's profile -> alarms. Noise filter and Detail boost ([PictureFilter]) apply to a copy of work
 * that only colorize uses; the isotherm stays on work. Readings come from work; over-range is always decided on the held
 * (uncorrected) values. Palette, range and isotherm only change [pixels]. Difference mode ([RenderConfig.diff])
 * colours from held − reference instead (no isotherm) and measures each tool on the reference too; every reading
 * stays as without it.
 */
class LiveRenderer(
    private val source: (ShortArray, LongArray) -> Boolean,
    private val highGain: () -> Boolean,
    private val ready: () -> Boolean = { true },
    private val config: () -> RenderConfig = { DEFAULT_CONFIG },
) {
    /** For sources that are not shared with a writer thread (tests). */
    internal constructor(
        thermal: ShortArray,
        ffc: () -> Boolean,
        highGain: () -> Boolean,
        ready: () -> Boolean = { true },
        config: () -> RenderConfig = { DEFAULT_CONFIG },
    ) : this({ dest, _ -> thermal.copyInto(dest); ffc() }, highGain, ready, config)

    val pixels = IntArray(W * H)
    val range = AutoRange()
    val extremes = Extremes()

    /** Stats of the first [toolCount] tools of the config (at most [MAX_TOOLS]), in config order. */
    val toolStats: Array<ToolStats> = Array(MAX_TOOLS) { ToolStats() }
    var toolCount = 0
        private set

    /** Raw values along the first Line tool; [profileCount] of them are valid (0 = no line). */
    val profile = IntArray(W + H)
    var profileCount = 0
        private set

    /** The palette range actually used by the last render, raw units. */
    var rangeLo = 0
        private set
    var rangeHi = 0
        private set

    /** Hottest reading (or any saturated pixel) at or above the high threshold / coldest at or below the low one. */
    var alarmHigh = false
        private set
    var alarmLow = false
        private set

    private var scratch = ShortArray(W * H) // the snapshot being taken
    private var held = ShortArray(W * H) // the last accepted snapshot
    private var captured = false
    private val scratchTime = LongArray(1)

    /** Arrival time of the held frame (elapsedRealtimeNanos; 0 before the first or when the source has none): Blend pairs the phone picture with it. */
    var heldTimeNs = 0L
        private set
    private val work = ShortArray(W * H)
    private val overRangeProbe = ToolStats()

    /** Difference mode: the last render's Δ result (valid while [diffOn]) and each tool's stats on the reference. */
    val diff = DiffResult()
    var diffOn = false
        private set
    val toolRefStats: Array<ToolStats> = Array(MAX_TOOLS) { ToolStats() }

    @Volatile private var smoother: Smoother? = null // made when the smoothing factor changes
    private var isoSmoother: Smoother? = null // the unfiltered values upscaled, for the isotherm of a filtered picture
    private var smoothPixels = IntArray(0)
    private val filter = PictureFilter()

    /**
     * The picture for the screen and photos: [pixels] itself, or with smoothing ([RenderConfig.smoothing] 2 or 4, not
     * in difference mode) the upscaled picture of [outWidth] x [outHeight]. [pixels] stays sensor size (video, blend).
     */
    var outPixels: IntArray = pixels
        private set
    var outWidth = W
        private set
    var outHeight = H
        private set
    private val colorTable = ColorTable() // one table serves the sensor-size picture and the smoothed one (same range)
    private val diffHist = IntArray(DIFF_HIST_BINS)
    private val diffRefWork = ShortArray(W * H)

    fun renderFrame(fresh: Boolean = true): RenderResult {
        val gain = highGain()
        if (fresh) {
            val isReady = ready() // before the snapshot: a frame taken after the first FFC started is corrected or frozen
            scratchTime[0] = 0L
            val calibrating = source(scratch, scratchTime)
            if (isBlank(scratch)) return RenderResult.HeldBlank
            if (calibrating || !isReady) return RenderResult.HeldCalibrating
            val t = held; held = scratch; scratch = t
            heldTimeNs = scratchTime[0]
            captured = true
        } else if (!captured) {
            return RenderResult.HeldBlank
        }
        process(config(), gain, fresh)
        return RenderResult.Rendered
    }

    /**
     * The held frame itself (raw, before flatten; the last accepted snapshot), for the Auto range policy. Read it on the
     * render thread right after [renderFrame] and never keep it: the next accepted snapshot swaps the arrays.
     */
    val heldFrame: ShortArray get() = held

    /**
     * Copies the held frame (the one the last render drew; raw, before flatten) into [dest] for a photo. False (nothing
     * copied) before the first accepted frame. Same thread as [renderFrame], like everything here.
     */
    fun copyHeld(dest: ShortArray): Boolean {
        if (!captured) return false
        held.copyInto(dest)
        return true
    }

    private fun process(cfg: RenderConfig, gain: Boolean, fresh: Boolean) {
        val offsets = cfg.flatOffsets
        if (offsets == null) {
            held.copyInto(work)
        } else {
            for (i in 0 until W * H) work[i] = ((held[i].toInt() and 0xFFFF) - offsets[i]).coerceIn(0, 65535).toShort()
        }

        when (val mode = cfg.rangeMode) {
            is RangeMode.Auto -> {
                // A frozen frame does not move the smoothed range (it would drift on every settings change).
                if (fresh || !range.primed) range.update(work)
                rangeLo = range.lo
                rangeHi = range.hi
            }
            is RangeMode.Manual -> {
                range.reset() // back in Auto, the range primes from the frame then on screen, not a stale one
                val lo = Math.round(cfg.scale.celsiusToRaw(mode.loC)).toInt().coerceIn(0, 65534)
                rangeLo = lo
                rangeHi = Math.round(cfg.scale.celsiusToRaw(mode.hiC)).toInt().coerceIn(lo + 1, 65535)
            }
        }
        // In HIGH gain a saturated pixel is above any high threshold: clamp the threshold to the saturation level.
        val highThr: Int? = cfg.alarmHighRaw?.let { if (gain && it > HIGH_GAIN_RAW_MAX) BOXED_RAW_MAX else it }
        val lowThr = cfg.alarmLowRaw
        val dc = cfg.diff
        val shown = if (dc == null && (cfg.noiseFilter || cfg.detailBoost)) {
            filter.run(work, gain, cfg.noiseFilter, cfg.detailBoost)
            filter.out
        } else work
        diffOn = dc != null
        if (dc != null) {
            // Shown C = a + b * camera C, so 0.5 shown C of difference is 0.5 / b camera C (64 raw each).
            val perC = 64.0 / cfg.scale.correction.b
            renderDifference(
                held, dc.ref, gain, dc.lockC?.let { Math.round(it * perC).toInt() }, Math.round(DIFF_MIN_C * perC).toInt(),
                diffHist, pixels, diff,
            )
        } else {
            colorTable.colorize(shown, rangeLo, rangeHi, lut(cfg.palette), pixels)
            applyIsotherm(work, highThr, lowThr, pixels)
        }
        val satFix = dc == null && highThr != null && gain && offsets != null
        if (satFix) {
            // Flatten can pull a saturated pixel below the threshold in work; it is still above it.
            for (i in 0 until W * H) if ((held[i].toInt() and 0xFFFF) >= HIGH_GAIN_RAW_MAX) pixels[i] = ISO_HIGH
        }
        smooth(shown, if (dc == null) cfg.smoothing else 1, lut(cfg.palette), highThr, lowThr, satFix)

        extremes.compute(work, held, gain)

        // The tools' Δ compare like with like: the reference with the same flatten as work.
        val refWork: ShortArray? = when {
            dc == null -> null
            offsets == null -> dc.ref
            else -> diffRefWork.also { rw -> for (i in 0 until W * H) rw[i] = ((dc.ref[i].toInt() and 0xFFFF) - offsets[i]).coerceIn(0, 65535).toShort() }
        }
        val tools = cfg.tools
        val n = minOf(tools.size, MAX_TOOLS)
        var line: Shape.Line? = null
        for (k in 0 until n) {
            val shape = tools[k].shape
            val st = toolStats[k]
            if (offsets == null) {
                measure(shape, work, gain, st)
            } else {
                measure(shape, work, false, st)
                if (gain) {
                    measure(shape, held, true, overRangeProbe)
                    st.overRange = overRangeProbe.overRange
                    st.avgOver = overRangeProbe.avgOver
                    st.minOver = (held[st.minY * W + st.minX].toInt() and 0xFFFF) >= HIGH_GAIN_RAW_MAX
                }
            }
            if (dc != null && refWork != null) {
                val rs = toolRefStats[k]
                measure(shape, refWork, gain && offsets == null, rs)
                if (gain && offsets != null) { // as for the live frame: over-range on the unflattened reference
                    measure(shape, dc.ref, true, overRangeProbe)
                    rs.overRange = overRangeProbe.overRange
                }
            }
            if (line == null && shape is Shape.Line) line = shape
        }
        toolCount = n
        profileCount = if (line != null) lineProfile(line, work, profile) else 0

        alarmHigh = highThr != null && (extremes.hotRaw >= highThr || extremes.hotOverRange)
        alarmLow = lowThr != null && extremes.coldRaw <= lowThr
    }

    /** The code that drew the last smoothed picture, for the `ui` log: "native" or "kotlin", null before the first. */
    val smoothCode: String? get() = smoother?.let { if (it.ranNative) "native" else "kotlin" }

    /** The upscaled picture (colours from [shown] upscaled, isotherm from work upscaled) when [k] > 1, else [outPixels] = [pixels]. */
    private fun smooth(shown: ShortArray, k: Int, palette: IntArray, highThr: Int?, lowThr: Int?, satFix: Boolean) {
        if (k <= 1) {
            outPixels = pixels; outWidth = W; outHeight = H
            return
        }
        val s = smoother?.takeIf { it.k == k } ?: Smoother(k).also { smoother = it; smoothPixels = IntArray(it.outW * it.outH) }
        s.run(shown)
        colorTable.colorize(s.out, rangeLo, rangeHi, palette, smoothPixels)
        if (highThr != null || lowThr != null) {
            val iso = if (shown === work) s else (isoSmoother?.takeIf { it.k == k } ?: Smoother(k).also { isoSmoother = it }).also { it.run(work) }
            applyIsotherm(iso.out, highThr, lowThr, smoothPixels)
        }
        if (satFix) {
            for (i in 0 until W * H) {
                if ((held[i].toInt() and 0xFFFF) < HIGH_GAIN_RAW_MAX) continue
                val ox = i % W * k
                val oy = i / W * k
                for (dy in 0 until k) for (dx in 0 until k) smoothPixels[(oy + dy) * s.outW + ox + dx] = ISO_HIGH
            }
        }
        outPixels = smoothPixels; outWidth = s.outW; outHeight = s.outH
    }

    private companion object {
        val DEFAULT_CONFIG = RenderConfig(scale = TempScale(Gain.HIGH, TempUnit.C))

        /** Difference mode's smallest auto range, ± shown C. */
        const val DIFF_MIN_C = 0.5

        /** Boxed once, so clamping a threshold never allocates. */
        val BOXED_RAW_MAX: Int? = HIGH_GAIN_RAW_MAX
    }
}

/**
 * Render times (ms) since the last [takePercentiles], for the "ui" log's renderMs (p50, p95): shows whether Smooth
 * picture 4x costs frames on the phone. Thread-safe; [add] allocates nothing.
 */
class RenderTimes {
    private val ms = FloatArray(256)
    private var n = 0

    @Synchronized fun add(v: Float) { if (n < ms.size) ms[n++] = v }

    /** (p50, p95) rounded to 0.1 ms, or null without renders; then starts over. */
    @Synchronized fun takePercentiles(): Pair<Double, Double>? {
        if (n == 0) return null
        val s = ms.copyOf(n).also { it.sort() }
        n = 0
        fun p(q: Double) = Math.round(s[minOf(s.size - 1, (q * s.size).toInt())] * 10.0) / 10.0
        return p(0.5) to p(0.95)
    }
}

/** Renders and skips over the last second, in 100 ms buckets. Thread-safe; no allocation after construction. */
class RenderStats(private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val ids = LongArray(BUCKETS) { -1 }
    private val renders = IntArray(BUCKETS)
    private val skips = IntArray(BUCKETS)

    @Synchronized fun onRender() { renders[slot()]++ }
    @Synchronized fun onSkipped() { skips[slot()]++ }

    @Synchronized fun snapshot(): Pair<Int, Int> {
        val cur = clockMs() / BUCKET_MS
        var r = 0
        var s = 0
        for (i in 0 until BUCKETS) if (ids[i] > cur - BUCKETS) { r += renders[i]; s += skips[i] }
        return Pair(r, s)
    }

    private fun slot(): Int {
        val id = clockMs() / BUCKET_MS
        val i = Math.floorMod(id, BUCKETS.toLong()).toInt()
        if (ids[i] != id) { ids[i] = id; renders[i] = 0; skips[i] = 0 }
        return i
    }

    private companion object {
        const val BUCKETS = 10
        const val BUCKET_MS = 100L
    }
}
