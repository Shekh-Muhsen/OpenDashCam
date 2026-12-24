package io.github.shekhmuhsen.opendashcam.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings.canDrawOverlays
import android.util.Log
import android.view.Display
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import io.github.shekhmuhsen.opendashcam.MainActivity
import io.github.shekhmuhsen.opendashcam.R
import io.github.shekhmuhsen.opendashcam.auto.VoiceCommands
import io.github.shekhmuhsen.opendashcam.core.GeoPos
import io.github.shekhmuhsen.opendashcam.core.ImpactDetector
import io.github.shekhmuhsen.opendashcam.core.SizeOption
import io.github.shekhmuhsen.opendashcam.core.SizeRules
import io.github.shekhmuhsen.opendashcam.core.VlogRules
import io.github.shekhmuhsen.opendashcam.core.formatTime
import io.github.shekhmuhsen.opendashcam.data.Clip
import io.github.shekhmuhsen.opendashcam.data.ClipStore
import io.github.shekhmuhsen.opendashcam.data.Event
import io.github.shekhmuhsen.opendashcam.data.K
import io.github.shekhmuhsen.opendashcam.data.Settings
import io.github.shekhmuhsen.opendashcam.data.TrackPoint
import io.github.shekhmuhsen.opendashcam.data.Trip
import io.github.shekhmuhsen.opendashcam.data.TripDao
import io.github.shekhmuhsen.opendashcam.engine.AudioInput
import io.github.shekhmuhsen.opendashcam.engine.CameraHub
import io.github.shekhmuhsen.opendashcam.engine.ClipEncoder
import io.github.shekhmuhsen.opendashcam.engine.GlEngine
import io.github.shekhmuhsen.opendashcam.engine.MapImage
import io.github.shekhmuhsen.opendashcam.engine.Overlay
import io.github.shekhmuhsen.opendashcam.engine.Source
import io.github.shekhmuhsen.opendashcam.engine.VideoSpec
import io.github.shekhmuhsen.opendashcam.floating.Command
import io.github.shekhmuhsen.opendashcam.floating.FloatingWindow
import io.github.shekhmuhsen.opendashcam.floating.FrontApp
import io.github.shekhmuhsen.opendashcam.nav.Navigator
import io.github.shekhmuhsen.opendashcam.nav.OfflineFirstSearch
import io.github.shekhmuhsen.opendashcam.tr
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Runs a whole trip without needing any screen. Everything that changes the recording (speed, size, pause, impact)
 * changes [want]; [reconcile] then replaces the running clip between two frames.
 */
@AndroidEntryPoint
class RecordingService : LifecycleService(), LocationListener, SensorEventListener {
    @Inject lateinit var settings: Settings
    @Inject lateinit var dao: TripDao
    @Inject lateinit var store: ClipStore
    @Inject lateinit var engine: GlEngine
    @Inject lateinit var camera: CameraHub
    @Inject lateinit var navigator: Navigator
    @Inject lateinit var search: OfflineFirstSearch
    @Inject lateinit var voice: VoiceCommands

    private data class Want(val speed: Float, val mbps: Double, val high: Boolean, val source: Source)
    private class Live(val encoder: ClipEncoder, val want: Want) {
        @Volatile var locked = false
        @Volatile var highlight = false
    }

    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private val sounds by lazy { Sounds(this) }
    private val map by lazy { MapImage(this, settings) }
    private val overlay by lazy { Overlay(settings, map) }
    private val front by lazy { FrontApp(this) }
    private val change = Mutex()
    private val ui get() = TripBus.ui.value
    private fun edit(f: (TripUi) -> TripUi) = TripBus.ui.update(f)
    private fun now() = SystemClock.elapsedRealtime()
    private fun has(permission: String) = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private var trip = Trip(startedAt = 0)
    private var running = false
    private var google = false
    private var pausedAt = 0L
    private var pausedTotal = 0L
    private var autoPaused = false
    private var interrupted = false
    private var muted = false
    private var cameraOnly = false
    private var privateApp = false
    private var boostUntil = 0L
    private var impactUntil = 0L
    private var remindAt = 0L
    private var stillSince = 0L
    private var hasMoved = false
    private var gpsAt = 0L
    private var gpsWarned = false
    private var heatWarned = false
    private var storageWarned = false
    private var cameraReleased = false
    private var factor = 1.0
    private var doneReal = 0L
    private var doneVideo = 0L
    private var ratio = 16 / 9.0
    private var portrait = true
    private var vlog = VlogRules()
    private var impact = ImpactDetector(false)
    private var lastPoint: Location? = null
    private var lastPointSaved = 0L
    private var streetAt = 0L
    private var previousClip = 0L

    @Volatile private var live: Live? = null
    private var audio: AudioInput? = null
    private var projection: MediaProjection? = null
    private var screenDisplay: VirtualDisplay? = null
    private var window: FloatingWindow? = null
    private var session: MediaSession? = null
    private var wake: PowerManager.WakeLock? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val action = intent?.action
        if (action == START) { if (!running) begin(intent) } else if (running) when (action) {
            TOGGLE -> if (ui.paused) resume() else pause(false)
            STOP -> end()
            LOCK -> lock()
            HIGHLIGHT -> highlight()
            PHOTO -> photo()
            BOOST -> { boostUntil = if (boostUntil > now()) 0 else now() + 300_000; reconcile(); sounds.play(Cue.DONE) }
            LAST30 -> saveLast30()
            MUTE -> { muted = !muted; reconcile(true) }
            CAMERA_ONLY -> { cameraOnly = !cameraOnly; reconcile() }
            IMPACT -> onImpact()
        }
        if (!running && ui.phase != Phase.SAVING) stopSelf()
        return START_NOT_STICKY
    }

    // ---- trip

    private fun begin(intent: Intent) {
        val consent = IntentCompat.getParcelableExtra(intent, CONSENT, Intent::class.java)
        google = consent != null
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, tr("Recording", "রেকর্ডিং"), NotificationManager.IMPORTANCE_LOW))
        try {
            var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            if (has(Manifest.permission.RECORD_AUDIO)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (has(Manifest.permission.ACCESS_FINE_LOCATION)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            if (google) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            ServiceCompat.startForeground(this, NOTE, notification(), types)
            setShape()
            if (consent != null) openScreen(consent)
        } catch (e: Exception) {
            Log.e("OpenDashCam", "Recording could not start", e)
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            result(tr("Recording could not start", "রেকর্ড শুরু করা যায়নি"))
            return
        }
        running = true
        impact = ImpactDetector(settings[K.motorcycle])
        stillSince = now(); gpsAt = now()
        TripBus.ui.value = TripUi(phase = Phase.STARTING, google = google, freeBytes = store.freeBytes())
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenDashCam:trip").apply { acquire(24 * 3_600_000L) }
        camera.use("trip", true)
        camera.setSlowMotion(settings[K.speed])
        startAudio(); startSensors(); startMediaButtons()
        lifecycleScope.launch {
            trip = Trip(startedAt = System.currentTimeMillis()).let { it.copy(id = dao.add(it)) }
            store.makeRoom()
            sounds.play(Cue.START)
            edit { it.copy(phase = Phase.RECORDING) }
            reconcile()
            Log.i("OpenDashCam", "Recording started")
            launch { TripBus.screenVisible.collect { updateWindow() } }
            launch { settings.flow.drop(1).collect { camera.setSlowMotion(settings[K.speed]); reconcile() } }
            launch { navigator.route.collect { map.setRoute(it) } }
            while (running) { tick(); delay(500) }
        }
    }

    private fun setShape() {
        val wm = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        portrait = wm.height() >= wm.width()
        ratio = if (google) max(wm.height(), wm.width()) / min(wm.height(), wm.width()).toDouble() else 16 / 9.0
        engine.rotation = rotation()
    }

    private fun rotation() = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).rotation

    private fun end() {
        if (!running) return
        running = false
        edit { it.copy(phase = Phase.SAVING) }
        window?.hide(); window = null
        lifecycleScope.launch {
            withContext(NonCancellable) {
                swap(null)
                val u = ui
                dao.update(trip.copy(endedAt = System.currentTimeMillis(), meters = u.meters, topKmh = u.topKmh, movingMs = max(1, u.recordedMs + u.pausedMs)))
            }
            release()
            sounds.play(Cue.DONE)
            Log.i("OpenDashCam", "Trip saved real ${ui.recordedMs} video ${ui.videoMs}")
            val saved = tr("Recording saved", "রেকর্ডিং সেভ হয়েছে") + "  " + formatTime(ui.videoMs)
            result(saved, history = true)
            Toast.makeText(this@RecordingService, saved, Toast.LENGTH_LONG).show()
            TripBus.ui.value = TripUi()
            ServiceCompat.stopForeground(this@RecordingService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun release() {
        audio?.stop(); audio = null
        voice.stop()
        getSystemService(LocationManager::class.java).removeUpdates(this)
        getSystemService(SensorManager::class.java).unregisterListener(this)
        session?.release(); session = null
        closeScreen()
        engine.setOverlay(null)
        map.close()
        camera.setSlowMotion(1f)
        camera.use("trip", false)
        wake?.let { if (it.isHeld) it.release() }; wake = null
    }

    override fun onDestroy() {
        window?.hide()
        if (running) {
            // The clip on disk stays playable up to the last second and is added to the gallery at the next start.
            running = false
            release()
            TripBus.ui.value = TripUi()
        }
        super.onDestroy()
    }

    // ---- clips

    private fun want(): Want? {
        if (!running || pausedAt != 0L || interrupted) return null
        val t = now()
        val high = t < impactUntil || t < boostUntil || settings[K.highQuality]
        val speed = when {
            t < impactUntil -> 1f
            settings[K.vlog] -> vlog.speed(t, settings[K.vlogRoadSpeed])
            else -> settings[K.speed]
        }
        val mbps = if (high) SizeRules.HIGH_MBPS else SizeRules.mbps(
            settings[K.sizeMb], SizeOption.valueOf(settings[K.sizeOption]), speed, if (settings[K.better]) 4.0 else 1.33)
        val source = if (google && projection != null && !cameraOnly && !privateApp) Source.SCREEN else Source.CAMERA
        return Want(speed, mbps, high, source)
    }

    private fun reconcile(force: Boolean = false) {
        lifecycleScope.launch { change.withLock { val w = want(); if (force || w != live?.want) swapLocked(w) } }
    }

    private suspend fun swap(w: Want?) = change.withLock { swapLocked(w) }

    private suspend fun swapLocked(w: Want?) {
        val next = if (w == null) null else try {
            withContext(Dispatchers.IO) { Live(ClipEncoder(store.newFile(), spec(w)), w) }
        } catch (e: Exception) {
            Log.e("OpenDashCam", "Encoder could not start", e)
            sounds.play(Cue.ERROR)
            edit { it.copy(message = tr("The video encoder failed", "ভিডিও এনকোডার কাজ করছে না")) }
            return
        }
        if (w != null) engine.source = w.source
        val old = CompletableDeferred<ClipEncoder?>()
        engine.swapClip(next?.encoder) { old.complete(it) }
        old.await()
        val previous = live
        live = next
        if (w != null && next != null) edit {
            it.copy(speed = w.speed, mbps = w.mbps, screenSource = w.source == Source.SCREEN, locked = false,
                width = next.encoder.spec.width, height = next.encoder.spec.height, message = "")
        }
        previous?.let { finish(it) }
        if (w != null) lifecycleScope.launch {
            if (!store.makeRoom() && !storageWarned) {
                storageWarned = true; sounds.play(Cue.ERROR)
                edit { it.copy(message = tr("Storage is full of locked clips", "লক করা ক্লিপে স্টোরেজ ভরে গেছে")) }
            }
        }
    }

    private fun spec(w: Want): VideoSpec {
        val sound = w.speed == 1f && settings[K.audio] && !muted && has(Manifest.permission.RECORD_AUDIO)
        val q = SizeRules.quality(w.mbps)
        val short = q.shortSide / 8 * 8
        val long = (short * ratio / 8).roundToInt() * 8
        val bps = (w.mbps * 1e6 * (if (w.high) 1.0 else factor) - if (sound) SizeRules.AUDIO_BPS else 0).toInt()
        return VideoSpec(if (portrait) short else long, if (portrait) long else short, q.fps, max(100_000, bps), sound, w.speed, settings[K.codec])
    }

    private suspend fun finish(l: Live) {
        val saved = withContext(Dispatchers.IO) { l.encoder.finish() }
        val real = l.encoder.realNanos / 1_000_000
        val video = l.encoder.lastPtsUs / 1000 + 1000 / l.encoder.spec.fps
        doneReal += real
        if (!saved) { Log.w("OpenDashCam", "Clip had no pictures"); return }
        doneVideo += video
        val bytes = l.encoder.file.length()
        if (!l.want.high && video > 20_000) factor = SizeRules.correct(factor, l.want.mbps * 1e6 / 8 * video / 1000, bytes.toDouble())
        previousClip = dao.add(Clip(tripId = trip.id, path = l.encoder.file.path, startedAt = l.encoder.createdAt, realMs = real, videoMs = video,
            speed = l.want.speed, bytes = bytes, locked = l.locked, highlight = l.highlight))
        Log.i("OpenDashCam", "Clip saved ${l.encoder.file.name} speed ${l.want.speed} real $real video $video bytes $bytes ${l.encoder.spec.width}x${l.encoder.spec.height}")
    }

    // ---- actions

    private fun pause(automatic: Boolean) {
        if (pausedAt != 0L) return
        pausedAt = now(); autoPaused = automatic; remindAt = 0
        edit { it.copy(phase = Phase.PAUSED) }
        screenDisplay?.surface = null
        reconcile(); event("pause"); sounds.play(Cue.PAUSE); refresh()
        Log.i("OpenDashCam", "Paused")
    }

    private fun resume() {
        if (pausedAt == 0L) return
        pausedTotal += now() - pausedAt; pausedAt = 0; stillSince = now()
        if (cameraReleased) { cameraReleased = false; camera.use("trip", true) }
        if (projection != null) screenDisplay?.surface = screenSurface
        edit { it.copy(phase = Phase.RECORDING) }
        reconcile(); event("resume"); sounds.play(Cue.RESUME); refresh()
        Log.i("OpenDashCam", "Resumed")
    }

    private fun lock() {
        val l = live
        if (l != null) { l.locked = true; edit { it.copy(locked = true) } } else lifecycleScope.launch { dao.lock(previousClip, true) }
        sounds.play(Cue.DONE)
    }

    private fun highlight() {
        live?.highlight = true
        vlog.mark(now()); event("highlight"); reconcile(); sounds.play(Cue.DONE)
    }

    private fun saveLast30() {
        live?.locked = true
        if (engine.clipNanos() < 30_000_000_000L) lifecycleScope.launch { dao.lock(previousClip, true) }
        edit { it.copy(locked = true) }; sounds.play(Cue.DONE)
    }

    private fun onImpact() {
        Log.i("OpenDashCam", "Impact")
        if (pausedAt != 0L) resume()
        live?.locked = true
        lockNext = true
        lifecycleScope.launch { if (engine.clipNanos() < 15_000_000_000L) dao.lock(previousClip, true) }
        impactUntil = now() + 60_000
        event("impact"); reconcile(true); sounds.play(Cue.DONE)
    }

    private var lockNext = false

    private fun event(kind: String) {
        val p = ui.position
        val id = trip.id
        lifecycleScope.launch { dao.add(Event(tripId = id, at = System.currentTimeMillis(), kind = kind, lat = p?.lat, lon = p?.lon)) }
    }

    private fun photo() {
        val u = ui
        val stamp = settings[K.photoStamp]
        engine.photo { shot ->
            if (shot == null) { sounds.play(Cue.ERROR); return@photo }
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    val picture = if (stamp) stamp(shot, u) else shot
                    store.publish("ODC_${System.currentTimeMillis()}.jpg", "image/jpeg") { picture.compress(Bitmap.CompressFormat.JPEG, 94, it) }
                    sounds.play(Cue.DONE)
                } catch (e: Exception) { Log.e("OpenDashCam", "Photo not saved", e); sounds.play(Cue.ERROR) }
            }
        }
    }

    private fun stamp(source: Bitmap, u: TripUi): Bitmap {
        val copy = source.copy(Bitmap.Config.ARGB_8888, true)
        val size = min(copy.width, copy.height) / 24f
        Canvas(copy).drawText("${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(Date())}  ${u.kmh.roundToInt()} km/h", size, copy.height - size,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = size; setShadowLayer(size / 6, 0f, 0f, Color.BLACK) })
        return copy
    }

    // ---- twice a second

    private fun tick() {
        val t = now()
        val clipReal = engine.clipNanos() / 1_000_000
        val l = live
        if (l != null && lockNext) { l.locked = true; lockNext = t < impactUntil }
        if (settings[K.vlog] && (audio?.loudness ?: 0.0) > 3) vlog.mark(t)

        // The camera or screen can stop at any time (call, other app). Save the clip and go on when pictures return.
        val silent = (System.nanoTime() - engine.lastFrameNanos) / 1_000_000
        if (!interrupted && pausedAt == 0L && l != null && clipReal > 4_000 && (silent > 3_000 || l.encoder.failed)) {
            Log.w("OpenDashCam", "Pictures stopped; clip saved")
            interrupted = !l.encoder.failed
            reconcile(true); sounds.play(Cue.ERROR)
            edit { it.copy(message = tr("Camera is used by another app. Recording resumes by itself.", "অন্য অ্যাপ ক্যামেরা ব্যবহার করছে। রেকর্ড নিজে আবার শুরু হবে।")) }
            result(tr("Recording interrupted. Tap to open.", "রেকর্ড থেমেছে। খুলতে চাপুন।"))
        } else if (interrupted && silent < 1_000) { interrupted = false; sounds.play(Cue.RESUME); reconcile() }

        if (google) privateApp = settings[K.privacyCapture] && !TripBus.screenVisible.value && front.isPrivate()
        if (l != null && clipReal > settings[K.loopMinutes] * 60_000L) reconcile(true) else if (want() != l?.want) reconcile()

        engine.rotation = rotation()
        pauseRules(t)
        watch(t)
        val battery = getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        edit {
            it.copy(
                recordedMs = doneReal + clipReal,
                videoMs = doneVideo + (l?.let { c -> (clipReal / c.want.speed).toLong() } ?: 0),
                pausedMs = if (pausedAt != 0L) t - pausedAt else pausedTotal,
                battery = battery, freeBytes = store.freeBytes(), gps = t - gpsAt < 5_000 && it.position != null,
                mic = audio?.working == true && !muted && settings[K.audio], boost = t < boostUntil, impact = t < impactUntil,
            )
        }
        engine.setOverlay(overlay.draw(ui, settings[K.showMap] && !ui.screenSource && !google))
        window?.update(ui)
    }

    private fun pauseRules(t: Long) {
        val moving = ui.kmh > 10
        if (ui.kmh > 3) { stillSince = t; if (moving) hasMoved = true }
        val still = t - stillSince
        if (pausedAt != 0L) {
            if (t - pausedAt > 120_000 && !cameraReleased && !google) { cameraReleased = true; camera.use("trip", false) }
            if (autoPaused && ui.kmh > 5) resume()
            else if (moving) {
                if (remindAt == 0L) remindAt = t + 30_000 else if (t > remindAt) {
                    sounds.play(Cue.REMIND)
                    if (settings[K.autoResume]) resume() else remindAt = t + 30_000
                }
            } else remindAt = 0
        } else {
            val limit = when {
                settings[K.profile] == "Dashcam" -> 0
                settings[K.vlog] && settings[K.autoPauseSec] == 0 -> 20
                else -> settings[K.autoPauseSec]
            }
            if (limit > 0 && hasMoved && still > limit * 1000L) pause(true)
        }
        val park = settings[K.autoStopMin]
        if (park > 0 && hasMoved && still > park * 60_000L) end()
    }

    private fun watch(t: Long) {
        if (has(Manifest.permission.ACCESS_FINE_LOCATION)) {
            if (t - gpsAt > 60_000 && !gpsWarned) { gpsWarned = true; sounds.play(Cue.ERROR); edit { it.copy(message = tr("GPS is lost", "জিপিএস পাওয়া যাচ্ছে না"), kmh = 0.0) } }
            if (t - gpsAt < 5_000 && gpsWarned) { gpsWarned = false; edit { it.copy(message = "") } }
        }
        val hot = getSystemService(PowerManager::class.java).currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
        if (hot && !heatWarned) { sounds.play(Cue.ERROR); edit { it.copy(message = tr("The phone is too hot", "ফোন বেশি গরম হয়ে গেছে")) } }
        heatWarned = hot
    }

    // ---- floating window and notification

    private fun updateWindow() {
        val show = running && !TripBus.screenVisible.value && settings[K.windowMode] == "FLOATING" && canDrawOverlays(this)
        if (!show) { window?.hide(); window = null; return }
        if (window != null) return
        try {
            window = FloatingWindow(this, engine, settings, google) { command ->
                when (command) {
                    Command.TOGGLE -> if (ui.paused) resume() else pause(false)
                    Command.STOP -> end()
                    Command.LOCK -> lock()
                    Command.HIGHLIGHT -> highlight()
                    Command.MUTE -> { muted = !muted; reconcile(true) }
                    Command.CAMERA_ONLY -> { cameraOnly = !cameraOnly; reconcile() }
                    Command.OPEN -> startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }.also { it.update(ui); it.show(ui.width, ui.height) }
            Log.i("OpenDashCam", "Floating window shown")
        } catch (e: RuntimeException) { Log.e("OpenDashCam", "Floating window failed; recording continues", e) }
    }

    private fun refresh() = notifications.notify(NOTE, notification())

    private fun openApp(history: Boolean = false) = PendingIntent.getActivity(this, if (history) 1 else 0,
        Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_HISTORY, history), PendingIntent.FLAG_IMMUTABLE)

    private fun notification(): Notification {
        fun action(label: String, name: String, code: Int) = NotificationCompat.Action(0, label,
            PendingIntent.getService(this, code, intent(this, name), PendingIntent.FLAG_IMMUTABLE))
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (ui.paused) tr("Paused", "বিরতি") else tr("Recording", "রেকর্ড হচ্ছে"))
            .setContentText(if (google) tr("Tap to return to the camera", "ক্যামেরায় ফিরতে চাপুন") else tr("Tap to open", "খুলতে চাপুন"))
            .setContentIntent(openApp()).setOngoing(true).setOnlyAlertOnce(true).setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(action(if (ui.paused) tr("Resume", "আবার শুরু") else tr("Pause", "বিরতি"), TOGGLE, 1))
            .addAction(action(tr("Highlight", "হাইলাইট"), HIGHLIGHT, 2)).addAction(action(tr("Stop", "থামান"), STOP, 3)).build()
    }

    private fun result(text: String, history: Boolean = false) = notifications.notify(RESULT, NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(getString(R.string.app_name)).setContentText(text).setContentIntent(openApp(history)).setAutoCancel(true).build())

    // ---- screen capture for Google Maps mode

    private var screenSurface: android.view.Surface? = null

    private fun openScreen(consent: Intent) {
        val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(android.app.Activity.RESULT_OK, consent) ?: error("No screen session")
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                if (projection == null) return
                Log.i("OpenDashCam", "Android ended the screen capture; continuing with the camera")
                closeScreen()
                edit { it.copy(message = tr("Screen capture ended. Recording the camera only.", "স্ক্রিন রেকর্ড শেষ। শুধু ক্যামেরা রেকর্ড হচ্ছে।")) }
                sounds.play(Cue.ERROR); reconcile()
            }
        }, Handler(Looper.getMainLooper()))
        projection = p
        val short = 1080; val long = (short * ratio / 8).roundToInt() * 8
        val w = if (portrait) short else long; val h = if (portrait) long else short
        screenSurface = engine.screenSurface(w, h)
        screenDisplay = p.createVirtualDisplay("OpenDashCam", w, h, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, screenSurface, null, null)
    }

    private fun closeScreen() {
        val p = projection ?: return
        projection = null
        screenDisplay?.release(); screenDisplay = null
        engine.source = Source.CAMERA
        engine.releaseScreen(); screenSurface = null
        p.stop()
    }

    // ---- inputs

    private fun startAudio() {
        if (!has(Manifest.permission.RECORD_AUDIO)) return
        if (settings[K.voiceCommands]) lifecycleScope.launch(Dispatchers.IO) { voice.start() }
        if (!settings[K.audio] && !settings[K.voiceCommands] && !settings[K.vlog]) return
        audio = AudioInput { pcm, size, nanos ->
            live?.encoder?.feedAudio(pcm, size, nanos)
            if (settings[K.voiceCommands]) voice.hear(pcm, size)?.let { said -> lifecycleScope.launch { obey(said) } }
        }.also { it.start() }
    }

    private fun obey(said: String) {
        Log.i("OpenDashCam", "Heard: $said")
        when (said) {
            "pause" -> pause(false)
            "resume" -> resume()
            "lock video" -> lock()
            "highlight" -> highlight()
            "take photo" -> photo()
            "stop recording" -> end()
        }
    }

    @SuppressLint("MissingPermission")
    private fun startSensors() {
        val sm = getSystemService(SensorManager::class.java)
        sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        val lm = getSystemService(LocationManager::class.java)
        if (has(Manifest.permission.ACCESS_FINE_LOCATION) && LocationManager.GPS_PROVIDER in lm.allProviders) {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0f, this, Looper.getMainLooper())
        }
    }

    private fun startMediaButtons() {
        session = MediaSession(this, "OpenDashCam").apply {
            setPlaybackState(PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY_PAUSE).setState(PlaybackState.STATE_PLAYING, 0, 1f).build())
            setCallback(object : MediaSession.Callback() {
                private val main = Handler(Looper.getMainLooper())
                private val single = Runnable { highlight() }
                private var last = 0L
                override fun onMediaButtonEvent(event: Intent): Boolean {
                    val key = IntentCompat.getParcelableExtra(event, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java) ?: return false
                    if (key.action != KeyEvent.ACTION_DOWN || key.repeatCount > 0) return true
                    if (key.keyCode == KeyEvent.KEYCODE_MEDIA_NEXT || now() - last < 600) {
                        main.removeCallbacks(single); last = 0
                        if (ui.paused) resume() else pause(false)
                    } else { last = now(); main.postDelayed(single, 600) }
                    return true
                }
            })
            isActive = true
        }
    }

    override fun onSensorChanged(e: SensorEvent) {
        if (impact.sample(e.timestamp / 1_000_000, e.values[0], e.values[1], e.values[2])) onImpact()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onLocationChanged(l: Location) {
        if (!running) return
        gpsAt = now()
        val kmh = if (l.hasSpeed()) l.speed * 3.6 else 0.0
        val p = GeoPos(l.latitude, l.longitude)
        val before = lastPoint
        val step = if (before != null && l.accuracy < 30 && kmh > 1.5) before.distanceTo(l).toDouble() else 0.0
        if (before == null || step > 0) lastPoint = l
        if (before != null && l.time > before.time && (before.speed - l.speed) / ((l.time - before.time) / 1000f) > 4.5f) event("brake")
        val heading = if (l.hasBearing() && kmh > 4) l.bearing else ui.heading
        val nav = try { navigator.update(p, kmh / 3.6, heading) } catch (e: RuntimeException) { Log.w("OpenDashCam", "Navigation failed; recording continues", e); null }
        edit {
            it.copy(kmh = kmh, position = p, heading = heading, altitude = if (l.hasAltitude()) l.altitude else null,
                meters = it.meters + step, topKmh = max(it.topKmh, kmh), nav = nav)
        }
        if (settings[K.showMap] && !google) map.move(p, heading)
        val t = now()
        if (t - lastPointSaved > 3_000 && trip.id != 0L) {
            lastPointSaved = t
            val id = trip.id
            lifecycleScope.launch { dao.add(TrackPoint(tripId = id, at = System.currentTimeMillis(), lat = p.lat, lon = p.lon, kmh = kmh.toFloat())) }
        }
        if (t - streetAt > 20_000 && !google) { streetAt = t; lifecycleScope.launch { val s = search.street(p); edit { it.copy(street = s) } } }
    }

    override fun onProviderDisabled(provider: String) = Unit
    override fun onProviderEnabled(provider: String) = Unit

    companion object {
        const val START = "start"; const val TOGGLE = "toggle"; const val STOP = "stop"; const val LOCK = "lock"; const val HIGHLIGHT = "highlight"
        const val PHOTO = "photo"; const val BOOST = "boost"; const val LAST30 = "last30"; const val MUTE = "mute"; const val CAMERA_ONLY = "cameraOnly"
        const val IMPACT = "impact"
        private const val CONSENT = "consent"
        private const val CHANNEL = "trip"
        private const val NOTE = 1
        private const val RESULT = 2

        fun intent(context: Context, action: String): Intent = Intent(context, RecordingService::class.java).setAction(action)
        fun start(context: Context, consent: Intent?) = ContextCompat.startForegroundService(context, intent(context, START).putExtra(CONSENT, consent))
        fun send(context: Context, action: String) { if (TripBus.ui.value.active) context.startService(intent(context, action)) }
    }
}
