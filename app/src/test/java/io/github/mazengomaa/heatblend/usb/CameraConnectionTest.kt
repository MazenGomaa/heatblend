package io.github.mazengomaa.heatblend.usb

import io.github.mazengomaa.heatblend.core.DeviceInfo
import io.github.mazengomaa.heatblend.core.Gain
import io.github.mazengomaa.heatblend.core.TPD_GAIN
import io.github.mazengomaa.heatblend.core.TPD_TU
import io.github.mazengomaa.heatblend.core.ambientToTu
import io.github.mazengomaa.heatblend.core.decodeInfo
import io.github.mazengomaa.heatblend.core.RangeLock
import io.github.mazengomaa.heatblend.core.StreamState
import io.github.mazengomaa.heatblend.core.WIN_HDR_PAYLOAD
import io.github.mazengomaa.heatblend.live.LiveSettings
import io.github.mazengomaa.heatblend.sim.SimCamera
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The controller runs over a real [UvcSession] on [FakeNativeUsb], which has its own frame and command threads, so
 * these tests use a real dispatcher and [waitFor] (as UvcSessionTest does) rather than virtual time. The retry delay
 * is injected as 1 ms.
 */
class CameraConnectionTest {
    private val host = FakeUsbHost()
    private val native = FakeNativeUsb()
    private val log = RecordingLog()
    private val session = UvcSession(native, log)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var settings = LiveSettings()
    // A switch the fake never answers with a freeze ends at this maximum (the app's is 8 s).
    // Shutter retry, give-up and hold times are scaled down (the app's: 3 s, 60 s, 2 min).
    private val conn = CameraConnection(
        host, session, log, scope, { settings }, retryDelayMs = 1, switchMaxMs = 200,
        shutterRetryMs = 20, shutterGiveUpMs = 300, holdMs = 300,
    )

    @After
    fun tearDown() {
        scope.cancel()
        session.close()
    }

    private fun frames(blank: Int = 1, normal: Int = 3) {
        var pts = 0L
        repeat(blank) { native.script += FakeNativeUsb.Item.Frame(true, pts); pts += 600_000 }
        repeat(normal) { native.script += FakeNativeUsb.Item.Frame(false, pts); pts += 600_000 }
    }

    /** Names of the writes that reached the camera, in order (from the session's "cmd" log lines). */
    private fun sentCommands(): List<String> =
        log.events.filter { it.first == "cmd" && it.second["ok"] == true }.map { it.second["name"] as String }
            .filter { it.startsWith("set_") } // the wIndex probe (get_device_info) is the session's own

    private fun initCount() = sentCommands().count { it == "set_shutter(0)=1" }

    /** Gain writes (set TPD id5) the fake camera actually received, as the value written. */
    private fun gainWrites(): List<Int> = native.controlOuts.filter { (index, d) ->
        index == WIN_HDR_PAYLOAD && d.size == 8 && (d[0].toInt() and 0xFF) == 0x14 && (d[1].toInt() and 0xFF) == 0xC5 && d[3].toInt() == 5
    }.map { (_, d) -> d[7].toInt() and 0xFF }

    private fun gainSwitches() = log.events.filter { it.first == "gain_switch" }.map { it.second }

    @Test
    fun noCameraShowsNoCamera() {
        host.present = false
        conn.connect("button")
        waitFor { log.names().contains("no_camera") }
        assertEquals(ConnState.NoCamera, conn.connState.value)
        assertEquals(0, host.opens.get())
    }

    @Test
    fun permissionDeniedShowsReason() {
        host.permitted = false
        conn.connect("attach")
        waitFor { conn.connState.value == ConnState.NeedPermission }
        assertEquals(1, host.permissionRequests.get())
        conn.connect("button") // a second tap while the dialog is up does not ask again
        Thread.sleep(50)
        assertEquals(1, host.permissionRequests.get())
        conn.onPermissionResult(false)
        waitFor { conn.connState.value == ConnState.Failed("USB permission denied") }
        assertEquals(0, host.opens.get())
        assertEquals(0, native.openCalls.get())
    }

    /** Android denies USB access to a video-class device without CAMERA, silently: ask for CAMERA first, not USB. */
    @Test
    fun noCameraPermissionAsksForItBeforeUsb() {
        var allowed = false
        val c = CameraConnection(host, session, log, scope, { settings }, retryDelayMs = 1, cameraAllowed = { allowed })
        frames()
        c.connect("launch")
        waitFor { c.connState.value == ConnState.NeedCameraPermission }
        assertEquals(0, host.permissionRequests.get())
        assertTrue(log.names().contains("camera_permission_missing"))
        allowed = true
        c.connect("camera_permission")
        waitFor { c.connState.value == ConnState.Streaming }
    }

    @Test
    fun foregroundWithoutCameraPermissionShowsIt() {
        val c = CameraConnection(host, session, log, scope, { settings }, retryDelayMs = 1, cameraAllowed = { false })
        c.onForeground()
        waitFor { c.connState.value == ConnState.NeedCameraPermission }
        assertEquals(0, host.opens.get())
    }

    @Test
    fun permissionGrantedContinues() {
        host.permitted = false
        frames()
        conn.connect("attach")
        waitFor { conn.connState.value == ConnState.NeedPermission }
        host.permitted = true
        conn.onPermissionResult(true)
        waitFor { conn.connState.value == ConnState.Streaming && initCount() == 1 }
        assertEquals(1, host.opens.get())
    }

    @Test
    fun connectOpensStartsAndSendsInitCommandsInOrder() {
        frames()
        conn.connect("button")
        waitFor { conn.connState.value == ConnState.Streaming }
        // init_commands is logged after the fifth send returns: wait for both
        waitFor { sentCommands().size >= 5 && log.names().contains("init_commands") }
        assertEquals(1, host.opens.get())
        assertEquals(1, native.openCalls.get())
        assertEquals(1, native.startCalls.get())
        assertEquals(listOf("set_shutter(0)=1", "set_image(9)=0", "set_tpd(3)=122", "set_tpd(0)=128", "set_tpd(1)=298"), sentCommands())
        val names = log.names()
        // nothing was sent before the first non-blank frame and the wIndex probe
        assertTrue(names.indexOf("streaming") < names.indexOf("cmd"))
        assertTrue(names.indexOf("probe") < names.lastIndexOf("cmd"))
        assertTrue(names.contains("init_commands"))
    }

    @Test
    fun initCommandsAreResentOnEveryReconnect() {
        frames()
        conn.connect("attach")
        waitFor { sentCommands().size == 5 }
        conn.onDetached()
        waitFor { host.closes.get() == 1 }
        settings = settings.copy(mirrorCamera = true)
        frames()
        conn.connect("attach")
        waitFor { sentCommands().size == 10 }
        assertEquals(listOf("set_shutter(0)=1", "set_image(9)=0", "set_tpd(3)=122", "set_tpd(0)=128", "set_tpd(1)=298", "set_shutter(0)=1", "set_image(9)=3", "set_tpd(3)=122", "set_tpd(0)=128", "set_tpd(1)=298"), sentCommands())
        assertEquals(2, host.opens.get())
    }

    private val tpd = listOf("set_tpd(3)=122", "set_tpd(0)=128", "set_tpd(1)=298")

    @Test
    fun initSendsTpdParamsAfterMirror() {
        frames()
        conn.connect("button")
        // init_commands is logged after the fifth send returns: wait for both
        waitFor { sentCommands().size >= 5 && log.names().contains("init_commands") }
        assertEquals(listOf("set_shutter(0)=1", "set_image(9)=0") + tpd, sentCommands())
        val ev = log.events.last { it.first == "init_commands" }.second
        assertEquals(122, ev["ems"]); assertEquals(128, ev["distanceRaw"]); assertEquals(298, ev["tu"])
        assertEquals(true, ev["emsOk"]); assertEquals(true, ev["distanceOk"]); assertEquals(true, ev["tuOk"])
    }

    @Test
    fun cameraParamsResentOnEveryReconnect() {
        frames()
        conn.connect("attach")
        waitFor { sentCommands().size == 5 }
        conn.onDetached()
        waitFor { host.closes.get() == 1 }
        settings = settings.copy(emissivity = 0.5, distanceM = 2.0, ambientC = 20.0)
        frames()
        conn.connect("attach")
        waitFor { sentCommands().size == 10 }
        assertEquals(listOf("set_tpd(3)=64", "set_tpd(0)=256", "set_tpd(1)=293"), sentCommands().takeLast(3))
    }

    @Test
    fun changeWhileStreamingSendsOnlyTpd() {
        frames()
        conn.connect("attach")
        waitFor { conn.connState.value == ConnState.Streaming && sentCommands().size == 5 }
        settings = settings.copy(emissivity = 0.5, distanceM = 2.0, ambientC = 20.0)
        conn.sendCameraParams()
        waitFor { sentCommands().size == 8 }
        assertEquals(listOf("set_tpd(3)=64", "set_tpd(0)=256", "set_tpd(1)=293"), sentCommands().drop(5))
        waitFor { log.names().contains("camera_params") }
        val ev = log.events.last { it.first == "camera_params" }.second
        assertEquals(64, ev["ems"]); assertEquals(256, ev["distanceRaw"]); assertEquals(293, ev["tu"])
    }

    @Test
    fun changeWhileProbePendingSendsNothing() {
        native.controlDelayMs = 100 // the probe and every command take 100 ms
        frames()
        conn.connect("attach")
        waitFor { conn.connState.value == ConnState.Streaming }
        settings = settings.copy(emissivity = 0.5)
        conn.sendCameraParams() // probe not resolved yet
        waitFor { sentCommands().size == 5 }
        Thread.sleep(300)
        assertEquals(5, sentCommands().size) // init only; the change was not sent separately
        assertTrue(!log.names().contains("camera_params"))
        assertEquals("set_tpd(3)=64", sentCommands()[2]) // init read the newest settings
    }

    @Test
    fun changeDuringInitTpdSendsEndsWithNewValues() {
        native.controlDelayMs = 50
        frames()
        conn.connect("attach")
        waitFor { sentCommands().contains("set_tpd(3)=122") } // init already read the old settings
        settings = settings.copy(emissivity = 0.5, distanceM = 2.0, ambientC = 20.0)
        conn.sendCameraParams()
        waitFor { sentCommands().size == 8 }
        assertEquals(listOf("set_tpd(3)=64", "set_tpd(0)=256", "set_tpd(1)=293"), sentCommands().takeLast(3))
    }

    @Test
    fun changeAfterFailedProbeSendsNothing() {
        native.echoHeader = true // probe fails
        frames()
        conn.connect("attach")
        waitFor { log.names().contains("init_skipped") }
        settings = settings.copy(emissivity = 0.5)
        conn.sendCameraParams()
        Thread.sleep(200)
        assertEquals(emptyList<String>(), sentCommands())
        assertTrue(!log.names().contains("camera_params"))
    }

    @Test
    fun changeWhileDisconnectedSendsNothing() {
        settings = settings.copy(emissivity = 0.5)
        conn.sendCameraParams()
        Thread.sleep(100)
        assertEquals(emptyList<String>(), sentCommands())
        assertTrue(!log.names().contains("camera_params"))
    }

    @Test
    fun startFailureRetriesThenReports() {
        val bad = StartResult(false, "SET_CUR probe: LIBUSB_ERROR_IO (-1)", 0, 0)
        native.startResults += bad
        native.startResults += bad
        frames()
        conn.connect("button")
        waitFor { conn.connState.value == ConnState.Streaming }
        assertEquals(3, native.startCalls.get())
        assertEquals(1, host.opens.get())

        conn.onBackground()
        waitFor { host.closes.get() == 1 }
        native.startCalls.set(0)
        native.startResult = bad
        conn.connect("button")
        waitFor { conn.connState.value is ConnState.Failed }
        assertEquals(3, native.startCalls.get())
        assertTrue((conn.connState.value as ConnState.Failed).message.contains("LIBUSB_ERROR_IO"))
        waitFor { host.closes.get() == 2 } // the failed connection is released
    }

    @Test
    fun detachWhileStreamingShowsDisconnectedThenReplugReconnects() {
        frames()
        conn.connect("attach")
        waitFor { conn.connState.value == ConnState.Streaming && initCount() == 1 }
        host.present = false
        conn.onDetached()
        assertEquals(ConnState.Disconnected("camera unplugged"), conn.connState.value)
        waitFor { host.closes.get() == 1 && native.closeCalls.get() >= 1 }
        assertEquals(StreamState.Disconnected, session.state.value)

        host.present = true
        frames()
        conn.connect("attach") // what MainActivity does for the attach intent: no button press
        waitFor { conn.connState.value == ConnState.Streaming && initCount() == 2 }
        assertEquals(2, host.opens.get())
    }

    @Test
    fun foregroundAfterBackgroundReopensAndResendsSettings() {
        frames()
        conn.connect("attach")
        waitFor { sentCommands().size == 5 }
        conn.onBackground()
        assertEquals(ConnState.Disconnected("in background"), conn.connState.value)
        waitFor { host.closes.get() == 1 && native.closeCalls.get() >= 1 }
        assertEquals(StreamState.Stopped, session.state.value)

        settings = settings.copy(mirrorCamera = true)
        frames()
        conn.onForeground()
        waitFor { conn.connState.value == ConnState.Streaming && sentCommands().size == 10 }
        assertEquals("set_image(9)=3", sentCommands()[6])
        assertEquals(2, host.opens.get())
        assertTrue(log.events.any { it.first == "connect_requested" && it.second["source"] == "foreground" })
    }

    @Test
    fun foregroundWithoutPermissionDoesNotConnect() {
        conn.onBackground()
        host.permitted = false
        conn.onForeground()
        Thread.sleep(100)
        assertEquals(0, host.opens.get())
        assertEquals(0, host.permissionRequests.get())
    }

    @Test
    fun rotationDoesNotRestartSession() {
        frames()
        conn.connect("attach")
        waitFor { conn.connState.value == ConnState.Streaming && initCount() == 1 }
        // A rotation recreates the Activity but not the controller; nothing is called on it.
        Thread.sleep(100)
        assertEquals(1, host.opens.get())
        assertEquals(1, native.openCalls.get())
        assertEquals(1, native.startCalls.get())
        // and an extra connect while streaming (attach intent delivered again) leaves the stream alone
        conn.connect("attach")
        Thread.sleep(100)
        assertEquals(1, native.openCalls.get())
        assertEquals(ConnState.Streaming, conn.connState.value)
    }

    @Test
    fun connectLogsItsSource() {
        host.present = false
        for (s in listOf("attach", "button", "foreground", "permission")) conn.connect(s)
        val sources = log.events.filter { it.first == "connect_requested" }.map { it.second["source"] }
        assertEquals(listOf("attach", "button", "foreground", "permission"), sources)
    }

    @Test
    fun backgroundRightAfterForegroundLeavesCameraClosed() {
        frames()
        val inFind = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        host.onFind = { inFind.countDown(); release.await() }
        conn.onForeground()
        assertTrue(inFind.await(3, java.util.concurrent.TimeUnit.SECONDS)) // foreground check is under way
        conn.onBackground() // the app leaves again before that check finishes
        host.onFind = {}
        release.countDown()
        Thread.sleep(200)
        assertEquals(0, host.opens.get())
        assertEquals(0, native.openCalls.get())
        assertEquals(ConnState.Disconnected("in background"), conn.connState.value)
    }

    @Test
    fun lateDenialAfterUnplugKeepsUnplugged() {
        host.permitted = false
        conn.connect("attach")
        waitFor { conn.connState.value == ConnState.NeedPermission }
        conn.onDetached()
        conn.onPermissionResult(false) // the dialog's answer arrives after the unplug
        Thread.sleep(50)
        assertEquals(ConnState.Disconnected("camera unplugged"), conn.connState.value)
    }

    @Test
    fun connectWorksAgainAfterBackgroundWithUnansweredPermission() {
        host.permitted = false
        conn.connect("button")
        waitFor { host.permissionRequests.get() == 1 }
        conn.onBackground() // the dialog was never answered
        Thread.sleep(50)
        conn.onForeground()
        waitFor { conn.connState.value == ConnState.NeedPermission }
        conn.connect("button")
        waitFor { host.permissionRequests.get() == 2 }
    }

    @Test
    fun grantedWhileBackgroundedKeepsCameraClosed() {
        host.permitted = false
        conn.connect("button")
        waitFor { host.permissionRequests.get() == 1 }
        conn.onBackground()
        host.permitted = true
        conn.onPermissionResult(true)
        Thread.sleep(200)
        assertEquals(0, host.opens.get())
        assertEquals(ConnState.Disconnected("in background"), conn.connState.value)
    }

    // ---- Camera range (gain) ----

    @Test
    fun lockHighSendsGainZeroAfterInitOnEveryConnect() {
        settings = settings.copy(rangeLock = RangeLock.High)
        frames()
        conn.connect("attach")
        waitFor { gainSwitches().size == 1 }
        assertEquals(listOf(0), gainWrites())
        // after the init commands, never before them
        assertEquals(listOf("set_shutter(0)=1", "set_image(9)=0") + tpd + "set_tpd(5)=0", sentCommands())
        val ev = gainSwitches().single()
        assertEquals("LOW", ev["to"]); assertEquals(true, ev["ok"]); assertEquals("lock", ev["reason"])
        assertEquals(Gain.LOW, conn.gain.value)
        waitFor { !conn.switching.value }

        conn.onDetached()
        waitFor { host.closes.get() == 1 }
        frames()
        conn.connect("attach")
        waitFor { gainSwitches().size == 2 }
        assertEquals(listOf(0, 0), gainWrites())
        assertEquals("set_tpd(5)=0", sentCommands().last())
    }

    @Test
    fun lockNormalAndAutoSendNoGainAtConnect() {
        for (lock in listOf(RangeLock.Normal, RangeLock.Auto)) {
            settings = settings.copy(rangeLock = lock)
            frames()
            conn.connect("attach")
            waitFor { log.names().contains("gain_read") && conn.connState.value == ConnState.Streaming }
            conn.onDetached()
            waitFor { conn.connState.value == ConnState.Disconnected(REASON_UNPLUGGED) }
            waitFor { native.closeCalls.get() >= 1 }
            log.events.clear()
            native.closeCalls.set(0)
        }
        Thread.sleep(100)
        assertEquals(emptyList<Int>(), gainWrites())
        assertEquals(Gain.HIGH, conn.gain.value)
    }

    @Test
    fun noGainWriteWhileNotStreaming() {
        settings = settings.copy(rangeLock = RangeLock.High)
        conn.switchGain(Gain.LOW, "user") // nothing connected
        frames(blank = 3, normal = 0) // the stream starts but never shows a picture
        conn.connect("attach")
        waitFor { native.startCalls.get() == 1 }
        conn.switchGain(Gain.LOW, "user")
        Thread.sleep(200)
        assertEquals(StreamState.Starting, session.state.value)
        assertEquals(emptyList<Int>(), gainWrites())

        conn.onBackground() // stream stopped
        waitFor { host.closes.get() == 1 }
        conn.switchGain(Gain.LOW, "user")
        conn.onRangeLockChanged()
        Thread.sleep(200)
        assertEquals(emptyList<Int>(), gainWrites())
        assertTrue(gainSwitches().isEmpty())
    }

    @Test
    fun lockChangedWhileDisconnectedIsAppliedAtTheNextStreamAfterInit() {
        frames()
        conn.connect("attach")
        waitFor { conn.connState.value == ConnState.Streaming && sentCommands().size == 5 }
        conn.onDetached()
        waitFor { host.closes.get() == 1 }
        settings = settings.copy(rangeLock = RangeLock.High)
        conn.onRangeLockChanged() // the user picks High while unplugged: nothing goes out now
        Thread.sleep(100)
        assertEquals(emptyList<Int>(), gainWrites())
        frames()
        conn.connect("attach")
        waitFor { gainWrites() == listOf(0) }
        waitFor { sentCommands().size == 11 }
        assertEquals(10, sentCommands().indexOf("set_tpd(5)=0")) // after the second connect's five init commands
    }

    @Test
    fun reconnectResetsGainToHighThenReappliesLock() {
        native.controlDelayMs = 20 // every command takes a while: the connect's HIGH is seen before the lock's write
        settings = settings.copy(rangeLock = RangeLock.High)
        frames()
        conn.connect("attach")
        waitFor(5_000) { conn.gain.value == Gain.LOW && gainSwitches().size == 1 }
        conn.onDetached()
        waitFor { host.closes.get() == 1 }
        frames()
        conn.connect("attach")
        waitFor(5_000) { conn.gain.value == Gain.HIGH } // every connect starts from the camera's power-on gain
        assertEquals(1, gainWrites().size)
        waitFor(5_000) { conn.gain.value == Gain.LOW && gainSwitches().size == 2 }
        assertEquals(listOf(0, 0), gainWrites())
    }

    @Test
    fun userChangeWhileStreamingSwitchesAndTimesOutWithoutAFreeze() {
        frames()
        conn.connect("attach")
        waitFor { conn.connState.value == ConnState.Streaming && log.names().contains("gain_read") }
        settings = settings.copy(rangeLock = RangeLock.High)
        conn.onRangeLockChanged()
        waitFor { gainWrites() == listOf(0) }
        waitFor { gainSwitches().size == 1 && !conn.switching.value } // the fake never freezes: the maximum ends it
        val ev = gainSwitches().single()
        assertEquals("user", ev["reason"]); assertEquals(true, ev["timedOut"]); assertEquals(true, ev["ok"])
        assertTrue((ev["busyMs"] as Long) >= 200)
        assertEquals(Gain.LOW, conn.gain.value)
        conn.switchGain(Gain.LOW, "user") // already there: nothing is sent
        settings = settings.copy(rangeLock = RangeLock.Auto)
        conn.onRangeLockChanged() // Auto: the policy decides, nothing is sent now
        Thread.sleep(100)
        assertEquals(listOf(0), gainWrites())
        settings = settings.copy(rangeLock = RangeLock.Normal)
        conn.onRangeLockChanged()
        waitFor { gainWrites() == listOf(0, 1) }
        waitFor { conn.gain.value == Gain.HIGH && !conn.switching.value }
    }

    @Test
    fun autoRequestIsDroppedOnceTheUserLocked() {
        frames()
        conn.connect("attach")
        waitFor { conn.connState.value == ConnState.Streaming && log.names().contains("gain_read") }
        settings = settings.copy(rangeLock = RangeLock.Normal)
        conn.switchGain(Gain.LOW, "auto")
        Thread.sleep(200)
        assertEquals(emptyList<Int>(), gainWrites())
    }

    @Test
    fun cameraStillLowAfterBackgroundIsReadBackAndNotRewritten() {
        settings = settings.copy(rangeLock = RangeLock.High)
        val sim = SimCamera()
        val simLog = RecordingLog()
        val simSession = UvcSession(sim, simLog)
        val c = CameraConnection(FakeUsbHost(), simSession, simLog, scope, { settings }, retryDelayMs = 1, switchMaxMs = 200)
        fun reads() = simLog.events.filter { it.first == "gain_read" }.map { it.second }
        try {
            sim.emit(5)
            c.connect("attach")
            waitFor { simLog.events.any { it.first == "gain_switch" } && !c.switching.value }
            assertEquals(Gain.LOW, c.gain.value)
            assertEquals(listOf("5=0"), sim.tpdWrites.filter { it.startsWith("5=") })
            c.onBackground() // the stream stops; no replug, so the camera keeps LOW
            waitFor { simLog.names().contains("connection_closed") }
            c.onForeground()
            waitFor { c.gain.value == Gain.HIGH || reads().size == 2 } // a connect starts from the power-on assumption...
            sim.emit(5)
            waitFor { reads().size == 2 }
            assertEquals(0, reads()[1]["value"])
            assertEquals(Gain.LOW, c.gain.value) // ...then believes the camera
            Thread.sleep(100)
            assertEquals(listOf("5=0"), sim.tpdWrites.filter { it.startsWith("5=") }) // lock High already holds: no second write
            assertEquals(1, simLog.events.count { it.first == "gain_switch" })
        } finally {
            simSession.close()
        }
    }

    @Test
    fun switchCancelledByAnUnplugStillLogsItsOutcome() {
        val sim = SimCamera()
        val simLog = RecordingLog()
        val simSession = UvcSession(sim, simLog)
        val c = CameraConnection(FakeUsbHost(), simSession, simLog, scope, { settings }, retryDelayMs = 1)
        try {
            sim.emit(5)
            c.connect("attach")
            waitFor { simLog.names().contains("gain_read") && sim.pending() == 0 }
            c.switchGain(Gain.LOW, "user")
            waitFor { sim.gain == 0 && c.switching.value }
            c.onDetached() // while it waits for the picture
            waitFor { simLog.names().contains("gain_switch") }
            val ev = simLog.events.single { it.first == "gain_switch" }.second
            assertEquals(true, ev["cancelled"]); assertEquals(true, ev["ok"]); assertEquals(false, ev["timedOut"])
            assertTrue(!c.switching.value)
        } finally {
            simSession.close()
        }
    }

    @Test
    fun switchingHoldsUntilTheFirstNewFrameAfterTheGainFreeze() {
        val sim = SimCamera()
        val simLog = RecordingLog()
        val simSession = UvcSession(sim, simLog)
        val c = CameraConnection(FakeUsbHost(), simSession, simLog, scope, { settings }, retryDelayMs = 1)
        try {
            sim.emit(5)
            c.connect("attach")
            waitFor { simLog.names().contains("gain_read") && sim.pending() == 0 }
            assertEquals(Gain.HIGH, c.gain.value)
            c.switchGain(Gain.LOW, "user")
            waitFor { sim.gain == 0 && c.switching.value }
            sim.emit(60) // the camera's gain-change FFC: the same frame again and again
            waitFor { sim.pending() == 0 }
            Thread.sleep(50)
            assertTrue(c.switching.value)
            assertEquals(Gain.LOW, c.gain.value)
            sim.emit(40) // 100 frozen frames in all
            waitFor { sim.pending() == 0 }
            Thread.sleep(50)
            assertTrue(c.switching.value)
            sim.emit(1) // the first LOW-gain picture
            waitFor { !c.switching.value && simLog.names().contains("gain_switch") } // switching ends just before the log line
            val ev = simLog.events.single { it.first == "gain_switch" }.second
            assertEquals(false, ev["timedOut"]); assertEquals("LOW", ev["to"])
        } finally {
            simSession.close()
        }
    }

    /** The simulated camera with transfers that fail although the camera took them, or before it saw them. */
    private class FlakySim(val sim: SimCamera) : NativeUsb by sim {
        /** The next gain write reaches the camera, but its transfer reports an error. */
        @Volatile var loseGainAck = false
        /** The next gain write never reaches the camera. */
        @Volatile var loseGainWrite = false
        /** This many gain reads fail. */
        val failGainReads = java.util.concurrent.atomic.AtomicInteger()

        override fun controlTransfer(requestType: Int, request: Int, value: Int, index: Int, data: ByteArray, length: Int, timeoutMs: Int): Int {
            if (index == WIN_HDR_PAYLOAD && length == 8 && data[0].toInt() == 0x14 && data[3].toInt() == TPD_GAIN) {
                val set = (data[1].toInt() and 0x40) != 0
                if (set && loseGainWrite) { loseGainWrite = false; return -7 }
                if (set && loseGainAck) {
                    loseGainAck = false
                    sim.controlTransfer(requestType, request, value, index, data, length, timeoutMs)
                    return -7
                }
                if (!set && failGainReads.getAndUpdate { maxOf(0, it - 1) } > 0) return -7
            }
            return sim.controlTransfer(requestType, request, value, index, data, length, timeoutMs)
        }
    }

    private fun withFlaky(before: (FlakySim) -> Unit = {}, body: (CameraConnection, FlakySim, RecordingLog) -> Unit) {
        val flaky = FlakySim(SimCamera()).also(before)
        val simLog = RecordingLog()
        val simSession = UvcSession(flaky, simLog)
        val c = CameraConnection(FakeUsbHost(), simSession, simLog, scope, { settings }, retryDelayMs = 1, switchMaxMs = 200)
        try {
            flaky.sim.emit(5)
            c.connect("attach")
            waitFor { c.connState.value == ConnState.Streaming && simLog.names().contains("gain_read") }
            body(c, flaky, simLog)
        } finally {
            simSession.close()
        }
    }

    /** U3: the banner says why, and Connect opens the camera again. */
    @Test
    fun aStalledStreamDisconnectsAndConnectsAgain() {
        val s = UvcSession(native, log, stallMs = 100)
        val c = CameraConnection(host, s, log, scope, { settings }, retryDelayMs = 1, switchMaxMs = 200)
        try {
            frames()
            c.connect("attach")
            waitFor { c.connState.value == ConnState.Disconnected(REASON_STALLED) }
            frames(normal = 5)
            c.connect("button")
            waitFor { native.openCalls.get() == 2 && log.names().count { it == "streaming" } == 2 }
        } finally {
            s.close()
        }
    }

    /** U2: with the probe failed no setting reaches the camera: the app must be able to say so. */
    @Test
    fun aFailedProbeIsReportedUntilTheNextConnect() {
        native.echoHeader = true
        frames()
        conn.connect("attach")
        waitFor { conn.settingsBlocked.value }
        conn.onDetached()
        waitFor { host.closes.get() == 1 }
        native.echoHeader = false
        frames()
        conn.connect("attach")
        waitFor { log.names().contains("init_commands") }
        assertEquals(false, conn.settingsBlocked.value)
    }

    /** U5: a gain write that failed may still have switched the camera: the app asks which gain it is in. */
    @Test
    fun aFailedGainWriteTheCameraTookIsReadBack() = withFlaky { c, f, simLog ->
        f.loseGainAck = true
        c.switchGain(Gain.LOW, GAIN_USER)
        waitFor { simLog.names().contains("gain_switch") && !c.switching.value }
        assertEquals(0, f.sim.gain)
        assertEquals(Gain.LOW, c.gain.value)
    }

    @Test
    fun aFailedGainWriteTheCameraMissedKeepsTheOldGain() = withFlaky { c, f, simLog ->
        f.loseGainWrite = true
        c.switchGain(Gain.LOW, GAIN_USER)
        waitFor { simLog.names().contains("gain_switch") && !c.switching.value }
        assertEquals(1, f.sim.gain)
        assertEquals(Gain.HIGH, c.gain.value)
    }

    @Test
    fun aFailedGainReadAfterInitIsRetried() = withFlaky(before = { f ->
        f.failGainReads.set(2)
        f.sim.keptLowGain()
    }) { c, f, _ ->
        assertEquals(0, f.sim.gain)
        waitFor { c.gain.value == Gain.LOW }
    }

    // ---- Manual shutter and auto-shutter hold ----

    private fun shutterTries() = log.events.filter { it.first == "cmd" && it.second["name"] == "manual_shutter" }.map { it.second }

    private fun shutterLogs() = log.events.filter { it.first == "shutter" }.map { it.second }

    private fun holdLogs() = log.events.filter { it.first == "shutter_hold" }.map { it.second }

    /** Auto-shutter writes (set SHUTTER id0) that reached the camera, as the value written. */
    private fun autoShutterWrites(): List<Int> = sentCommands().filter { it.startsWith("set_shutter(0)=") }.map { it.substringAfter('=').toInt() }

    private fun streamingAfterInit() {
        frames()
        conn.connect("attach")
        waitFor { conn.connState.value == ConnState.Streaming && log.names().contains("init_commands") && log.names().contains("gain_read") }
    }

    @Test
    fun manualShutterRefusedWithStatus0x0EIsRetriedThenAccepted() {
        streamingAfterInit()
        native.status = 0x0E // the camera's startup FFC schedule: "not now"
        conn.manualShutter()
        waitFor { conn.shutterState.value is ShutterState.Waiting }
        waitFor { shutterTries().size >= 3 }
        assertTrue(shutterTries().all { it["ok"] == false })
        native.status = 0
        waitFor { conn.shutterState.value == ShutterState.Done }
        val ev = shutterLogs().single()
        assertEquals(true, ev["ok"])
        assertEquals(shutterTries().size, ev["attempts"])
        assertTrue((ev["attempts"] as Int) >= 4)
    }

    @Test
    fun manualShutterAcceptedAtOnceIsDone() {
        streamingAfterInit()
        conn.manualShutter()
        waitFor { conn.shutterState.value == ShutterState.Done }
        assertEquals(1, shutterTries().size)
        assertEquals(1, shutterLogs().single()["attempts"])
    }

    @Test
    fun manualShutterIsNotWaitingBeforeTheCameraRefuses() {
        streamingAfterInit()
        native.controlDelayMs = 100 // the first attempt is still on the wire
        conn.manualShutter()
        conn.manualShutter() // a second tap meanwhile sends nothing more
        Thread.sleep(150)
        assertEquals(ShutterState.Idle, conn.shutterState.value)
        waitFor { conn.shutterState.value == ShutterState.Done }
        Thread.sleep(300)
        assertEquals(1, shutterTries().size)
    }

    @Test
    fun manualShutterGivesUpAfterTheLimit() {
        streamingAfterInit()
        native.status = 0x0E
        conn.manualShutter()
        waitFor(3_000) { conn.shutterState.value is ShutterState.Failed }
        val ev = shutterLogs().single()
        assertEquals(false, ev["ok"])
        assertEquals("device status 0x0E", ev["error"])
        val n = shutterTries().size
        assertTrue("attempts $n", n in 10..17) // every 20 ms for 300 ms
        Thread.sleep(100)
        assertEquals(n, shutterTries().size) // and then stops
    }

    @Test
    fun manualShutterOtherErrorFailsWithoutRetry() {
        streamingAfterInit()
        native.status = 0x05
        conn.manualShutter()
        waitFor { conn.shutterState.value is ShutterState.Failed }
        assertEquals(1, shutterTries().size)
    }

    @Test
    fun manualShutterWhileNotStreamingSendsNothing() {
        conn.manualShutter()
        Thread.sleep(100)
        assertTrue(shutterTries().isEmpty())
        assertEquals(ShutterState.Idle, conn.shutterState.value)
    }

    @Test
    fun holdTurnsAutoShutterOffThenReEnablesAfterTheHoldTime() {
        streamingAfterInit()
        conn.holdAutoShutter(true)
        waitFor { autoShutterWrites() == listOf(1, 0) && holdLogs().size == 1 } // the log line follows the write
        assertTrue(conn.holdLeftMs()!! in 1..300)
        assertEquals(mapOf("on" to true, "reason" to "user"), holdLogs().single().filterKeys { it == "on" || it == "reason" })
        waitFor(3_000) { autoShutterWrites() == listOf(1, 0, 1) && holdLogs().size == 2 }
        assertEquals(null, conn.holdLeftMs())
        assertEquals("timeout", holdLogs().last()["reason"])
        assertEquals(false, holdLogs().last()["on"])
    }

    @Test
    fun switchingIsNotSetAfterADetachBeganANewGeneration() {
        streamingAfterInit()
        val gen = conn.generationForTest()
        conn.onDetached()
        assertEquals(false, conn.markSwitching(gen))
        assertEquals(false, conn.switching.value)
    }

    @Test
    fun holdTheCameraRefusesIsRetriedOnceThenClearedAndReported() {
        streamingAfterInit()
        native.status = 0x05
        conn.holdAutoShutter(true)
        waitFor { conn.holdFailed.value }
        assertEquals(null, conn.holdLeftMs())
        assertEquals(2, holdLogs().count { it["ok"] == false }) // the try and one retry
        assertEquals("refused", holdLogs().last()["reason"])
        Thread.sleep(400) // no timer write, no third try
        assertEquals(2, holdLogs().count { it["ok"] == false })
        assertEquals(listOf(1), autoShutterWrites()) // only the init's write was taken
        native.status = 0
        conn.holdAutoShutter(true) // a new hold clears the report
        waitFor { conn.holdLeftMs() != null && !conn.holdFailed.value }
    }

    @Test
    fun holdTurnedOffByTheUserReEnablesAtOnce() {
        streamingAfterInit()
        conn.holdAutoShutter(true)
        waitFor { autoShutterWrites() == listOf(1, 0) }
        conn.holdAutoShutter(false)
        waitFor { autoShutterWrites() == listOf(1, 0, 1) }
        assertEquals(null, conn.holdLeftMs())
        Thread.sleep(400) // the timer is gone: no second re-enable
        assertEquals(listOf(1, 0, 1), autoShutterWrites())
    }

    /** U4: a failed "auto shutter on" would leave the shutter off for good, and the readings drift. */
    @Test
    fun aFailedReEnableIsRetriedUntilTheCameraTakesIt() {
        streamingAfterInit()
        conn.holdAutoShutter(true)
        waitFor { autoShutterWrites() == listOf(1, 0) }
        native.status = 0x05
        conn.holdAutoShutter(false)
        waitFor { holdLogs().count { it["ok"] == false } >= 2 }
        native.status = 0
        waitFor { autoShutterWrites() == listOf(1, 0, 1) }
        Thread.sleep(100)
        assertEquals(listOf(1, 0, 1), autoShutterWrites())
        assertEquals(false, conn.autoShutterStuckOff.value)
    }

    @Test
    fun aReEnableThatKeepsFailingAfterTheHoldTimeIsReported() {
        streamingAfterInit()
        conn.holdAutoShutter(true)
        waitFor { autoShutterWrites() == listOf(1, 0) }
        native.status = 0x05
        waitFor { conn.autoShutterStuckOff.value }
        assertEquals(4, holdLogs().count { it["ok"] == false })
        native.status = 0
        conn.holdAutoShutter(true) // hold and release again: the camera takes it now
        waitFor { autoShutterWrites() == listOf(1, 0, 0) }
        assertEquals(true, conn.autoShutterStuckOff.value) // still true: nothing turned it on yet
        conn.holdAutoShutter(false)
        waitFor { autoShutterWrites() == listOf(1, 0, 0, 1) && !conn.autoShutterStuckOff.value }
    }

    @Test
    fun aNewHoldEndsTheReEnableRetries() {
        streamingAfterInit()
        conn.holdAutoShutter(true)
        waitFor { autoShutterWrites() == listOf(1, 0) }
        native.status = 0x05
        conn.holdAutoShutter(false)
        waitFor { holdLogs().any { it["ok"] == false } }
        native.status = 0
        conn.holdAutoShutter(true)
        waitFor { autoShutterWrites().last() == 0 && autoShutterWrites().size >= 3 }
        Thread.sleep(100) // longer than the retry delay, shorter than the hold
        assertEquals(0, autoShutterWrites().last())
    }

    /** U4: the init's write counts too: a hold ended by Home relies on it. */
    @Test
    fun aFailedAutoShutterWriteInTheInitIsRetried() {
        frames()
        native.failShutterWrites.set(1)
        conn.connect("attach")
        waitFor { log.names().contains("init_commands") }
        assertEquals(false, log.events.first { it.first == "init_commands" }.second["autoShutter"])
        waitFor { autoShutterWrites() == listOf(1) }
        assertEquals("init", holdLogs().single()["reason"])
    }

    @Test
    fun disconnectClearsTheHold() {
        streamingAfterInit()
        conn.holdAutoShutter(true)
        waitFor { autoShutterWrites() == listOf(1, 0) && holdLogs().size == 1 } // the log line follows the write
        conn.onDetached()
        waitFor { host.closes.get() == 1 }
        assertEquals(null, conn.holdLeftMs())
        assertEquals("disconnect", holdLogs().last()["reason"])
        Thread.sleep(400) // no timer write after the unplug
        assertEquals(listOf(1, 0), autoShutterWrites())
    }

    @Test
    fun backgroundClearsTheHold() {
        streamingAfterInit()
        conn.holdAutoShutter(true)
        waitFor { autoShutterWrites() == listOf(1, 0) && holdLogs().size == 1 } // the log line follows the write
        conn.onBackground()
        waitFor { host.closes.get() == 1 }
        assertEquals(null, conn.holdLeftMs())
        assertEquals("background", holdLogs().last()["reason"])
    }

    @Test
    fun holdWhileNotStreamingSendsNothing() {
        conn.holdAutoShutter(true)
        Thread.sleep(100)
        assertEquals(null, conn.holdLeftMs())
        assertTrue(holdLogs().isEmpty())
    }

    /** A connection over a [SimCamera] (device info, properties, cur_vtemp), streaming after init; [body] gets it and its log. */
    private fun withSim(body: (CameraConnection, SimCamera, RecordingLog) -> Unit) {
        val sim = SimCamera()
        val simLog = RecordingLog()
        val simSession = UvcSession(sim, simLog)
        val c = CameraConnection(FakeUsbHost(), simSession, simLog, scope, { settings }, retryDelayMs = 1, switchMaxMs = 200)
        try {
            sim.emit(5)
            c.connect("attach")
            waitFor { c.connState.value == ConnState.Streaming && simLog.names().contains("gain_read") }
            body(c, sim, simLog)
        } finally {
            simSession.close()
        }
    }

    @Test
    fun deviceInfoReadsInfoPropertiesAndVtemp() = withSim { c, _, simLog ->
        val d: DeviceInfo = runBlocking { c.readDeviceInfo(logIt = true) }!!
        assertNotNull(runBlocking { c.readDeviceInfo(logIt = false) }) // Refresh
        assertEquals("EXAMPLE", decodeInfo(2, d.info[2]!!))
        assertEquals("Example_V1.00", decodeInfo(5, d.info[5]!!))
        assertEquals(8, d.info.size)
        assertEquals(1, d.tpd[TPD_GAIN])
        assertEquals(ambientToTu(settings.ambientC), d.tpd[TPD_TU]) // what init sent
        assertEquals(mapOf(0 to 1, 1 to 5, 2 to 90, 6 to 4), d.shutter)
        assertNotNull(d.vtemp)
        val logged = simLog.events.filter { it.first == "device_info" }
        assertEquals(1, logged.size) // the open logs, Refresh does not
        assertEquals("EXAMPLE", logged.single().second["info2"])
    }

    @Test
    fun deviceInfoSendsNoWrites() = withSim { c, sim, simLog ->
        val writesBefore = simLog.events.count { it.first == "cmd" && (it.second["name"] as String).startsWith("set_") }
        val tpdBefore = sim.tpdWrites.size
        runBlocking { c.readDeviceInfo(logIt = true) }
        assertEquals(writesBefore, simLog.events.count { it.first == "cmd" && (it.second["name"] as String).startsWith("set_") })
        assertEquals(tpdBefore, sim.tpdWrites.size)
    }

    @Test
    fun deviceInfoWaitsForARunningGainSwitch() = withSim { c, _, simLog ->
        c.switchGain(Gain.LOW, GAIN_USER)
        waitFor { c.switching.value }
        runBlocking { c.readDeviceInfo(logIt = true) }
        val names = simLog.events.map { if (it.first == "cmd") it.second["name"] else it.first }
        assertTrue(names.indexOf("gain_switch") in 0 until names.indexOf("get_device_info(1)"))
    }

    @Test
    fun deviceInfoIsNullWithoutAStream() {
        assertNull(runBlocking { conn.readDeviceInfo(logIt = true) })
        assertTrue(log.events.none { it.first == "device_info" })
    }
}
