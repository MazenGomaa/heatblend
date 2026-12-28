package io.github.mazengomaa.heatblend.capture

import android.content.pm.ServiceInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class RecordingServiceTypesTest {
    private val usb = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
    private val mic = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
    private val cam = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA

    @Test fun neither() = assertEquals(usb, serviceTypes(audio = false, camera = false))
    @Test fun all() = assertEquals(usb or mic or cam, serviceTypes(audio = true, camera = true))
    @Test fun cameraOnly() = assertEquals(usb or cam, serviceTypes(audio = false, camera = true))
    /** P-I6: a refused camera (or microphone) type is dropped; the USB camera keeps its service. */
    @Test fun aRefusedTypeIsDropped() {
        fun tried(audio: Boolean, camera: Boolean, ok: (Boolean, Boolean) -> Boolean): Pair<Boolean, List<Pair<Boolean, Boolean>>> {
            val l = ArrayList<Pair<Boolean, Boolean>>()
            return startWithFallback(audio, camera) { a, c -> l += a to c; ok(a, c) } to l
        }
        assertEquals(true to listOf(true to true), tried(true, true) { _, _ -> true })
        assertEquals(true to listOf(true to true, true to false), tried(true, true) { _, c -> !c })
        assertEquals(true to listOf(true to true, true to false, false to false), tried(true, true) { a, _ -> !a })
        assertEquals(false to listOf(false to false), tried(false, false) { _, _ -> false })
    }

    @Test fun audioOnly() = assertEquals(usb or mic, serviceTypes(audio = true, camera = false))
}
