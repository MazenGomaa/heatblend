package io.github.mazengomaa.heatblend.core

import java.nio.ByteBuffer

object TestFrames {
    fun bytes(name: String): ByteArray =
        checkNotNull(TestFrames::class.java.getResourceAsStream("/frames/$name")) { "missing fixture $name" }
            .use { it.readBytes() }

    fun buffer(name: String): ByteBuffer = ByteBuffer.wrap(bytes(name))

    fun raw(name: String): ShortArray = ShortArray(W * H).also { readThermal(buffer(name), it) }

    fun thermalHalf(vararg values: Int): ByteBuffer {
        val b = ByteBuffer.allocateDirect(THERMAL_BYTES)
        b.order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until W * H) b.putShort((values.getOrElse(0) { 0 } + i).toShort())
        b.flip()
        return b
    }
}
