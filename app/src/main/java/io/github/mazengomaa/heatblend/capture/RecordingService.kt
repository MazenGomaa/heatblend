package io.github.mazengomaa.heatblend.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.ServiceCompat
import io.github.mazengomaa.heatblend.CameraRuntime
import io.github.mazengomaa.heatblend.MainActivity

/**
 * Keeps the process in the foreground while a video records ("while a video is recording, a foreground service
 * keeps the stream and recording running"), so the camera stream and the recorder go on with the app in the background
 * or the screen off. It does no work itself: the camera link and the [Recorder] live in [CameraRuntime].
 *
 * Started (plain startService, the app is on screen then) when a recording starts and stopped when it ends; types
 * `connectedDevice` (the USB camera) plus `microphone` when the recording has sound. The ongoing notification "Recording
 * thermal video" opens the app; its Stop action ends the recording. Without POST_NOTIFICATIONS (Android 13+) the
 * notification is hidden but the service still runs. A refused start (SecurityException) is logged as
 * `record_service` and tried again without the phone camera, then without the microphone (P-I6: one refused type must not
 * cost the USB camera its service); with all refused the recording goes on, but may end when the app is in the background.
 * Started again while running when Blend comes on mid-recording: the types then grow by the camera.
 */
class RecordingService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val rt = CameraRuntime.get(this)
        if (intent?.action == ACTION_STOP) {
            rt.log.event("record_stop_requested", mapOf("source" to "notification"))
            rt.recorder.stop(Recorder.USER)
            return START_NOT_STICKY
        }
        val audio = intent?.getBooleanExtra(EXTRA_AUDIO, false) == true
        val camera = intent?.getBooleanExtra(EXTRA_CAMERA, false) == true
        val ok = startWithFallback(audio, camera) { a, c ->
            try {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), serviceTypes(a, c))
                rt.log.event("record_service", mapOf("ok" to true, "audio" to a, "camera" to c))
                true
            } catch (e: Exception) {
                rt.log.event("record_service", mapOf("ok" to false, "audio" to a, "camera" to c, "error" to e.toString()))
                false
            }
        }
        if (!ok) stopSelf()
        return START_NOT_STICKY // after a process death there is no recording to keep alive
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Video recording", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, RecordingService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("Recording thermal video")
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    companion object {
        private const val CHANNEL = "recording"
        private const val NOTIFICATION_ID = 260
        private const val ACTION_STOP = "io.github.mazengomaa.heatblend.STOP_RECORDING"
        private const val EXTRA_AUDIO = "audio"
        private const val EXTRA_CAMERA = "camera"

        /**
         * Starts the service for a recording that has just started ([audio]: it records the microphone; [camera]: Blend
         * is on and CAMERA is granted, so the phone camera must keep running in the background).
         */
        fun start(ctx: Context, audio: Boolean, camera: Boolean) {
            ctx.startService(
                Intent(ctx, RecordingService::class.java).putExtra(EXTRA_AUDIO, audio).putExtra(EXTRA_CAMERA, camera),
            )
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, RecordingService::class.java))
        }
    }
}

/** The foreground service types for a recording: the USB camera, plus the microphone and the phone camera (Blend) when used. */
internal fun serviceTypes(audio: Boolean, camera: Boolean): Int =
    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
        (if (audio) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0) or
        (if (camera) ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA else 0)

/** Tries [start] (audio, camera) with every type wanted, then without the camera, then with neither; true once one is taken. */
internal fun startWithFallback(audio: Boolean, camera: Boolean, start: (Boolean, Boolean) -> Boolean): Boolean =
    linkedSetOf(audio to camera, audio to false, false to false).any { (a, c) -> start(a, c) }
