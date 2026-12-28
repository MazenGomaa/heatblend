package io.github.mazengomaa.heatblend.core

/** Scripted transport: status reads pop the status list (the last one repeats); other reads return the result. */
class FakeTransport(statuses: List<Int> = listOf(0), private val result: ByteArray = byteArrayOf(0, 1)) : ControlTransport {
    private val statuses = statuses.toMutableList()
    val log = mutableListOf<String>()
    val outs = mutableListOf<Pair<Int, ByteArray>>()

    override fun controlOut(wIndex: Int, data: ByteArray) {
        log += "out %04X".format(wIndex)
        outs += wIndex to data
    }

    override fun controlIn(wIndex: Int, n: Int): ByteArray {
        log += "in %04X".format(wIndex)
        if (wIndex == WIN_STATUS) {
            val s = if (statuses.size > 1) statuses.removeAt(0) else statuses[0]
            return byteArrayOf(s.toByte())
        }
        return result.copyOf(n)
    }
}
