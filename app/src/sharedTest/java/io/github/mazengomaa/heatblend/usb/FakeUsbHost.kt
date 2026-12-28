package io.github.mazengomaa.heatblend.usb

import java.util.concurrent.atomic.AtomicInteger

/** Stand-in for Android's UsbManager: one camera that can be plugged, unplugged and granted. */
class FakeUsbHost : UsbHost {
    @Volatile var present = true
    @Volatile var permitted = true
    @Volatile var openReturnsNull = false
    val permissionRequests = AtomicInteger()
    val opens = AtomicInteger()
    val closes = AtomicInteger()

    /** Runs inside every findCamera call; lets a test hold the controller at that point. */
    @Volatile var onFind: () -> Unit = {}

    override fun findCamera(): HostDevice? {
        onFind()
        return if (present) HostDevice("/dev/bus/usb/001/002") else null
    }

    override fun hasPermission(d: HostDevice) = permitted

    override fun requestPermission(d: HostDevice) {
        permissionRequests.incrementAndGet()
    }

    override fun openConnection(d: HostDevice): HostConnection? {
        if (openReturnsNull) return null
        opens.incrementAndGet()
        return object : HostConnection {
            override val fd = 7
            override fun close() {
                closes.incrementAndGet()
            }
        }
    }
}
