package io.github.mazengomaa.heatblend.usb

/** The camera as the platform sees it; [id] is the platform's device name (e.g. /dev/bus/usb/001/002). */
data class HostDevice(val id: String)

/** An open platform connection; [fd] is handed to libusb. Close it only after the native handle is closed. */
interface HostConnection {
    val fd: Int
    fun close()
}

/** The platform USB service (Android's UsbManager), behind an interface so [CameraConnection] runs on the JVM. */
interface UsbHost {
    fun findCamera(): HostDevice?
    fun hasPermission(d: HostDevice): Boolean

    /** Shows the system dialog; the answer comes back through [CameraConnection.onPermissionResult]. */
    fun requestPermission(d: HostDevice)
    fun openConnection(d: HostDevice): HostConnection?
}
