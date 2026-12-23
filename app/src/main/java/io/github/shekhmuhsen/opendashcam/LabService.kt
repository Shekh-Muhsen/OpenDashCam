package io.github.shekhmuhsen.opendashcam

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.media.projection.MediaProjectionManager
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Runs the camera, the screen recording and the floating window without needing any activity. */
class LabService : LifecycleService() {
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private var recorder: ScreenRecorder? = null
    private var file: File? = null
    private var clock = PausableClock()
    private var floating: FloatingWindow? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_START -> if (recorder == null) start(intent)
            ACTION_TOGGLE -> toggle()
            ACTION_STOP -> finish(R.string.notif_saved)
        }
        if (recorder == null && LabState.ui.value.phase != Phase.SAVING) stopSelf()
        return START_NOT_STICKY
    }

    private fun start(intent: Intent) {
        val consent = IntentCompat.getParcelableExtra(intent, EXTRA_CONSENT, Intent::class.java) ?: return
        val layout = Layout.valueOf(intent.getStringExtra(EXTRA_LAYOUT) ?: Layout.CAMERA_FULL.name)
        createChannel()
        try {
            // The service must be in the foreground with the right types before the projection is opened.
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, notification(Phase.RECORDING),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
            val projection = getSystemService(MediaProjectionManager::class.java)
                .getMediaProjection(android.app.Activity.RESULT_OK, consent) ?: error("No screen capture session")
            val target = VideoStore.newFile(this)
            file = target
            recorder = ScreenRecorder(
                this, projection, target,
                onEndedBySystem = {
                    LabState.log("Android ended the screen capture (phone locked or status bar chip)")
                    finish(R.string.notif_ended)
                },
                onError = { LabState.log(it); finish(R.string.notif_failed) },
            ).also { it.start() }
        } catch (e: Exception) {
            LabState.log("Recording could not start", e)
            recorder?.finish()
            recorder = null
            file?.delete()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            notifyResult(R.string.notif_failed)
            return
        }
        clock = PausableClock().apply { start(now()) }
        LabState.ui.update { it.copy(phase = Phase.RECORDING, layout = layout, elapsedMs = 0) }
        LabState.log("Recording started, layout $layout")
        CameraHub.bind(this, this)
        lifecycleScope.launch {
            while (isActive && recorder != null) {
                LabState.ui.update { it.copy(elapsedMs = clock.elapsed(now())) }
                floating?.update(LabState.ui.value)
                delay(500)
            }
        }
        lifecycleScope.launch { LabState.activityVisible.collect { if (it) floating?.hide() else showFloating() } }
    }

    private fun showFloating() {
        if (recorder == null) return
        if (!Settings.canDrawOverlays(this)) {
            LabState.log("Floating window not allowed; using notification controls")
            return
        }
        try {
            val window = floating ?: FloatingWindow(
                this,
                onPauseResume = ::toggle,
                onStop = { finish(R.string.notif_saved) },
                onOpenApp = { startActivity(openAppIntent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
            ).also { floating = it }
            window.update(LabState.ui.value)
            window.show()
            LabState.log("Floating window shown")
        } catch (e: RuntimeException) {
            LabState.log("Floating window failed; recording continues", e)
        }
    }

    private fun toggle() {
        val r = recorder ?: return
        val pausing = LabState.ui.value.phase == Phase.RECORDING
        try {
            if (pausing) { r.pause(); clock.pause(now()) } else { r.resume(); clock.start(now()) }
        } catch (e: IllegalStateException) {
            LabState.log("Pause or resume failed", e)
            return
        }
        val phase = if (pausing) Phase.PAUSED else Phase.RECORDING
        LabState.ui.update { it.copy(phase = phase, elapsedMs = clock.elapsed(now())) }
        LabState.log(if (pausing) "Paused" else "Resumed")
        floating?.update(LabState.ui.value)
        notifications.notify(NOTIFICATION_ID, notification(phase))
    }

    private fun finish(message: Int) {
        val r = recorder ?: return
        val source = file
        recorder = null
        clock.pause(now())
        LabState.ui.update { it.copy(phase = Phase.SAVING, elapsedMs = clock.elapsed(now())) }
        floating?.hide()
        floating = null
        val usable = r.finish()
        lifecycleScope.launch {
            val saved = usable && source != null && withContext(Dispatchers.IO) {
                try {
                    val bytes = source.length()
                    VideoStore.publish(applicationContext, source)
                    LabState.log("Saved ${source.name}, ${bytes / 1_000_000} MB, ${formatTime(clock.elapsed(now()))}")
                    true
                } catch (e: Exception) {
                    LabState.log("Copy to Movies failed; the video is kept at ${source.path}", e)
                    false
                }
            }
            LabState.ui.update { it.copy(phase = Phase.IDLE) }
            ServiceCompat.stopForeground(this@LabService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            notifyResult(if (saved) message else R.string.notif_failed)
            stopSelf()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        LabState.log("Screen changed: ${newConfig.screenWidthDp} x ${newConfig.screenHeightDp} dp")
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        LabState.log("App swiped from recents; service still running")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        floating?.hide()
        if (recorder?.finish() == true) LabState.log("Service destroyed; the video is kept at ${file?.path}")
        recorder = null
        LabState.ui.update { it.copy(phase = Phase.IDLE) }
        super.onDestroy()
    }

    private fun now() = SystemClock.elapsedRealtime()

    private fun openAppIntent() = Intent(this, MainActivity::class.java)

    private fun createChannel() = notifications.createNotificationChannel(
        NotificationChannel(CHANNEL, getString(R.string.channel), NotificationManager.IMPORTANCE_DEFAULT)
            .apply { setSound(null, null) },
    )

    private fun openAppPending() =
        PendingIntent.getActivity(this, 0, openAppIntent(), PendingIntent.FLAG_IMMUTABLE)

    private fun notification(phase: Phase): Notification {
        fun action(label: Int, name: String, code: Int) = NotificationCompat.Action(
            0, getString(label),
            PendingIntent.getService(
                this, code, Intent(this, LabService::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        val paused = phase == Phase.PAUSED
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(if (paused) R.string.paused else R.string.rec, "").trim())
            .setContentText(getString(R.string.notif_return))
            .setContentIntent(openAppPending())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(action(if (paused) R.string.resume else R.string.pause, ACTION_TOGGLE, 1))
            .addAction(action(R.string.stop, ACTION_STOP, 2))
            .build()
    }

    private fun notifyResult(message: Int) = notifications.notify(
        RESULT_ID,
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(message))
            .setContentIntent(openAppPending())
            .setAutoCancel(true)
            .build(),
    )

    companion object {
        private const val CHANNEL = "recording"
        private const val NOTIFICATION_ID = 1
        private const val RESULT_ID = 2
        private const val ACTION_START = "start"
        private const val ACTION_TOGGLE = "toggle"
        private const val ACTION_STOP = "stop"
        private const val EXTRA_CONSENT = "consent"
        private const val EXTRA_LAYOUT = "layout"

        fun startIntent(context: Context, consent: Intent, layout: Layout): Intent =
            Intent(context, LabService::class.java).setAction(ACTION_START)
                .putExtra(EXTRA_CONSENT, consent).putExtra(EXTRA_LAYOUT, layout.name)

        fun toggleIntent(context: Context): Intent = Intent(context, LabService::class.java).setAction(ACTION_TOGGLE)
        fun stopIntent(context: Context): Intent = Intent(context, LabService::class.java).setAction(ACTION_STOP)
    }
}
