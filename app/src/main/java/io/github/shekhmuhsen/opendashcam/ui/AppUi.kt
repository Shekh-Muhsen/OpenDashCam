package io.github.shekhmuhsen.opendashcam.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION
import android.provider.Settings.canDrawOverlays
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.shekhmuhsen.opendashcam.Lang
import io.github.shekhmuhsen.opendashcam.core.Phrases
import io.github.shekhmuhsen.opendashcam.core.SizeOption
import io.github.shekhmuhsen.opendashcam.core.SizeRules
import io.github.shekhmuhsen.opendashcam.core.formatDistance
import io.github.shekhmuhsen.opendashcam.core.formatSpeed
import io.github.shekhmuhsen.opendashcam.core.formatTime
import io.github.shekhmuhsen.opendashcam.data.K
import io.github.shekhmuhsen.opendashcam.data.PROFILES
import io.github.shekhmuhsen.opendashcam.data.invoke
import io.github.shekhmuhsen.opendashcam.engine.GlEngine
import io.github.shekhmuhsen.opendashcam.floating.EngineView
import io.github.shekhmuhsen.opendashcam.floating.GoogleMaps
import io.github.shekhmuhsen.opendashcam.service.Phase
import io.github.shekhmuhsen.opendashcam.service.RecordingService
import io.github.shekhmuhsen.opendashcam.service.TripBus
import io.github.shekhmuhsen.opendashcam.service.TripUi
import io.github.shekhmuhsen.opendashcam.tr
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

val Amber = Color(0xFFFFC233)
val Rec = Color(0xFFE5484D)
val Ink = Color(0xFF101418)
private val Dark = darkColorScheme(primary = Amber, onPrimary = Ink, background = Ink, surface = Ink, surfaceContainerHighest = Color(0xFF232A31), secondaryContainer = Color(0xFF4A3B12))
private val Light = lightColorScheme(primary = Color(0xFF7A5900), secondaryContainer = Color(0xFFFFDF9E))

enum class Page { DRIVE, MAP, TRIPS, SETTINGS, CHECK, SPORT, UPDATE }

fun granted(context: Context, permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

@Composable
fun AppUi(model: MainViewModel, small: Boolean, startNow: Boolean, goTo: Page?, onStarted: () -> Unit) {
    val prefs by model.settings.flow.collectAsStateWithLifecycle()
    val context = LocalContext.current
    Lang.bangla = prefs(K.language).ifEmpty { LocalConfiguration.current.locales[0].language } == "bn"
    val colors = when (prefs(K.theme)) {
        "LIGHT" -> Light
        "DYNAMIC" -> if (androidx.compose.foundation.isSystemInDarkTheme()) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        else -> Dark
    }
    val window = LocalActivity.current?.window
    val lightBars = colors.background.luminance() > .5f
    SideEffect {
        if (window != null) {
            window.isNavigationBarContrastEnforced = false
            WindowCompat.getInsetsController(window, window.decorView).apply { isAppearanceLightStatusBars = lightBars; isAppearanceLightNavigationBars = lightBars }
        }
    }
    MaterialTheme(colorScheme = colors) {
        Surface(Modifier.fillMaxSize()) {
            val ui by TripBus.ui.collectAsStateWithLifecycle()
            var page by rememberSaveable { mutableStateOf(Page.DRIVE) }
            LaunchedEffect(goTo) { if (goTo != null) { page = goTo; onStarted() } }
            BackHandler(page != Page.DRIVE) { page = Page.DRIVE }
            // While moving, only the driving screen is allowed.
            LaunchedEffect(ui.active && ui.kmh > 10) { if (ui.active && ui.kmh > 10) page = Page.DRIVE }
            key(Lang.bangla) {
                if (small) Preview(model.engine, ui, Modifier.fillMaxSize())
                else when (page) {
                    Page.DRIVE -> DriveScreen(model, ui, startNow, onStarted) { page = it }
                    Page.MAP -> MapScreen(model) { page = Page.DRIVE }
                    Page.TRIPS -> TripsScreen(model) { page = Page.DRIVE }
                    Page.SETTINGS -> SettingsScreen(model, { page = Page.DRIVE }) { page = it }
                    Page.CHECK -> CheckScreen(model) { page = Page.DRIVE }
                    Page.SPORT -> SportScreen(model) { page = Page.DRIVE }
                    Page.UPDATE -> UpdateScreen(model) { page = Page.DRIVE }
                }
            }
        }
    }
}

@Composable
fun Preview(engine: GlEngine, ui: TripUi, modifier: Modifier) {
    val context = LocalContext.current
    key(ui.google) {
        val view = remember { EngineView(context, engine, overlay = !ui.google) }
        LifecycleStartEffect(view) { view.attach(); onStopOrDispose { } }
        AndroidView({ view }, modifier)
    }
}

@Composable
private fun DriveScreen(model: MainViewModel, ui: TripUi, startNow: Boolean, onStarted: () -> Unit, open: (Page) -> Unit) {
    val context = LocalContext.current
    val prefs by model.settings.flow.collectAsStateWithLifecycle()
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { refresh++; onPauseOrDispose { } }
    val camera = remember(refresh) { granted(context, Manifest.permission.CAMERA) }
    val maps = remember(refresh) { GoogleMaps.installed(context) }
    var ask by rememberSaveable { mutableStateOf(false) }
    var openMaps by rememberSaveable { mutableStateOf(false) }
    LifecycleStartEffect(camera) {
        if (camera) model.camera.use("screen", true)
        onStopOrDispose { model.camera.use("screen", false) }
    }
    LaunchedEffect(prefs(K.dual), prefs(K.stabilize)) { model.camera.rebind() }

    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        if (r.resultCode == Activity.RESULT_OK && data != null) { openMaps = true; RecordingService.start(context, data) }
    }
    fun begin() {
        if (!granted(context, Manifest.permission.CAMERA)) { ask = true; return }
        if (prefs(K.mapMode) == "GOOGLE" && maps) {
            val m = context.getSystemService(MediaProjectionManager::class.java)
            // Hides the "single app" choice, which would record without the camera or without Maps.
            consent.launch(if (Build.VERSION.SDK_INT >= 34) m.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay()) else m.createScreenCaptureIntent())
        } else RecordingService.start(context, null)
    }
    LaunchedEffect(startNow) { if (startNow) { onStarted(); if (ui.phase == Phase.IDLE) begin() } }
    LaunchedEffect(openMaps, ui.phase) {
        if (openMaps && ui.phase == Phase.RECORDING) {
            openMaps = false
            delay(800)
            GoogleMaps.open(context, model.navigator.destination?.pos?.let { "${it.lat},${it.lon}" }.orEmpty())
        }
    }
    if (ask || !prefs(K.intro)) PermissionDialog { ask = false; model.settings.set(K.intro, true); refresh++ }

    var touched by remember { mutableLongStateOf(System.currentTimeMillis()) }
    KeepScreen(ui, prefs(K.dim), touched)
    Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {
        awaitEachGesture { awaitFirstDown(false, PointerEventPass.Initial); touched = System.currentTimeMillis() }
    }) {
        val wide = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }
        if (camera) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val shape = when {
                ui.google -> Modifier.fillMaxSize()
                ui.active -> Modifier.aspectRatio(ui.width / ui.height.toFloat(), wide)
                else -> Modifier.aspectRatio(if (wide) 16 / 9f else 9 / 16f, wide)
            }
            Box(shape) {
                Preview(model.engine, ui, Modifier.fillMaxSize())
                if (!ui.google && prefs(K.showMap) && !(ui.active && ui.kmh > 10)) MapHandle(model, !ui.active)
            }
        }
        if (ui.phase == Phase.IDLE) Ready(model, maps, ::begin, open) else Driving(model, ui, open)
    }
}

/** Dims the screen after 30 seconds and brings it back before a turn. */
@Composable
private fun KeepScreen(ui: TripUi, dim: Boolean, touched: Long) {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(ui.active) {
        if (ui.active) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    val turnNear = (ui.nav?.toTurn ?: 1e9) < 300
    val latest by rememberUpdatedState(ui)
    LaunchedEffect(touched, turnNear, ui.active, dim) {
        fun light(v: Float) { window.attributes = window.attributes.apply { screenBrightness = v } }
        light(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
        if (ui.active && dim && !turnNear) { delay(30_000); if (latest.message.isEmpty()) light(0.05f) }
    }
}

/** Drag to move the map, pinch to resize it. */
@Composable
private fun BoxScope.MapHandle(model: MainViewModel, outline: Boolean) {
    val prefs by model.settings.flow.collectAsStateWithLifecycle()
    BoxWithConstraints(Modifier.matchParentSize()) {
        val side = minOf(maxWidth, maxHeight)
        var x by remember { mutableStateOf(prefs(K.mapX)) }
        var y by remember { mutableStateOf(prefs(K.mapY)) }
        var size by remember { mutableStateOf(prefs(K.mapSize)) }
        val w = maxWidth; val h = maxHeight
        Box(
            Modifier.offset(minOf(w * x, w - side * size), minOf(h * y, h - side * size * 1.45f)).size(side * size)
                .then(if (outline) Modifier.border(2.dp, Amber, RoundedCornerShape(4.dp)).background(Ink.copy(alpha = prefs(K.mapAlpha) / 200f)) else Modifier)
                .semantics { contentDescription = tr("Map position", "ম্যাপের জায়গা") }
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        size = (size * zoom).coerceIn(.2f, .8f)
                        x = (x + pan.x / w.toPx()).coerceIn(0f, 1f - side.toPx() * size / w.toPx())
                        y = (y + pan.y / h.toPx()).coerceIn(0f, (1f - side.toPx() * size * 1.45f / h.toPx()).coerceAtLeast(0f))
                        model.settings.set(K.mapX, x); model.settings.set(K.mapY, y); model.settings.set(K.mapSize, size)
                    }
                },
            contentAlignment = Alignment.Center,
        ) { if (outline) Text(tr("Map", "ম্যাপ"), color = Color.White) }
    }
}

@Composable
private fun BoxScope.Ready(model: MainViewModel, maps: Boolean, begin: () -> Unit, open: (Page) -> Unit) {
    val prefs by model.settings.flow.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val s = model.settings
    val speed = prefs(K.speed)
    val mbps = if (prefs(K.highQuality)) SizeRules.HIGH_MBPS
    else SizeRules.mbps(prefs(K.sizeMb), SizeOption.valueOf(prefs(K.sizeOption)), speed, if (prefs(K.better)) 4.0 else 1.33)
    val q = SizeRules.quality(mbps)
    val trips by model.trips.collectAsStateWithLifecycle()
    var warn by remember { mutableStateOf(false) }
    Row(Modifier.align(Alignment.TopStart).safeDrawingPadding().padding(8.dp).horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
        Pill(tr("Recordings", "রেকর্ডিং")) { open(Page.TRIPS) }
        Pill(tr("Map", "ম্যাপ")) { open(Page.MAP) }
        Pill(tr("Check", "পরীক্ষা")) { open(Page.CHECK) }
        if (prefs(K.sport)) Pill(tr("Sport", "স্পোর্ট")) { open(Page.SPORT) }
        Pill(tr("Settings", "সেটিংস")) { open(Page.SETTINGS) }
    }
    Column(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Ink.copy(alpha = .82f)).safeDrawingPadding().padding(12.dp),
        Arrangement.spacedBy(6.dp),
    ) {
        Chips(PROFILES.keys.toList(), prefs(K.profile), { it }) { s.applyProfile(it) }
        Chips(model.camera.slowSpeeds.reversed() + SizeRules.SPEEDS, speed, ::formatSpeed) { s.setSpeed(it) }
        Chips(SizeRules.SIZES, prefs(K.sizeMb).takeUnless { prefs(K.highQuality) }, { "$it MB" }) {
            s.setSize(it); s.set(K.highQuality, false)
            if (it <= 300 && !prefs(K.plateWarned)) { warn = true; s.set(K.plateWarned, true) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
            FilterChip(prefs(K.showMap) && prefs(K.mapMode) == "OPEN", { s.set(K.mapMode, "OPEN"); s.set(K.showMap, !(prefs(K.showMap) && prefs(K.mapMode) == "OPEN")) }, { Text(tr("Open Map", "ওপেন ম্যাপ")) })
            if (maps) FilterChip(prefs(K.mapMode) == "GOOGLE", { s.set(K.mapMode, if (prefs(K.mapMode) == "GOOGLE") "OPEN" else "GOOGLE") }, { Text("Google Maps") })
            FilterChip(prefs(K.windowMode) == "FLOATING", {
                s.set(K.windowMode, if (prefs(K.windowMode) == "FLOATING") "NOTIFICATION" else "FLOATING")
                if (prefs(K.windowMode) != "FLOATING" && !canDrawOverlays(context)) openPage(context, ACTION_MANAGE_OVERLAY_PERMISSION)
            }, { Text(tr("Floating window", "ভাসমান উইন্ডো")) })
            FilterChip(prefs(K.highQuality), { s.set(K.highQuality, !prefs(K.highQuality)) }, { Text(tr("High quality", "উচ্চ মান")) })
        }
        val perHour = SizeRules.mbPerRealHour(mbps, speed)
        Text(
            tr("1 hour = %1\$s MB, %2\$s video, %3\$dp %4\$d fps. Room for %5\$d hours.", "১ ঘণ্টা = %1\$s MB, ভিডিও %2\$s, %3\$dp %4\$d fps। জায়গা আছে %5\$d ঘণ্টার।")
                .format(perHour.roundToInt(), formatTime((3_600_000 / speed).toLong()), q.shortSide, q.fps, SizeRules.hoursLeft(model.store.freeBytes(), mbps, speed).toInt()),
            color = Color.White, fontSize = 13.sp,
        )
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            // Like a camera app: the last recording is next to the button.
            trips.firstOrNull()?.let { last ->
                Box(Modifier.size(76.dp).clip(RoundedCornerShape(16.dp)).border(2.dp, Color.White.copy(.7f), RoundedCornerShape(16.dp))
                    .clickable { open(Page.TRIPS) }.semantics { contentDescription = tr("Last recording", "শেষ রেকর্ডিং") }) { Thumb(last.clips.last(), Modifier.fillMaxSize()) }
            }
            Button(begin, Modifier.weight(1f).heightIn(min = 76.dp), colors = androidx.compose.material3.ButtonDefaults.buttonColors(Rec, Color.White)) {
                Text("REC", fontSize = 26.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
    if (warn) AlertDialog({ warn = false }, { TextButton({ warn = false }) { Text("OK") } },
        text = { Text(tr("Number plates may be unreadable at this size. Choose 600 MB or High quality if you need them.", "এই সাইজে গাড়ির নম্বর প্লেট পড়া নাও যেতে পারে। দরকার হলে 600 MB বা উচ্চ মান বেছে নিন।")) })
}

@Composable
private fun BoxScope.Driving(model: MainViewModel, ui: TripUi, open: (Page) -> Unit) {
    val prefs by model.settings.flow.collectAsStateWithLifecycle()
    val context = LocalContext.current
    fun send(action: String) = RecordingService.send(context, action)
    val moving = ui.kmh > 10
    val big = if (prefs(K.motorcycle)) 112.dp else 92.dp
    Column(Modifier.align(Alignment.TopStart).safeDrawingPadding().padding(12.dp), Arrangement.spacedBy(6.dp)) {
        val label = when (ui.phase) {
            Phase.PAUSED -> "${tr("PAUSED", "বিরতি")} ${formatTime(ui.pausedMs)}"
            Phase.SAVING -> tr("Saving", "সেভ হচ্ছে")
            Phase.STARTING -> tr("Starting", "শুরু হচ্ছে")
            else -> "● REC ${formatTime(ui.recordedMs)}"
        }
        Text(label, Modifier.background(if (ui.paused) Amber else Ink.copy(.75f), RoundedCornerShape(8.dp)).padding(12.dp, 6.dp),
            color = if (ui.paused) Ink else Color.White, fontSize = if (ui.paused) 34.sp else 24.sp, fontWeight = FontWeight.Bold)
        if (!moving) Text("${tr("Recorded", "রেকর্ড")} ${formatTime(ui.recordedMs)} | ${tr("Video", "ভিডিও")} ${formatTime(ui.videoMs)} | ${formatSpeed(ui.speed)}",
            Modifier.background(Ink.copy(.75f)).padding(8.dp, 4.dp), color = Color.White)
        Text(if (prefs(K.mph)) "${(ui.kmh / 1.609344).roundToInt()} mph" else "${ui.kmh.roundToInt()} km/h",
            Modifier.background(Ink.copy(.75f), RoundedCornerShape(8.dp)).padding(12.dp, 2.dp), color = Color.White, fontSize = 44.sp, fontWeight = FontWeight.Bold)
        val nav = ui.nav
        if (nav != null) Text("${Phrases.arrow(nav.turn?.command ?: 1)} ${formatDistance(nav.toTurn)}",
            Modifier.background(Ink.copy(.75f), RoundedCornerShape(8.dp)).padding(12.dp, 6.dp), color = Color.White, fontSize = 30.sp)
        val notes = listOfNotNull(tr("Clip locked", "ক্লিপ লক").takeIf { ui.locked }, tr("High quality", "উচ্চ মান").takeIf { ui.boost || ui.impact }, ui.message.takeIf { it.isNotEmpty() })
        if (notes.isNotEmpty()) Text(notes.joinToString("\n"), Modifier.background(Ink.copy(.75f)).padding(8.dp, 4.dp), color = Amber)
    }
    if (!ui.active) return
    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Ink.copy(.6f)).safeDrawingPadding().padding(12.dp), Arrangement.spacedBy(10.dp)) {
        if (!moving) {
            if (ui.google) {
                Text(tr("Start navigation in Maps, press Home so Maps gets small, then tap the OpenDashCam notification.",
                    "ম্যাপসে নেভিগেশন শুরু করুন, হোম চাপুন যেন ম্যাপস ছোট হয়, তারপর OpenDashCam নোটিফিকেশনে চাপুন।"), color = Color.White)
                Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                    Pill(tr("Open Maps", "ম্যাপস খুলুন")) { GoogleMaps.open(context, "") }
                    Pill(tr("Small Maps did not appear", "ছোট ম্যাপস আসেনি")) { GoogleMaps.pipSettings(context) }
                }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                Pill(tr("Photo", "ছবি")) { send(RecordingService.PHOTO) }
                Pill(tr("Save last 30 s", "শেষ ৩০ সেকেন্ড রাখুন")) { send(RecordingService.LAST30) }
                Pill(if (ui.boost) tr("Boost off", "বুস্ট বন্ধ") else tr("Boost 5 min", "৫ মিনিট বুস্ট")) { send(RecordingService.BOOST) }
                Pill(if (ui.mic) tr("Mic off", "মাইক বন্ধ") else tr("Mic on", "মাইক চালু")) { send(RecordingService.MUTE) }
                Pill(tr("Speed", "গতি") + " " + formatSpeed(ui.speed)) {
                    val list = SizeRules.SPEEDS
                    model.settings.setSpeed(list[(list.indexOf(prefs(K.speed)) + 1) % list.size])
                }
                if (!ui.google) Pill(tr("Destination", "গন্তব্য")) { open(Page.MAP) }
                Pill(tr("Screen off", "স্ক্রিন বন্ধ")) { screenOff(context) }
            }
        }
        BoxWithConstraints {
            val pause = @Composable { m: Modifier -> BigButton(if (ui.paused) tr("Resume", "আবার শুরু") else tr("Pause", "বিরতি"), Amber, Ink, big, m) { send(RecordingService.TOGGLE) } }
            val stop = @Composable { m: Modifier -> StopButton(big, m) { send(RecordingService.STOP) } }
            val mark = @Composable { m: Modifier -> BigButton(tr("Highlight", "হাইলাইট"), Color(0xFF2F7DF6), Color.White, big, m) { send(RecordingService.HIGHLIGHT) } }
            val lock = @Composable { m: Modifier -> BigButton(tr("Lock clip", "ক্লিপ লক"), Color(0xFF3A444E), Color.White, big, m) { send(RecordingService.LOCK) } }
            // Pause and Stop are kept in opposite corners to prevent mistakes.
            if (maxWidth > 560.dp) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(14.dp)) { val m = Modifier.weight(1f); pause(m); mark(m); lock(m); stop(m) }
            else Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) { pause(Modifier.weight(1f)); mark(Modifier.weight(1f)) }
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) { lock(Modifier.weight(1f)); stop(Modifier.weight(1f)) }
            }
        }
    }
}

/** Android has no public way to switch the screen off, so a black page with the lowest brightness is used. */
private fun screenOff(context: Context) = context.startActivity(Intent(context, BlackScreen::class.java))

@Composable
private fun BigButton(text: String, back: Color, front: Color, height: Dp, modifier: Modifier, onClick: () -> Unit) = Button(
    onClick, modifier.heightIn(min = height), shape = RoundedCornerShape(20.dp),
    colors = androidx.compose.material3.ButtonDefaults.buttonColors(back, front),
) { Text(text, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center) }

/** Needs a two second hold. */
@Composable
private fun StopButton(height: Dp, modifier: Modifier, onStop: () -> Unit) {
    var held by remember { mutableStateOf(false) }
    val stop by rememberUpdatedState(onStop)
    Box(
        modifier.heightIn(min = height).clip(RoundedCornerShape(20.dp)).background(if (held) Color(0xFF8E1F24) else Rec)
            .semantics { contentDescription = tr("Stop", "থামান"); onClick { stop(); true } }
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    held = true
                    if (withTimeoutOrNull(2_000) { tryAwaitRelease() } == null) stop()
                    held = false
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(if (held) tr("Keep holding", "চেপে রাখুন") else tr("Stop\nhold 2 s", "থামান\n২ সেকেন্ড চাপুন"),
            Modifier.padding(8.dp), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    }
}

@Composable
fun Pill(text: String, onClick: () -> Unit) = OutlinedButton(onClick, Modifier.heightIn(min = 52.dp),
    colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(Ink.copy(.75f), Color.White)) { Text(text) }

@Composable
fun <T> Chips(items: List<T>, selected: T?, label: (T) -> String, onSelect: (T) -> Unit) =
    Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
        items.forEach { item -> FilterChip(item == selected, { onSelect(item) }, { Text(label(item), fontSize = 16.sp) }, Modifier.heightIn(min = 48.dp)) }
    }

@Composable
fun PageFrame(title: String, back: () -> Unit, content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).safeDrawingPadding().padding(16.dp), Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(back, Modifier.heightIn(min = 48.dp)) { Text("←  " + tr("Back", "ফিরে যান")) }
            Text(title, style = MaterialTheme.typography.headlineSmall)
        }
        content()
    }

fun openPage(context: Context, action: String, own: Boolean = true) {
    try {
        context.startActivity(if (own) Intent(action, "package:${context.packageName}".toUri()) else Intent(action))
    } catch (_: android.content.ActivityNotFoundException) {
        context.startActivity(Intent(android.provider.Settings.ACTION_SETTINGS))
    }
}

/** Says why each permission is needed before Android asks. */
@Composable
fun PermissionDialog(done: () -> Unit) {
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { done() }
    AlertDialog(
        onDismissRequest = done,
        confirmButton = {
            Button({
                ask.launch(buildList {
                    add(Manifest.permission.CAMERA); add(Manifest.permission.RECORD_AUDIO)
                    add(Manifest.permission.ACCESS_FINE_LOCATION); add(Manifest.permission.ACCESS_COARSE_LOCATION)
                    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                }.toTypedArray())
            }) { Text(tr("Continue", "এগিয়ে যান")) }
        },
        title = { Text(tr("What OpenDashCam needs", "OpenDashCam যা চায়")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                Text(tr("Camera: to record the road.", "ক্যামেরা: রাস্তা রেকর্ড করতে।"))
                Text(tr("Microphone: for sound at 1x. You can refuse and record without sound.", "মাইক্রোফোন: 1x গতিতে শব্দের জন্য। না দিলে শব্দ ছাড়া রেকর্ড হবে।"))
                Text(tr("Location: for speed, map and directions. It stays on your phone.", "অবস্থান: গতি, ম্যাপ ও পথনির্দেশের জন্য। এটি আপনার ফোনেই থাকে।"))
                Text(tr("Notifications: to control recording from outside the app.", "নোটিফিকেশন: অ্যাপের বাইরে থেকে রেকর্ড নিয়ন্ত্রণ করতে।"))
                Text(tr("Set up while parked. Do not use the phone while driving.", "গাড়ি থামিয়ে সেটআপ করুন। চালানোর সময় ফোন ব্যবহার করবেন না।"), color = MaterialTheme.colorScheme.primary)
            }
        },
    )
}
