package io.github.mazengomaa.heatblend.core

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/*
 * Raw capture files (documented in the README, "Capture files"). The raw thermal half is stored exactly as the camera
 * sent it, so a reading can be recomputed later (T = raw / 64 - 273.15). All numbers are little-endian.
 */

private const val PHOTO_MAGIC = "HEATBLD1"
private const val VIDEO_MAGIC = "HEATBLDV"
private const val FRAME_MAGIC = "FRM0"
private const val FORMAT_VERSION = 1
private const val FLAG_HIGH_GAIN = 1
private const val FLAG_FFC = 2
private const val PHOTO_HEADER = 16
private const val VIDEO_HEADER = 16
private const val RECORD_HEADER = 17 // FRM0, i64 time, u8 flags, u32 compressed length

private fun flagsOf(highGain: Boolean, ffc: Boolean) = (if (highGain) FLAG_HIGH_GAIN else 0) or (if (ffc) FLAG_FFC else 0)

private fun ByteArray.putU16(at: Int, v: Int) { this[at] = v.toByte(); this[at + 1] = (v shr 8).toByte() }
private fun ByteArray.u16(at: Int) = (this[at].toInt() and 0xFF) or ((this[at + 1].toInt() and 0xFF) shl 8)
private fun ByteArray.putAscii(at: Int, s: String) { for (i in s.indices) this[at + i] = s[i].code.toByte() }
private fun ByteArray.hasAscii(at: Int, s: String): Boolean = s.indices.all { this[at + it] == s[it].code.toByte() }
private fun ByteArray.putI64(at: Int, v: Long) { for (i in 0 until 8) this[at + i] = (v shr (8 * i)).toByte() }
private fun ByteArray.i64(at: Int): Long { var v = 0L; for (i in 7 downTo 0) v = (v shl 8) or (this[at + i].toLong() and 0xFF); return v }
private fun ByteArray.putU32(at: Int, v: Int) { for (i in 0 until 4) this[at + i] = (v shr (8 * i)).toByte() }
private fun ByteArray.u32(at: Int): Long = (0 until 4).fold(0L) { acc, i -> acc or ((this[at + i].toLong() and 0xFF) shl (8 * i)) }

/** A raw photo read back from a `.tir` file. */
class RawPhoto(val raw: ShortArray, val highGain: Boolean, val ffc: Boolean)

/** Writes a `.tir` raw photo: 16-byte header, then width x height u16 values, row-major sensor order (98,320 bytes). */
fun writeRawPhoto(out: OutputStream, raw: ShortArray, highGain: Boolean, ffc: Boolean) {
    require(raw.size == W * H) { "raw must be ${W * H} values" }
    val buf = ByteArray(PHOTO_HEADER + W * H * 2)
    buf.putAscii(0, PHOTO_MAGIC)
    buf.putU16(8, FORMAT_VERSION)
    buf.putU16(10, W)
    buf.putU16(12, H)
    buf.putU16(14, flagsOf(highGain, ffc))
    for (i in raw.indices) buf.putU16(PHOTO_HEADER + 2 * i, raw[i].toInt())
    out.write(buf)
}

/** Reads a `.tir` raw photo; throws [IOException] for a wrong magic, version, size or a short file. */
fun readRawPhoto(input: InputStream): RawPhoto {
    val head = ByteArray(PHOTO_HEADER)
    readFully(input, head)
    if (!head.hasAscii(0, PHOTO_MAGIC)) throw IOException("not a HeatBlend raw photo")
    if (head.u16(8) != FORMAT_VERSION) throw IOException("unsupported raw photo version ${head.u16(8)}")
    if (head.u16(10) != W || head.u16(12) != H) throw IOException("unexpected raw photo size ${head.u16(10)}x${head.u16(12)}")
    val flags = head.u16(14)
    val body = ByteArray(W * H * 2)
    readFully(input, body)
    val raw = ShortArray(W * H) { body.u16(2 * it).toShort() }
    return RawPhoto(raw, flags and FLAG_HIGH_GAIN != 0, flags and FLAG_FFC != 0)
}

private fun readFully(input: InputStream, buf: ByteArray) {
    var n = 0
    while (n < buf.size) {
        val r = input.read(buf, n, buf.size - n)
        if (r < 0) throw EOFException("raw file is shorter than its header says")
        n += r
    }
}

/**
 * Writes a `.trv` raw video: a 16-byte header, then one record per frame. Each frame is delta-coded per row (first value
 * as is, then the difference to the previous one, u16 wraparound) and deflated at level 1: a smooth scene shrinks well and
 * the camera frame rate is sustained on the phone. Buffers are allocated once, so [write] makes no garbage per frame.
 * Not thread-safe: the caller confines it to one thread.
 */
class RawVideoWriter(private val out: OutputStream) {
    private val deflater = Deflater(1, true)
    private val delta = ByteArray(W * H * 2)
    private var compressed = ByteArray(W * H * 2 + W * H / 4 + 64)
    private val header = ByteArray(RECORD_HEADER)
    private var closed = false

    init {
        val h = ByteArray(VIDEO_HEADER)
        h.putAscii(0, VIDEO_MAGIC)
        h.putU16(8, FORMAT_VERSION)
        h.putU16(10, W)
        h.putU16(12, H)
        out.write(h)
    }

    /** Test hook: the reused buffers, to check they are the same objects after every frame. */
    internal fun scratchBuffers(): List<Any> = listOf(delta, compressed, header)

    fun write(timeNs: Long, raw: ShortArray, highGain: Boolean, ffc: Boolean) {
        check(!closed) { "writer is closed" }
        require(raw.size == W * H) { "raw must be ${W * H} values" }
        for (y in 0 until H) {
            var prev = 0
            for (x in 0 until W) {
                val v = raw[y * W + x].toInt() and 0xFFFF
                delta.putU16(2 * (y * W + x), v - prev)
                prev = v
            }
        }
        deflater.reset()
        deflater.setInput(delta, 0, delta.size)
        deflater.finish()
        var n = 0
        while (!deflater.finished()) {
            if (n == compressed.size) compressed = compressed.copyOf(compressed.size * 2) // worst case only; never for real frames
            n += deflater.deflate(compressed, n, compressed.size - n)
        }
        header.putAscii(0, FRAME_MAGIC)
        header.putI64(4, timeNs)
        header[12] = flagsOf(highGain, ffc).toByte()
        header.putU32(13, n)
        out.write(header)
        out.write(compressed, 0, n)
    }

    fun close() {
        if (closed) return
        closed = true
        deflater.end()
        out.close()
    }
}

/** What [RawVideoReader] needs from a file: its length, a position and an exact read (a ParcelFileDescriptor channel fits). */
interface SeekableInput {
    fun length(): Long
    fun seek(pos: Long)
    fun readFully(buf: ByteArray, off: Int, len: Int)
}

/** Wraps a [RandomAccessFile]; the caller owns the file and closes it (this class never does). */
class RandomAccessSeekable(private val file: RandomAccessFile) : SeekableInput {
    override fun length() = file.length()
    override fun seek(pos: Long) = file.seek(pos)
    override fun readFully(buf: ByteArray, off: Int, len: Int) = file.readFully(buf, off, len)
}

class ByteArraySeekable(private val bytes: ByteArray) : SeekableInput {
    private var pos = 0
    override fun length() = bytes.size.toLong()
    override fun seek(pos: Long) { this.pos = pos.toInt() }
    override fun readFully(buf: ByteArray, off: Int, len: Int) {
        if (pos + len > bytes.size) throw EOFException()
        System.arraycopy(bytes, pos, buf, off, len)
        pos += len
    }
}

/**
 * Reads a `.trv` file. Opening scans the records once and indexes them (offset, time, flags); a truncated last record
 * (the app was killed while recording) is ignored. [read] decodes any frame by index. Not thread-safe.
 * With [maxFrames] only the first so many records are indexed (a thumbnail needs the first frame, not an hour's index).
 * [close] frees only the inflater; the underlying [SeekableInput] stays open and is closed by whoever opened it.
 */
class RawVideoReader(private val src: SeekableInput, private val maxFrames: Int = Int.MAX_VALUE) {
    private var offsets = LongArray(256)
    private var lengths = IntArray(256)
    private var times = LongArray(256)
    private var flagBytes = ByteArray(256)
    var frameCount = 0
        private set
    private val inflater = Inflater(true)
    private var compressed = ByteArray(W * H * 2 + 64)
    private val delta = ByteArray(W * H * 2)

    init {
        val h = ByteArray(VIDEO_HEADER)
        if (src.length() < VIDEO_HEADER) throw IOException("not a HeatBlend raw video")
        src.seek(0)
        src.readFully(h, 0, h.size)
        if (!h.hasAscii(0, VIDEO_MAGIC)) throw IOException("not a HeatBlend raw video")
        if (h.u16(8) != FORMAT_VERSION) throw IOException("unsupported raw video version ${h.u16(8)}")
        if (h.u16(10) != W || h.u16(12) != H) throw IOException("unexpected raw video size ${h.u16(10)}x${h.u16(12)}")
        scan()
    }

    private fun scan() {
        val total = src.length()
        val rec = ByteArray(RECORD_HEADER)
        var pos = VIDEO_HEADER.toLong()
        while (pos + RECORD_HEADER <= total && frameCount < maxFrames) {
            src.seek(pos)
            src.readFully(rec, 0, RECORD_HEADER)
            if (!rec.hasAscii(0, FRAME_MAGIC)) break
            val len = rec.u32(13)
            if (len > Int.MAX_VALUE - 1 || pos + RECORD_HEADER + len > total) break // truncated tail
            if (frameCount == offsets.size) grow()
            offsets[frameCount] = pos + RECORD_HEADER
            lengths[frameCount] = len.toInt()
            times[frameCount] = rec.i64(4)
            flagBytes[frameCount] = rec[12]
            frameCount++
            pos += RECORD_HEADER + len
        }
    }

    private fun grow() {
        val n = offsets.size * 2
        offsets = offsets.copyOf(n); lengths = lengths.copyOf(n); times = times.copyOf(n); flagBytes = flagBytes.copyOf(n)
    }

    fun timeNs(i: Int): Long = times[checkIndex(i)]

    /** Decodes frame [i] into [dest] (W x H values) and returns its flags (bit0 HIGH gain, bit1 FFC frame). */
    fun read(i: Int, dest: ShortArray): Int {
        checkIndex(i)
        require(dest.size == W * H) { "dest must be ${W * H} values" }
        val len = lengths[i]
        if (len + 1 > compressed.size) compressed = ByteArray(len + 1)
        src.seek(offsets[i])
        src.readFully(compressed, 0, len)
        compressed[len] = 0 // Inflater(nowrap) may want one extra input byte
        inflater.reset()
        inflater.setInput(compressed, 0, len + 1)
        var n = 0
        try {
            while (n < delta.size) {
                val r = inflater.inflate(delta, n, delta.size - n)
                if (r == 0 && (inflater.finished() || inflater.needsInput())) break
                n += r
            }
        } catch (e: DataFormatException) {
            throw IOException("corrupt frame $i", e)
        }
        if (n != delta.size) throw IOException("short frame $i")
        for (y in 0 until H) {
            var prev = 0
            for (x in 0 until W) {
                prev = (prev + delta.u16(2 * (y * W + x))) and 0xFFFF
                dest[y * W + x] = prev.toShort()
            }
        }
        return flagBytes[i].toInt() and 0xFF
    }

    private fun checkIndex(i: Int): Int {
        if (i < 0 || i >= frameCount) throw IndexOutOfBoundsException("frame $i of $frameCount")
        return i
    }

    fun close() = inflater.end()
}
