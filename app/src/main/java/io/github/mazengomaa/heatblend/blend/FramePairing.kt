package io.github.mazengomaa.heatblend.blend

/**
 * Which phone picture goes with a thermal frame: the thermal camera is [syncMs] later than the phone (positive = the
 * thermal picture shows the scene as the phone saw it syncMs earlier), so the pair is the phone frame nearest
 * thermal time − syncMs. Both times are elapsedRealtimeNanos.
 */
object FramePairing {
    /** The held ring slot (release it after drawing), or -1 when the ring is empty or its nearest frame is over 0.5 s away. */
    fun acquire(ring: PhoneFrameRing, thermalTimeNs: Long, syncMs: Int): Int =
        ring.acquireNearest(thermalTimeNs - syncMs * 1_000_000L)
}
