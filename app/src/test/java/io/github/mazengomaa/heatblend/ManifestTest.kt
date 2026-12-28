package io.github.mazengomaa.heatblend

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import org.w3c.dom.Element

/** The manifests as they go into the APK: ours merged with those of the libraries, debug and release (paths from build.gradle.kts). */
@RunWith(Parameterized::class)
class ManifestTest(private val variant: String) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}") fun variants() = listOf("debug", "release")
    }

    private val ns = "http://schemas.android.com/apk/res/android"

    private fun manifest() = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(File(System.getProperty("mergedManifest.$variant")!!)).documentElement

    private fun elements(tag: String): List<Element> {
        val nodes = manifest().getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    /** Rotation must not recreate the activity (no new USB session on rotation). */
    @Test
    fun activityHandlesRotationItself() {
        val main = elements("activity").single { it.getAttributeNS(ns, "name") == "io.github.mazengomaa.heatblend.MainActivity" }
        val changes = main.getAttributeNS(ns, "configChanges").split('|').map { it.trim() }
        for (c in listOf("orientation", "screenSize", "screenLayout", "smallestScreenSize", "keyboardHidden")) {
            assertTrue("configChanges lacks $c: $changes", c in changes)
        }
    }

    @Test
    fun noInternetPermission() {
        val perms = elements("uses-permission").map { it.getAttributeNS(ns, "name") }
        assertFalse(perms.toString(), perms.any { it.endsWith(".INTERNET") })
    }

    /**
     * Only the camera (phone camera, later Blend), the alarm vibration and what video recording needs (microphone,
     * foreground service for the USB camera and the microphone, its notification, the wake lock); anything else is a mistake.
     * DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION comes from androidx.core: the app's own, it opens nothing.
     */
    @Test
    fun permissionsAreTheAllowList() {
        val perms = elements("uses-permission").map { it.getAttributeNS(ns, "name") }.toSet()
        assertEquals(
            setOf(
                "android.permission.CAMERA", "android.permission.VIBRATE", "android.permission.RECORD_AUDIO",
                "android.permission.FOREGROUND_SERVICE", "android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE",
                "android.permission.FOREGROUND_SERVICE_MICROPHONE", "android.permission.POST_NOTIFICATIONS",
                "android.permission.FOREGROUND_SERVICE_CAMERA", "android.permission.WAKE_LOCK",
                "io.github.mazengomaa.heatblend.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
            ),
            perms,
        )
    }

    /** The recording service: declared, not exported, with the foreground types (USB camera, microphone, phone camera). */
    @Test
    fun recordingServiceHasAllTypes() {
        val svc = elements("service").single { it.getAttributeNS(ns, "name") == "io.github.mazengomaa.heatblend.capture.RecordingService" }
        assertEquals("false", svc.getAttributeNS(ns, "exported"))
        val types = svc.getAttributeNS(ns, "foregroundServiceType").split('|').map { it.trim() }.toSet()
        assertEquals(setOf("connectedDevice", "microphone", "camera"), types)
    }

    /** Blend in a background recording: the camera service type and its permission, still no INTERNET. */
    @Test
    fun cameraServiceTypeDeclared() {
        val perms = elements("uses-permission").map { it.getAttributeNS(ns, "name") }
        assertTrue(perms.toString(), "android.permission.FOREGROUND_SERVICE_CAMERA" in perms)
        assertFalse(perms.toString(), perms.any { it.endsWith(".INTERNET") })
        val svc = elements("service").single { it.getAttributeNS(ns, "name") == "io.github.mazengomaa.heatblend.capture.RecordingService" }
        assertTrue("camera" in svc.getAttributeNS(ns, "foregroundServiceType").split('|').map { it.trim() })
    }
}
