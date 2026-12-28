package io.github.mazengomaa.heatblend.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat

/**
 * [UsbHost] over Android's UsbManager. [register] installs the receiver for the permission answer and the detach
 * broadcast and forwards both to the [CameraConnection]; the USB attach intent arrives at MainActivity instead.
 */
class AndroidUsbHost(context: Context) : UsbHost {
    private val ctx = context.applicationContext
    private val usb = ctx.getSystemService(UsbManager::class.java)
    private val permissionAction = "${ctx.packageName}.USB_PERMISSION"
    private val detach = DetachFilter()
    private var receiver: BroadcastReceiver? = null

    /** The camera's UsbDevice, for display only (product name, ids). */
    fun findDevice(): UsbDevice? =
        usb.deviceList.values.firstOrNull { it.vendorId == VENDOR_ID && it.productId == PRODUCT_ID }

    override fun findCamera(): HostDevice? = findDevice()?.let {
        detach.found(it.deviceName)
        HostDevice(it.deviceName)
    }

    override fun hasPermission(d: HostDevice): Boolean = device(d)?.let { usb.hasPermission(it) } ?: false

    override fun requestPermission(d: HostDevice) {
        val dev = device(d) ?: return
        val pi = PendingIntent.getBroadcast(
            ctx, 0, Intent(permissionAction).setPackage(ctx.packageName), PendingIntent.FLAG_MUTABLE,
        )
        usb.requestPermission(dev, pi)
    }

    override fun openConnection(d: HostDevice): HostConnection? {
        val dev = device(d) ?: return null
        val c = usb.openDevice(dev) ?: return null
        detach.opened(d.id)
        return object : HostConnection {
            override val fd = c.fileDescriptor
            override fun close() {
                detach.closed(d.id)
                c.close()
            }
        }
    }

    private fun device(d: HostDevice): UsbDevice? = usb.deviceList[d.id]

    fun register(conn: CameraConnection) {
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                when (intent.action) {
                    permissionAction -> conn.onPermissionResult(intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false))
                    UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                        val gone = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                        val isCamera = gone?.vendorId == VENDOR_ID && gone.productId == PRODUCT_ID
                        if (detach.isOurs(gone?.deviceName, isCamera)) conn.onDetached()
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(permissionAction)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(ctx, r, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        receiver = r
    }

    fun unregister() {
        val r = receiver ?: return
        try {
            ctx.unregisterReceiver(r)
        } catch (_: IllegalArgumentException) {
        }
        receiver = null
    }

    companion object {
        const val VENDOR_ID = 0x0BDA
        const val PRODUCT_ID = 0x5830
    }
}

/**
 * Whether a detach broadcast is about the camera in use. Android gives a replugged camera a new device name, and the old
 * one's broadcast can come after the new one is open.
 */
class DetachFilter {
    private var foundName: String? = null
    private var openName: String? = null

    @Synchronized fun found(name: String) { foundName = name }
    @Synchronized fun opened(name: String) { openName = name }
    @Synchronized fun closed(name: String) { if (openName == name) openName = null }

    /** [name] is null when the broadcast named no device: taken as ours. [isCamera]: its ids are the camera's. */
    @Synchronized fun isOurs(name: String?, isCamera: Boolean): Boolean {
        val open = openName
        return name == null || if (open != null) name == open else name == foundName || isCamera
    }
}
