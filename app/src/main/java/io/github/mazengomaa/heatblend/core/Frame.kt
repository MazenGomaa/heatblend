package io.github.mazengomaa.heatblend.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer

const val W = 256
const val H = 192
const val FRAME_BYTES = 196_608
const val THERMAL_OFFSET = 98_304
const val THERMAL_BYTES = 98_304

const val RAW_BLANK = 0x8000
const val HIGH_GAIN_RAW_MAX = 29_328

/**
 * The thermal half of [frame] as little-endian uint16 values: a view onto the same memory, whatever [frame]'s own
 * position and byte order. Make it once per buffer and keep it for [readThermal].
 */
fun thermalShorts(frame: ByteBuffer): ShortBuffer {
    val d = frame.duplicate()
    d.limit(THERMAL_OFFSET + THERMAL_BYTES)
    d.position(THERMAL_OFFSET)
    return d.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
}

/**
 * Copies the thermal half behind [view] (from [thermalShorts]) into [out] (row-major 192x256) in one bulk read. No
 * allocation. Moves [view]'s position, so one thread per view.
 */
fun readThermal(view: ShortBuffer, out: ShortArray) {
    view.position(0)
    view.get(out, 0, W * H)
}

/** Copies the little-endian uint16 thermal half of [frame] into [out] (row-major 192x256). Order-independent. */
fun readThermal(frame: ByteBuffer, out: ShortArray) = readThermal(thermalShorts(frame), out)

fun rawToCelsius(raw: Int): Double = raw / 64.0 - 273.15

fun isBlank(raw: ShortArray): Boolean {
    for (v in raw) if ((v.toInt() and 0xFFFF) != RAW_BLANK) return false
    return true
}

/** HIGH gain clips at [HIGH_GAIN_RAW_MAX]; the LOW-gain ceiling was not reached, so nothing is flagged there. */
fun overRangeCount(raw: ShortArray, highGain: Boolean): Int {
    if (!highGain) return 0
    var n = 0
    for (v in raw) if ((v.toInt() and 0xFFFF) >= HIGH_GAIN_RAW_MAX) n++
    return n
}

/** Mean of the (2r+1)^2 box around (x, y), clipped at the image edges, in raw units. */
fun spotMean(raw: ShortArray, x: Int, y: Int, r: Int = 2): Double {
    val x0 = maxOf(x - r, 0)
    val x1 = minOf(x + r, W - 1)
    val y0 = maxOf(y - r, 0)
    val y1 = minOf(y + r, H - 1)
    var sum = 0L
    var n = 0
    for (yy in y0..y1) for (xx in x0..x1) {
        sum += raw[yy * W + xx].toInt() and 0xFFFF
        n++
    }
    return sum.toDouble() / n
}
