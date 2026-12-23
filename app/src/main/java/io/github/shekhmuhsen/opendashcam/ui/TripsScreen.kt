package io.github.shekhmuhsen.opendashcam.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.ThumbnailUtils
import android.net.Uri
import android.util.Size
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.shekhmuhsen.opendashcam.core.formatDistance
import io.github.shekhmuhsen.opendashcam.core.formatSpeed
import io.github.shekhmuhsen.opendashcam.core.formatTime
import io.github.shekhmuhsen.opendashcam.data.Clip
import io.github.shekhmuhsen.opendashcam.data.Event
import io.github.shekhmuhsen.opendashcam.data.K
import io.github.shekhmuhsen.opendashcam.data.TrackPoint
import io.github.shekhmuhsen.opendashcam.data.Trip
import io.github.shekhmuhsen.opendashcam.tr
import io.github.shekhmuhsen.opendashcam.vlog.Exporter
import io.github.shekhmuhsen.opendashcam.vlog.Shape
import io.github.shekhmuhsen.opendashcam.vlog.YouTube
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

private fun open(context: Context, uri: Uri, share: Boolean, title: String = "", text: String = "", toYouTube: Boolean = false) {
    val i = if (share) Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_SUBJECT, title)
        .putExtra(Intent.EXTRA_TITLE, title).putExtra(Intent.EXTRA_TEXT, text) else Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4")
    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    i.clipData = android.content.ClipData.newRawUri("", uri)
    try { context.startActivity(if (toYouTube) i.setPackage("com.google.android.youtube") else Intent.createChooser(i, null)) } catch (_: ActivityNotFoundException) {
        context.startActivity(Intent.createChooser(i.setPackage(null), null))
    }
}

private fun file(context: Context, clip: Clip): Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", File(clip.path))

@Composable
fun TripsScreen(model: MainViewModel, back: () -> Unit) {
    val rows by model.trips.collectAsStateWithLifecycle()
    var chosen by rememberSaveable { mutableStateOf<Long?>(null) }
    val row = rows.firstOrNull { it.trip.id == chosen }
    if (row != null) return TripDetail(model, row) { chosen = null }
    PageFrame(tr("Trips", "যাত্রা"), back) {
        if (rows.isEmpty()) Text(tr("Your recorded trips appear here.", "আপনার রেকর্ড করা যাত্রা এখানে দেখাবে।"))
        rows.forEach { r ->
            Card(Modifier.fillMaxWidth().clickable { chosen = r.trip.id }) {
                Row(Modifier.padding(10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    Thumb(r.clips.first())
                    Column {
                        Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(r.trip.startedAt)), style = MaterialTheme.typography.titleMedium)
                        Text("${formatDistance(r.trip.meters)}   ${tr("top", "সর্বোচ্চ")} ${r.trip.topKmh.roundToInt()} km/h")
                        Text("${formatTime(r.clips.sumOf { it.videoMs })}   ${r.clips.sumOf { it.bytes } / 1_000_000} MB" + if (r.clips.any { it.locked }) "   🔒" else "")
                    }
                }
            }
        }
    }
}

@Composable
private fun Thumb(clip: Clip) {
    val picture by produceState<Bitmap?>(null, clip.path) {
        value = withContext(Dispatchers.IO) { runCatching { ThumbnailUtils.createVideoThumbnail(File(clip.path), Size(256, 256), null) }.getOrNull() }
    }
    val p = picture
    if (p != null) Image(p.asImageBitmap(), null, Modifier.size(84.dp), contentScale = ContentScale.Crop)
    else androidx.compose.foundation.layout.Box(Modifier.size(84.dp))
}

private fun about(t: Trip) = "${formatDistance(t.meters)}, ${tr("top speed", "সর্বোচ্চ গতি")} ${t.topKmh.roundToInt()} km/h\n${tr("Recorded with OpenDashCam", "OpenDashCam দিয়ে রেকর্ড করা")}\n© OpenStreetMap contributors"

@Composable
private fun TripDetail(model: MainViewModel, row: TripRow, back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val job by model.job.collectAsStateWithLifecycle()
    val done by model.exported.collectAsStateWithLifecycle()
    val track by produceState(emptyList<TrackPoint>(), row.trip.id) { value = model.dao.track(row.trip.id) }
    val events by produceState(emptyList<Event>(), row.trip.id) { value = model.dao.events(row.trip.id) }
    var shape by rememberSaveable { mutableStateOf(Shape.ORIGINAL) }
    var speed by rememberSaveable { mutableStateOf(1f) }
    var delete by remember { mutableStateOf<(() -> Unit)?>(null) }
    val title = "${tr("My trip", "আমার যাত্রা")} ${DateFormat.getDateInstance().format(Date(row.trip.startedAt))}"
    PageFrame(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(row.trip.startedAt)), back) {
        Text("${formatDistance(row.trip.meters)}   ${tr("top", "সর্বোচ্চ")} ${row.trip.topKmh.roundToInt()} km/h   ${formatTime(row.clips.sumOf { it.videoMs })}")
        if (track.size > 1) RouteMap(track, events)
        Timeline(row, events)
        Text(tr("Save as one video", "একটি ভিডিও হিসেবে সেভ করুন"), style = MaterialTheme.typography.titleMedium)
        Chips(Shape.entries, shape, { when (it) { Shape.ORIGINAL -> tr("Original", "মূল"); Shape.WIDE -> "16:9"; Shape.TALL -> "9:16"; Shape.WHATSAPP -> "WhatsApp" } }) { shape = it }
        Chips(listOf(0.25f, 0.5f, 1f, 2f, 3f, 4f, 5f, 6f, 7f, 8f, 9f, 10f), speed, ::formatSpeed) { speed = it }
        Text("${tr("Expected size", "সম্ভাব্য সাইজ")}: ${model.exporter.expectedBytes(row.clips, shape, speed) / 1_000_000} MB")
        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
            Pill(tr("Save to phone", "ফোনে সেভ করুন")) { model.work(tr("Export", "এক্সপোর্ট")) { p -> model.exporter.export(row.trip, shape, speed) { p("$it%") } } }
            for (s in listOf(30, 60, 90)) Pill(tr("Recap $s s", "সারাংশ $s সেকেন্ড")) { model.work(tr("Recap", "সারাংশ")) { p -> model.exporter.recap(row.trip, s, shape) { p("$it%") } } }
        }
        if (job.isNotEmpty()) Text(job)
        done?.let { uri ->
            Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                Pill(tr("Play", "চালান")) { open(context, uri, false) }
                Pill(tr("Share", "শেয়ার")) { open(context, uri, true, title, about(row.trip)) }
                Pill(tr("Share to YouTube", "ইউটিউবে শেয়ার")) { open(context, uri, true, title, about(row.trip), true) }
                if (model.settings[K.youtubeToken].isNotEmpty()) Pill(tr("Upload on Wi-Fi, private", "ওয়াইফাইয়ে আপলোড, প্রাইভেট")) {
                    YouTube.upload(context, uri.toString(), title, about(row.trip))
                    model.job.value = tr("Upload waits for Wi-Fi", "ওয়াইফাই পেলে আপলোড হবে")
                }
            }
        }
        Text(tr("Clips", "ক্লিপ"), style = MaterialTheme.typography.titleMedium)
        row.clips.forEach { c ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                    Thumb(c)
                    Column {
                        Text("${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(c.startedAt))}   ${formatTime(c.videoMs)}   ${formatSpeed(c.speed)}   ${"%.1f".format(c.bytes / 1e6)} MB")
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            TextButton({ open(context, file(context, c), false) }) { Text(tr("Play", "চালান")) }
                            TextButton({ scope.launch { model.dao.lock(c.id, !c.locked) } }) { Text(if (c.locked) tr("Unlock 🔒", "আনলক 🔒") else tr("Lock", "লক")) }
                            TextButton({ open(context, file(context, c), true, title, about(row.trip)) }) { Text(tr("Share", "শেয়ার")) }
                            TextButton({ delete = { scope.launch { model.store.delete(c) } } }) { Text(tr("Delete", "মুছুন")) }
                        }
                    }
                }
            }
        }
        Pill(tr("Delete whole trip", "পুরো যাত্রা মুছুন")) { delete = { scope.launch { model.store.deleteTrip(row.trip.id) }; back() } }
    }
    delete?.let { action ->
        AlertDialog({ delete = null }, { TextButton({ action(); delete = null }) { Text(tr("Delete", "মুছুন")) } },
            dismissButton = { TextButton({ delete = null }) { Text(tr("Keep", "রাখুন")) } },
            text = { Text(tr("This cannot be undone.", "এটি আর ফেরানো যাবে না।")) })
    }
}

private fun colorOf(kind: String) = when (kind) { "pause", "resume" -> Amber; "highlight" -> Color(0xFF2F7DF6); else -> Rec }

/** Yellow marks are pauses, blue are highlights, red are impacts and hard braking. */
@Composable
private fun RouteMap(track: List<TrackPoint>, events: List<Event>) {
    Canvas(Modifier.fillMaxWidth().height(200.dp)) {
        val u = size.minDimension / 100
        drawIntoCanvas { Exporter.drawRoute(it.nativeCanvas, track, 6 * u, 6 * u, size.width - 12 * u, size.height - 12 * u, u) }
        val k = kotlin.math.cos(Math.toRadians(track[0].lat))
        val lon0 = track.minOf { it.lon }; val lat1 = track.maxOf { it.lat }
        val dx = maxOf(1e-5, (track.maxOf { it.lon } - lon0) * k); val dy = maxOf(1e-5, lat1 - track.minOf { it.lat })
        val w = size.width - 12 * u; val h = size.height - 12 * u
        val s = minOf(w / dx, h / dy)
        events.filter { it.lat != null && it.kind != "resume" }.forEach {
            drawCircle(colorOf(it.kind), 3 * u, Offset((6 * u + (w - dx * s) / 2 + (it.lon!! - lon0) * k * s).toFloat(), (6 * u + (h - dy * s) / 2 + (lat1 - it.lat!!) * s).toFloat()))
        }
    }
}

@Composable
private fun Timeline(row: TripRow, events: List<Event>) {
    val from = row.trip.startedAt
    val to = maxOf(row.trip.endedAt, row.clips.maxOf { it.startedAt + it.realMs }, from + 1)
    Canvas(Modifier.fillMaxWidth().height(28.dp)) {
        fun x(t: Long) = ((t - from).toFloat() / (to - from) * size.width).coerceIn(0f, size.width)
        drawRect(Color(0xFF59626B), size = size)
        row.clips.forEach { drawRect(Color(0xFF3FA66B), Offset(x(it.startedAt), 0f), androidx.compose.ui.geometry.Size(maxOf(2f, x(it.startedAt + it.realMs) - x(it.startedAt)), size.height)) }
        events.filter { it.kind != "resume" }.forEach { drawRect(colorOf(it.kind), Offset(x(it.at), 0f), androidx.compose.ui.geometry.Size(5f, size.height)) }
    }
}
