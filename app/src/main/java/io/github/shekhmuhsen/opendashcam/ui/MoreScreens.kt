package io.github.shekhmuhsen.opendashcam.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.shekhmuhsen.opendashcam.auto.Updates
import io.github.shekhmuhsen.opendashcam.core.SizeOption
import io.github.shekhmuhsen.opendashcam.core.SportMeter
import io.github.shekhmuhsen.opendashcam.core.formatSpeed
import io.github.shekhmuhsen.opendashcam.data.K
import io.github.shekhmuhsen.opendashcam.data.Key
import io.github.shekhmuhsen.opendashcam.data.invoke
import io.github.shekhmuhsen.opendashcam.engine.Codecs
import io.github.shekhmuhsen.opendashcam.floating.FrontApp
import io.github.shekhmuhsen.opendashcam.floating.GoogleMaps
import io.github.shekhmuhsen.opendashcam.service.Phase
import io.github.shekhmuhsen.opendashcam.service.TripBus
import io.github.shekhmuhsen.opendashcam.tr
import io.github.shekhmuhsen.opendashcam.vlog.YouTube
import java.util.Locale
import kotlin.math.max
import kotlin.math.sqrt

@Composable
private fun Head(text: String) { HorizontalDivider(); Text(text, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary) }

@Composable
private fun Toggle(model: MainViewModel, key: Key<Boolean>, text: String, note: String = "", onChange: (Boolean) -> Unit = {}) {
    val prefs by model.settings.flow.collectAsStateWithLifecycle()
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).toggleable(prefs(key), role = Role.Switch) { model.settings.set(key, it); onChange(it) }, verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.foundation.layout.Column(Modifier.weight(1f)) { Text(text); if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodySmall) }
        Switch(prefs(key), null)
    }
}

@Composable
private fun <T> Pick(model: MainViewModel, key: Key<T>, text: String, options: List<Pair<T, String>>) {
    val prefs by model.settings.flow.collectAsStateWithLifecycle()
    Text(text)
    Chips(options.map { it.first }, prefs(key), { v -> options.first { it.first == v }.second }) { model.settings.set(key, it) }
}

@Composable
private fun Field(model: MainViewModel, key: Key<String>, text: String) {
    val prefs by model.settings.flow.collectAsStateWithLifecycle()
    var value by remember { mutableStateOf(prefs(key)) }
    OutlinedTextField(value, { value = it; model.settings.set(key, it.trim()) }, Modifier.fillMaxWidth(), label = { Text(text) }, singleLine = true)
}

@SuppressLint("MissingPermission")
@Composable
fun SettingsScreen(model: MainViewModel, back: () -> Unit, open: (Page) -> Unit) = PageFrame(tr("Settings", "সেটিংস"), back) {
    val context = LocalContext.current
    val prefs by model.settings.flow.collectAsStateWithLifecycle()
    val job by model.job.collectAsStateWithLifecycle()
    fun seconds(vararg s: Int) = s.map { it to if (it == 0) tr("Off", "বন্ধ") else if (it < 60) "$it s" else "${it / 60} min" }
    fun percent(vararg p: Int) = p.map { it to "$it%" }

    Pick(model, K.language, tr("Language", "ভাষা"), listOf("" to tr("Phone", "ফোন"), "en" to "English", "bn" to "বাংলা"))
    Pill(tr("App updates", "অ্যাপের আপডেট")) { open(Page.UPDATE) }
    Pick(model, K.theme, tr("Colors", "রং"), listOf("DARK" to tr("Dark", "গাঢ়"), "LIGHT" to tr("Light", "হালকা"), "DYNAMIC" to tr("From wallpaper", "ওয়ালপেপার থেকে")))
    Toggle(model, K.motorcycle, tr("Motorcycle", "মোটরসাইকেল"), tr("Bigger buttons, impact detection that ignores bumps, and motorcycle routes", "বড় বোতাম, ঝাঁকুনি বাদ দিয়ে দুর্ঘটনা শনাক্ত, মোটরসাইকেলের পথ")) { if (it) model.settings.set(K.stabilize, true) }
    Toggle(model, K.mph, tr("Use mph", "mph ব্যবহার করুন"))

    Head(tr("Video", "ভিডিও"))
    Pick(model, K.sizeOption, tr("File size rule", "ফাইল সাইজের নিয়ম"), listOf(SizeOption.DIVIDE.name to tr("Divide by speed", "গতি দিয়ে ভাগ"), SizeOption.MAXIMUM.name to tr("Maximum size", "সর্বোচ্চ সাইজ")))
    Pick(model, K.better, tr("Quality limit for Maximum size", "সর্বোচ্চ সাইজের মান"), listOf(false to tr("Small 720p", "ছোট 720p"), true to tr("Better 1080p", "ভালো 1080p")))
    Pick(model, K.codec, tr("Video format", "ভিডিও ফরম্যাট"), Codecs.available().map { it to it })
    Toggle(model, K.audio, tr("Record sound at 1x", "1x গতিতে শব্দ রেকর্ড"))
    Toggle(model, K.stabilize, tr("Stabilization, if the camera has it", "ক্যামেরায় থাকলে স্থিরতা"))
    if (model.camera.dualSupported) Pick(model, K.dual, tr("Front and back camera", "সামনের ও পেছনের ক্যামেরা"), listOf("OFF" to tr("Off", "বন্ধ"), "PIP" to tr("Small picture", "ছোট ছবি"), "SIDE" to tr("Side by side", "পাশাপাশি")))
    Toggle(model, K.vlog, tr("Vlog mode", "ভ্লগ মোড"), tr("1x for highlights and speech, fast on a plain road, pause when stopped", "হাইলাইট ও কথায় 1x, ফাঁকা রাস্তায় দ্রুত, থামলে বিরতি"))
    Pick(model, K.vlogRoadSpeed, tr("Vlog speed on a plain road", "ফাঁকা রাস্তায় ভ্লগের গতি"), listOf(2f, 3f, 5f, 8f, 10f).map { it to formatSpeed(it) })

    Head(tr("Storage", "স্টোরেজ"))
    Pick(model, K.loopMinutes, tr("Clip length", "ক্লিপের দৈর্ঘ্য"), listOf(1, 3, 5, 10).map { it to "$it min" })
    Pick(model, K.storageGb, tr("Storage limit. The oldest unlocked clips are deleted first.", "স্টোরেজ সীমা। পুরোনো আনলক ক্লিপ আগে মোছে।"), listOf(2, 5, 10, 20, 50, 100).map { it to "$it GB" })
    if (model.store.hasSdCard()) Toggle(model, K.sdCard, tr("Save on SD card", "এসডি কার্ডে সেভ"))
    Toggle(model, K.shrinkOld, tr("Shrink clips older than a week while charging", "চার্জের সময় এক সপ্তাহের পুরোনো ক্লিপ ছোট করুন"), tr("Loses detail such as number plates. The original is deleted only after the new file is checked.", "নম্বর প্লেটের মতো খুঁটিনাটি হারাতে পারে। নতুন ফাইল যাচাইয়ের পরই মূলটি মোছে।"))

    Head(tr("Text on the video", "ভিডিওর লেখা"))
    Pick(model, K.overlayGraphics, tr("Style", "ধরন"), listOf(true to tr("Graphics", "গ্রাফিক্স"), false to tr("Text", "লেখা")))
    val off = prefs(K.overlayOff).split(',').filter { it.isNotEmpty() }
    listOf("date" to tr("Date and time", "তারিখ ও সময়"), "rec" to "REC", "speed" to tr("Speed", "গতি"), "altitude" to tr("Altitude", "উচ্চতা"), "distance" to tr("Distance", "দূরত্ব"),
        "storage" to tr("Storage left", "বাকি স্টোরেজ"), "battery" to tr("Battery", "ব্যাটারি"), "recspeed" to tr("Recording speed", "রেকর্ডের গতি"), "mic" to tr("Microphone", "মাইক"), "gps" to "GPS").chunked(5).forEach { part ->
        Row(Modifier.fillMaxWidth()) {
            androidx.compose.foundation.layout.FlowRow { part.forEach { (id, label) ->
                androidx.compose.material3.FilterChip(id !in off, { model.settings.set(K.overlayOff, (if (id in off) off - id else off + id).joinToString(",")) }, { Text(label) })
            } }
        }
    }
    Pick(model, K.mapAlpha, tr("Map visibility", "ম্যাপের স্পষ্টতা"), percent(40, 60, 75, 90, 100))
    Toggle(model, K.voiceDirections, tr("Spoken directions", "কথায় পথনির্দেশ"), tr("Bangla needs a Bangla voice in the phone's text-to-speech settings.", "বাংলার জন্য ফোনের টেক্সট-টু-স্পিচে বাংলা ভয়েস লাগবে।"))

    Head(tr("While driving", "চালানোর সময়"))
    Pick(model, K.windowMode, tr("Outside the app", "অ্যাপের বাইরে"), listOf("FLOATING" to tr("Floating window", "ভাসমান উইন্ডো"), "PIP" to "PiP", "NOTIFICATION" to tr("Notification", "নোটিফিকেশন")))
    if (!Settings.canDrawOverlays(context)) Pill(tr("Allow the floating window", "ভাসমান উইন্ডোর অনুমতি দিন")) { openPage(context, Settings.ACTION_MANAGE_OVERLAY_PERMISSION) }
    Pick(model, K.floatAlpha, tr("Floating window visibility", "ভাসমান উইন্ডোর স্পষ্টতা"), percent(50, 70, 85, 100))
    Toggle(model, K.dim, tr("Dim the screen after 30 seconds", "৩০ সেকেন্ড পর স্ক্রিন কমান"))
    Toggle(model, K.autoResume, tr("Resume a forgotten pause while moving", "ভুলে যাওয়া বিরতি চলতে শুরু করলে শেষ করুন"), tr("Off: only a sound reminder", "বন্ধ থাকলে শুধু শব্দে মনে করাবে"))
    Pick(model, K.autoPauseSec, tr("Pause when stopped (never in the Dashcam profile)", "থামলে বিরতি (Dashcam প্রোফাইলে নয়)"), seconds(0, 20, 60, 180))
    Pick(model, K.autoStopMin, tr("Stop after parking", "পার্ক করার পর থামান"), listOf(0, 5, 10, 20, 30).map { it to if (it == 0) tr("Off", "বন্ধ") else "$it min" })
    Toggle(model, K.photoStamp, tr("Date and speed on photos", "ছবিতে তারিখ ও গতি"))
    if (model.voice.installed) Toggle(model, K.voiceCommands, tr("English voice commands", "ইংরেজি ভয়েস কমান্ড"), "pause, resume, lock video, highlight, take photo, stop recording")
    else Pill(tr("Get offline English voice commands (40 MB)", "অফলাইন ইংরেজি ভয়েস কমান্ড নিন (40 MB)")) { model.work(tr("Voice commands", "ভয়েস কমান্ড")) { p -> model.voice.install(p); model.settings.set(K.voiceCommands, true); null } }
    if (job.isNotEmpty()) Text(job)

    Head(tr("Start reminder", "শুরুর রিমাইন্ডার"))
    Text(tr("Android does not let apps open the camera by themselves, so you get a notification to tap.", "অ্যান্ড্রয়েড অ্যাপকে নিজে ক্যামেরা খুলতে দেয় না, তাই চাপার জন্য নোটিফিকেশন আসে।"), style = MaterialTheme.typography.bodySmall)
    Toggle(model, K.autoStartCharging, tr("When charging starts (may take some minutes)", "চার্জ শুরু হলে (কয়েক মিনিট লাগতে পারে)"))
    var devices by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    fun list() { devices = context.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty().map { it.address to (it.name ?: it.address) } }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) list() }
    LaunchedEffect(Unit) { if (granted(context, Manifest.permission.BLUETOOTH_CONNECT)) list() }
    if (devices.isEmpty()) Pill(tr("Choose the car's Bluetooth", "গাড়ির ব্লুটুথ বাছুন")) { ask.launch(Manifest.permission.BLUETOOTH_CONNECT) }
    else Pick(model, K.autoStartDevice, tr("When this Bluetooth device connects", "এই ব্লুটুথ সংযুক্ত হলে"), listOf("" to tr("Off", "বন্ধ")) + devices)

    if (GoogleMaps.installed(context)) {
        Head("Google Maps")
        Toggle(model, K.privacyCapture, tr("Privacy: record only the camera when another app is open", "গোপনীয়তা: অন্য অ্যাপ খুললে শুধু ক্যামেরা রেকর্ড"), tr("Off records everything on the screen, including messages and notifications.", "বন্ধ থাকলে মেসেজ ও নোটিফিকেশনসহ স্ক্রিনের সব রেকর্ড হয়।"))
        if (prefs(K.privacyCapture) && !FrontApp.allowed(context)) {
            Text(tr("Privacy needs \"Usage access\" to know which app is open. Without it, the whole screen is recorded.", "কোন অ্যাপ খোলা তা জানতে \"Usage access\" লাগে। না দিলে পুরো স্ক্রিন রেকর্ড হয়।"), color = Rec)
            Pill(tr("Open Usage access", "Usage access খুলুন")) { openPage(context, Settings.ACTION_USAGE_ACCESS_SETTINGS, false) }
        }
        Pill(tr("Allow small Maps window", "ছোট ম্যাপস উইন্ডোর অনুমতি")) { GoogleMaps.pipSettings(context) }
    }

    Head("YouTube")
    Text(tr("Sharing to the YouTube app always works. For automatic uploads you need your own free Google Cloud project: enable YouTube Data API v3, create an OAuth client of type \"TVs and Limited Input devices\", and add yourself as a test user. Google limits uploads per day and keeps videos from unverified projects private. Test sign-ins end after 7 days.",
        "ইউটিউব অ্যাপে শেয়ার সব সময় কাজ করে। নিজে আপলোডের জন্য আপনার নিজের ফ্রি Google Cloud প্রজেক্ট লাগবে: YouTube Data API v3 চালু করুন, \"TVs and Limited Input devices\" ধরনের OAuth client বানান এবং নিজেকে test user করুন। দৈনিক আপলোডের সীমা আছে, যাচাই না করা প্রজেক্টের ভিডিও প্রাইভেট থাকে। টেস্ট সাইন-ইন ৭ দিন পর শেষ হয়।"), style = MaterialTheme.typography.bodySmall)
    Field(model, K.youtubeId, "Client ID"); Field(model, K.youtubeSecret, "Client secret")
    if (prefs(K.youtubeToken).isNotEmpty()) Pill(tr("Sign out", "সাইন আউট")) { model.settings.set(K.youtubeToken, "") }
    else if (prefs(K.youtubeId).isNotEmpty()) Pill(tr("Sign in", "সাইন ইন")) {
        model.work("YouTube") { p ->
            val code = YouTube.begin(model.settings)
            p("${code.url}  →  ${code.user}")
            context.startActivity(Intent(Intent.ACTION_VIEW, code.url.toUri()))
            YouTube.waitForSignIn(model.settings, code); null
        }
    }

    Head(tr("Advanced", "অ্যাডভান্সড"))
    Toggle(model, K.sport, tr("Sport tools", "স্পোর্ট টুল"), tr("Approximate G-force, acceleration and braking", "আনুমানিক জি-ফোর্স, ত্বরণ ও ব্রেকিং"))
    Field(model, K.mapStyle, tr("Map style (day)", "ম্যাপ স্টাইল (দিন)")); Field(model, K.mapStyleNight, tr("Map style (night)", "ম্যাপ স্টাইল (রাত)")); Field(model, K.routeData, tr("Routing data address", "পথের ডেটার ঠিকানা"))
    Pill(tr("Ready to drive check", "চালানোর আগে পরীক্ষা")) { open(Page.CHECK) }
    Text("OpenDashCam ${context.packageManager.getPackageInfo(context.packageName, 0).versionName}\nGPL-3.0 · © OpenStreetMap contributors · OpenFreeMap · BRouter · GeoNames (CC BY 4.0)", style = MaterialTheme.typography.bodySmall)
}

@Composable
fun UpdateScreen(model: MainViewModel, back: () -> Unit) = PageFrame(tr("App updates", "অ্যাপের আপডেট"), back) {
    val context = LocalContext.current
    val job by model.job.collectAsStateWithLifecycle()
    val update by model.update.collectAsStateWithLifecycle()
    val ui by TripBus.ui.collectAsStateWithLifecycle()
    var allowed by remember { mutableStateOf(Updates.allowed(context)) }
    LifecycleResumeEffect(Unit) { allowed = Updates.allowed(context); onPauseOrDispose { } }
    Text(tr("Installed version", "ইনস্টল করা সংস্করণ") + " ${Updates.installed(context)}", fontSize = 18.sp)
    if (!Updates.supported) {
        Text(tr("This is a test build. It does not update itself. Install the release app from GitHub to get updates.", "এটি টেস্ট অ্যাপ, নিজে আপডেট হয় না। আপডেট পেতে GitHub থেকে রিলিজ অ্যাপ ইনস্টল করুন।"))
        return@PageFrame
    }
    Toggle(model, K.autoUpdate, tr("Update automatically", "নিজে নিজে আপডেট"), tr("Asks GitHub once a day. Downloads on Wi-Fi and installs when you are not recording or using the app.", "দিনে একবার GitHub-এ দেখে। ওয়াই-ফাইয়ে ডাউনলোড করে, রেকর্ড বা ব্যবহার না চললে ইনস্টল করে।"))
    if (!allowed) {
        Text(tr("Android needs your permission once so that OpenDashCam can install its own updates. Without it, you only get a notification.", "OpenDashCam যেন নিজের আপডেট ইনস্টল করতে পারে, সেজন্য একবার অনুমতি লাগে। না দিলে শুধু নোটিফিকেশন আসবে।"))
        Pill(tr("Allow updates", "আপডেটের অনুমতি দিন")) { openPage(context, Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES) }
    }
    val name = tr("Update", "আপডেট")
    var newest by remember { mutableStateOf(false) }
    Pill(tr("Check for updates", "আপডেট আছে কি না দেখুন")) {
        model.work(name) { p ->
            p(tr("checking", "দেখা হচ্ছে"))
            val found = Updates.find(context)
            model.update.value = found
            if (found == null) newest = true
            null
        }
    }
    val found = update
    if (found != null) {
        Text(tr("Version %s is available", "সংস্করণ %s পাওয়া যাচ্ছে").format(found.version), fontSize = 18.sp)
        if (ui.phase != Phase.IDLE) Text(tr("Stop the recording first.", "আগে রেকর্ড থামান।"))
        else if (allowed) Button({ model.work(name) { p ->
            Updates.install(context, found, { if (TripBus.ui.value.phase != Phase.IDLE) throw java.io.IOException(tr("Stop the recording first.", "আগে রেকর্ড থামান।")) }, p); null
        } }, Modifier.heightIn(min = 52.dp)) { Text(tr("Update now (%d MB)", "এখনই আপডেট (%d MB)").format(found.megabytes)) }
    }
    if (newest && found == null) Text(tr("You have the newest version.", "আপনার কাছে সর্বশেষ সংস্করণ আছে।"))
    else if (job.isNotEmpty() && job != "$name: ${tr("done", "শেষ")}") Text(job) // "done" after a check would sound like an installed update
}

@SuppressLint("BatteryLife")
@Composable
fun CheckScreen(model: MainViewModel, back: () -> Unit) = PageFrame(tr("Ready to drive", "চালানোর জন্য প্রস্তুত"), back) {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { refresh++; onPauseOrDispose { } }
    val battery = context.getSystemService(BatteryManager::class.java)
    val level = remember(refresh) { battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) }
    val free = remember(refresh) { model.store.freeBytes() / 1_000_000_000 }
    val gps = remember(refresh) { context.getSystemService(LocationManager::class.java).isProviderEnabled(LocationManager.GPS_PROVIDER) }
    val unlimited = remember(refresh) { context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName) }

    @Composable fun line(ok: Boolean, good: String, bad: String, fix: String = "", action: () -> Unit = {}) {
        Text((if (ok) "✓  " else "!  ") + if (ok) good else bad, color = if (ok) MaterialTheme.colorScheme.onSurface else Rec, fontSize = 18.sp)
        if (!ok && fix.isNotEmpty()) Pill(fix, action)
    }
    val details = { openPage(context, Settings.ACTION_APPLICATION_DETAILS_SETTINGS) }
    val fix = tr("Fix", "ঠিক করুন")
    line(remember(refresh) { granted(context, Manifest.permission.CAMERA) }, tr("Camera allowed", "ক্যামেরা চালু"), tr("Camera not allowed", "ক্যামেরার অনুমতি নেই"), fix, details)
    line(remember(refresh) { granted(context, Manifest.permission.RECORD_AUDIO) }, tr("Microphone allowed", "মাইক চালু"), tr("No microphone: videos have no sound", "মাইক নেই: ভিডিওতে শব্দ থাকবে না"), fix, details)
    line(remember(refresh) { granted(context, Manifest.permission.ACCESS_FINE_LOCATION) }, tr("Location allowed", "অবস্থান চালু"), tr("No location: no speed or map", "অবস্থান নেই: গতি বা ম্যাপ থাকবে না"), fix, details)
    line(gps, tr("GPS is on", "জিপিএস চালু"), tr("GPS is off", "জিপিএস বন্ধ"), fix) { openPage(context, Settings.ACTION_LOCATION_SOURCE_SETTINGS, false) }
    line(remember(refresh) { Settings.canDrawOverlays(context) }, tr("Floating window allowed", "ভাসমান উইন্ডো চালু"), tr("Floating window not allowed", "ভাসমান উইন্ডোর অনুমতি নেই"), fix) { openPage(context, Settings.ACTION_MANAGE_OVERLAY_PERMISSION) }
    if (Build.VERSION.SDK_INT >= 33) line(remember(refresh) { granted(context, Manifest.permission.POST_NOTIFICATIONS) }, tr("Notifications allowed", "নোটিফিকেশন চালু"), tr("Notifications not allowed", "নোটিফিকেশনের অনুমতি নেই"), fix, details)
    line(level >= 30 || battery.isCharging, "${tr("Battery", "ব্যাটারি")} $level%", "${tr("Battery low", "ব্যাটারি কম")}: $level%")
    line(battery.isCharging, tr("Charger connected", "চার্জার সংযুক্ত"), tr("Charger not connected. Long trips need one.", "চার্জার সংযুক্ত নেই। লম্বা যাত্রায় লাগবে।"))
    line(free >= 2, "$free GB ${tr("free", "ফাঁকা")}", "${tr("Storage nearly full", "স্টোরেজ প্রায় ভরা")}: $free GB")
    line(unlimited, tr("Battery saving is off for this app", "এই অ্যাপে ব্যাটারি সেভিং বন্ধ"), tr("Battery saving may stop recording", "ব্যাটারি সেভিং রেকর্ড থামাতে পারে"), fix) { openPage(context, Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS) }
    Head(tr("Check yourself", "নিজে দেখুন"))
    Text(tr("The mount is tight. The lens is clean. The road is in the picture and the phone does not block your view.", "হোল্ডার শক্ত। লেন্স পরিষ্কার। ছবিতে রাস্তা দেখা যায় এবং ফোন আপনার দৃষ্টি আটকায় না।"))
    val guide = when (Build.MANUFACTURER.lowercase(Locale.ROOT)) {
        "xiaomi", "redmi", "poco" -> tr("Xiaomi: app details > Autostart on, and Battery saver > No restrictions.", "Xiaomi: অ্যাপের তথ্য > Autostart চালু, Battery saver > No restrictions।")
        "samsung" -> tr("Samsung: Settings > Battery > Background usage limits > Never sleeping apps > add OpenDashCam.", "Samsung: Settings > Battery > Background usage limits > Never sleeping apps-এ OpenDashCam যোগ করুন।")
        "oppo", "realme", "oneplus" -> tr("Oppo and Realme: app details > Battery usage > allow background activity and auto launch.", "Oppo ও Realme: অ্যাপের তথ্য > Battery usage > background activity ও auto launch চালু করুন।")
        "vivo", "iqoo" -> tr("Vivo: Settings > Battery > Background power consumption > allow OpenDashCam.", "Vivo: Settings > Battery > Background power consumption-এ OpenDashCam চালু করুন।")
        else -> ""
    }
    if (guide.isNotEmpty()) { Text(guide); Pill(tr("App details", "অ্যাপের তথ্য"), details) }
}

@Composable
fun SportScreen(model: MainViewModel, back: () -> Unit) = PageFrame(tr("Sport", "স্পোর্ট"), back) {
    val context = LocalContext.current
    val ui by TripBus.ui.collectAsStateWithLifecycle()
    val prefs by model.settings.flow.collectAsStateWithLifecycle()
    val meter = remember { SportMeter() }
    var zero by remember { mutableStateOf<FloatArray?>(null) }
    var g by remember { mutableStateOf(0.0) }
    var peak by remember { mutableStateOf(0.0) }
    var average by remember { mutableStateOf(0.0) }
    var calibrate by remember { mutableStateOf(true) }
    DisposableEffect(Unit) {
        val sm = context.getSystemService(SensorManager::class.java)
        val listener = object : SensorEventListener {
            private var sum = FloatArray(3); private var n = 0; private var shown = 0
            private val smooth = FloatArray(3)
            override fun onSensorChanged(e: SensorEvent) {
                if (calibrate) {
                    for (i in 0..2) sum[i] += e.values[i]
                    if (++n >= 60) { zero = FloatArray(3) { sum[it] / n }; for (i in 0..2) smooth[i] = zero!![i]; sum = FloatArray(3); n = 0; calibrate = false; peak = 0.0; average = 0.0 }
                    return
                }
                val z = zero ?: return
                for (i in 0..2) smooth[i] += (e.values[i] - smooth[i]) * .15f
                val now = sqrt((0..2).sumOf { ((smooth[it] - z[it]) / 9.80665).let { d -> d * d } })
                average += (now - average) * .01
                peak = max(peak, now)
                if (++shown % 6 == 0) g = now
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME) }
        onDispose { sm.unregisterListener(listener) }
    }
    meter.customTarget = prefs(K.sportTarget)
    LaunchedEffect(ui.position, ui.kmh) { meter.sample(System.currentTimeMillis(), ui.kmh) }
    Text(tr("Only on a closed road. Results are approximate: phone GPS reports about once a second.", "শুধু বন্ধ রাস্তায় ব্যবহার করুন। ফল আনুমানিক: ফোনের জিপিএস সেকেন্ডে প্রায় একবার তথ্য দেয়।"), color = Rec)
    Text("%.2f G".format(Locale.ROOT, g), fontSize = 54.sp)
    Text("${tr("Average", "গড়")} %.2f G   ${tr("Peak", "সর্বোচ্চ")} %.2f G".format(Locale.ROOT, average, peak))
    Button({ calibrate = true }) { Text(if (calibrate) tr("Keep still", "স্থির রাখুন") else tr("Calibrate to mount", "হোল্ডারে ক্যালিব্রেট")) }
    if (!ui.active) Text(tr("Start recording to use the speed timers.", "গতির টাইমারের জন্য রেকর্ড শুরু করুন।"))
    Pick(model, K.sportTarget, tr("Own target", "নিজের লক্ষ্য"), listOf(30, 40, 60, 80, 120, 150).map { it to "0-$it" })
    meter.sprints.take(8).forEach { Text("${it.fromKmh}-${it.toKmh} km/h: ≈ %.1f s".format(Locale.ROOT, it.seconds), fontSize = 20.sp) }
    meter.brake?.let {
        Head(tr("Last braking", "শেষ ব্রেকিং"))
        Text("${it.startKmh} km/h, ≈ %.1f s, ≈ %.0f m, ≈ %.2f G".format(Locale.ROOT, it.seconds, it.meters, it.decelG), fontSize = 20.sp)
    }
}
