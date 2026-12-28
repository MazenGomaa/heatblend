package io.github.mazengomaa.heatblend.core

/** Builds 256 opaque ARGB entries by linear interpolation between RGB [stops]. */
private fun buildLut(stops: IntArray): IntArray = IntArray(256) { i ->
    val pos = i * (stops.size - 1) / 255f
    val k = minOf(pos.toInt(), stops.size - 2)
    val f = pos - k
    val a = stops[k]
    val b = stops[k + 1]
    fun ch(shift: Int): Int {
        val x = (a shr shift) and 255
        val y = (b shr shift) and 255
        return (x + (y - x) * f + 0.5f).toInt().coerceIn(0, 255)
    }
    (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
}

object Palettes {
    val IRON: IntArray = buildLut(
        intArrayOf(0x000000, 0x20006E, 0x7A0099, 0xD01E2A, 0xFF8C00, 0xFFE600, 0xFFFFFF),
    )
    val RAINBOW: IntArray = buildLut(
        intArrayOf(0x0000FF, 0x00FFFF, 0x00FF00, 0xFFFF00, 0xFF0000, 0xFFFFFF),
    )
    val WHITE_HOT: IntArray = buildLut(intArrayOf(0x000000, 0xFFFFFF))
    val BLACK_HOT: IntArray = buildLut(intArrayOf(0xFFFFFF, 0x000000))
    val ARCTIC: IntArray = buildLut(intArrayOf(0x000000, 0x0000FF, 0x00FFFF, 0xFFFFFF))
}

enum class PaletteId(val label: String) {
    IRON("Iron"), RAINBOW("Rainbow"), WHITE_HOT("White hot"), BLACK_HOT("Black hot"), ARCTIC("Arctic"),
}

/** The shared, prebuilt 256-entry LUT for [id]. */
fun lut(id: PaletteId): IntArray = when (id) {
    PaletteId.IRON -> Palettes.IRON
    PaletteId.RAINBOW -> Palettes.RAINBOW
    PaletteId.WHITE_HOT -> Palettes.WHITE_HOT
    PaletteId.BLACK_HOT -> Palettes.BLACK_HOT
    PaletteId.ARCTIC -> Palettes.ARCTIC
}

const val ISO_HIGH = 0xFFFF2D2D.toInt()
const val ISO_LOW = 0xFF2D7DFF.toInt()

/**
 * Paints pixels with raw >= [highRaw] as ISO_HIGH and raw <= [lowRaw] as ISO_LOW (null = off).
 * Raw is unsigned; high wins if thresholds cross. Reads only, never changes a reading. No allocation.
 */
fun applyIsotherm(raw: ShortArray, highRaw: Int?, lowRaw: Int?, out: IntArray) {
    if (highRaw == null && lowRaw == null) return
    val hi = highRaw ?: Int.MAX_VALUE
    val lo = lowRaw ?: Int.MIN_VALUE
    for (i in raw.indices) {
        val v = raw[i].toInt() and 0xFFFF
        if (v >= hi) out[i] = ISO_HIGH else if (v <= lo) out[i] = ISO_LOW
    }
}

/**
 * [colorize] through a table with one colour per raw value from lo to hi, so a pixel costs one lookup and the division
 * runs once per raw value of the range, not once per pixel. The same colours, bit for bit. The table is rebuilt only
 * when the range or the palette changes; a range wider than the picture has pixels goes the direct way. One thread
 * per instance; allocates only when the range grows.
 */
class ColorTable {
    private var table = IntArray(0)
    private var lo = -1
    private var span = -1
    private var lut: IntArray? = null

    fun colorize(raw: ShortArray, lo: Int, hi: Int, lut: IntArray, out: IntArray) {
        val span = (hi - lo).coerceAtLeast(1)
        if (span >= raw.size) {
            io.github.mazengomaa.heatblend.core.colorize(raw, lo, hi, lut, out) // the top-level one, not this
            return
        }
        if (lo != this.lo || span != this.span || lut !== this.lut) {
            if (table.size < span + 1) table = IntArray(Integer.highestOneBit(span) * 2 + 1)
            val t = table
            for (v in 0 until span) t[v] = lut[(v * 255L / span).toInt()]
            t[span] = lut[255]
            this.lo = lo
            this.span = span
            this.lut = lut
        }
        val t = table
        for (i in raw.indices) {
            val v = (raw[i].toInt() and 0xFFFF) - lo
            out[i] = t[if (v <= 0) 0 else if (v >= span) span else v]
        }
    }
}

/** Maps unsigned raw values in [lo, hi] onto [lut] (256 entries), clamping outside. No allocation. */
fun colorize(raw: ShortArray, lo: Int, hi: Int, lut: IntArray, out: IntArray) {
    val span = (hi - lo).coerceAtLeast(1)
    for (i in raw.indices) {
        val v = (raw[i].toInt() and 0xFFFF) - lo
        val idx = if (v <= 0) 0 else if (v >= span) 255 else (v * 255L / span).toInt()
        out[i] = lut[idx]
    }
}
