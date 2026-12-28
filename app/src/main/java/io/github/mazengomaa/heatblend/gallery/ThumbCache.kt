package io.github.mazengomaa.heatblend.gallery

/**
 * Keeps values up to [maxBytes] in all ([sizeOf] each); when a new one does not fit, the least recently used leave.
 * A value larger than [maxBytes] by itself is not kept. Not thread-safe (the gallery uses it on the main thread).
 */
class ThumbCache<V>(private val maxBytes: Long, private val sizeOf: (V) -> Int) {
    private val map = LinkedHashMap<String, V>(16, 0.75f, true) // access order: the eldest is the least recently used
    var bytes = 0L
        private set

    val size: Int get() = map.size

    operator fun contains(key: String): Boolean = map.containsKey(key)

    /** Keeps [v] under [key] and returns the keys that left to make room ([key] itself when [v] is too large to keep). */
    fun put(key: String, v: V): List<String> {
        remove(key)
        val n = sizeOf(v).toLong()
        if (n > maxBytes) return listOf(key)
        var gone: ArrayList<String>? = null
        val it = map.entries.iterator()
        while (bytes + n > maxBytes && it.hasNext()) {
            val e = it.next()
            bytes -= sizeOf(e.value)
            it.remove()
            (gone ?: ArrayList<String>().also { g -> gone = g }).add(e.key)
        }
        map[key] = v
        bytes += n
        return gone ?: emptyList()
    }

    /** [key] was shown again: it is now the last to leave. */
    fun touch(key: String) {
        map[key]
    }

    fun remove(key: String) {
        val old = map.remove(key) ?: return
        bytes -= sizeOf(old)
    }
}
