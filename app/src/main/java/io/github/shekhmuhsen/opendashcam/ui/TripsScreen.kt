package io.github.shekhmuhsen.opendashcam.ui

import io.github.shekhmuhsen.opendashcam.R
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.draw.clip
import androidx.compose.material3.Icon
import androidx.compose.material3.Button
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.activity.compose.BackHandler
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

/** Every recording, newest first, grouped by day. */
@Composable
fun TripsScreen(model: MainViewModel, back: () -> Unit) {
    val rows by model.trips.collectAsStateWithLifecycle()
    var chosen by rememberSaveable { mutableStateOf<Long?>(null) }
    var playing by rememberSaveable { mutableStateOf<Long?>(null) }
    var onlyLocked by rememberSaveable { mutableStateOf(false) }
    BackHandler(chosen != null) { chosen = null }
    val toPlay = rows.firstOrNull { r -> r.clips.any { it.id == playing } }
    if (toPlay != null) return PlayerScreen(model, toPlay, playing!!) { playing = null }
    val row = rows.firstOrNull { it.trip.id == chosen }
    if (row != null) return TripDetail(model, row, { playing = it }) { chosen = null }
    val shown = if (onlyLocked) rows.filter { r -> r.clips.any { it.locked } } else rows
    val day = DateFormat.getDateInstance(DateFormat.FULL)
    LazyColumn(Modifier.fillMaxSize().safeDrawingPadding(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(back, Modifier.heightIn(min = 48.dp)) { Text("←  " + tr("Back", "ফিরে যান")) }
                Text(tr("Recordings", "রেকর্ডিং"), style = MaterialTheme.typography.headlineSmall)
            }
        }
        item {
            Text("${rows.size} ${tr("recordings", "টি রেকর্ডিং")}  •  ${formatTime(rows.sumOf { r -> r.clips.sumOf { it.videoMs } })}  •  ${sizeText(rows.sumOf { r -> r.clips.sumOf { it.bytes } })}",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Chips(listOf(false, true), onlyLocked, { if (it) tr("Locked", "লক করা") else tr("All", "সব") }) { onlyLocked = it }
        }
        if (shown.isEmpty()) item { Text(tr("Your recordings appear here. Press REC to make the first one.", "আপনার রেকর্ডিং এখানে দেখাবে। শুরু করতে REC চাপুন।")) }
        shown.groupBy { day.format(Date(it.trip.startedAt)) }.forEach { (date, list) ->
            item(key = date) { Text(date, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall) }
            items(list, key = { it.trip.id }) { r -> RecordingCard(r, { playing = r.clips.first().id }) { chosen = r.trip.id } }
        }
    }
}

private fun sizeText(bytes: Long) = if (bytes >= 1_000_000_000) "%.1f GB".format(bytes / 1e9) else "${bytes / 1_000_000} MB"

/** The picture plays the recording. The rest of the card opens its page. */
@Composable
private fun RecordingCard(r: TripRow, play: () -> Unit, open: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClickLabel = tr("Details", "বিস্তারিত"), onClick = open)) {
        Row(Modifier.padding(10.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
            Box(Modifier.size(104.dp).clip(RoundedCornerShape(10.dp)).background(Color.Black).clickable(onClick = play)
                .semantics { contentDescription = tr("Play recording", "রেকর্ডিং চালান") }) {
                Thumb(r.clips.first(), Modifier.fillMaxSize())
                PlayMark(Modifier.align(Alignment.Center))
                Text(formatTime(r.clips.sumOf { it.videoMs }), Modifier.align(Alignment.BottomEnd).padding(4.dp).background(Ink.copy(.8f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp),
                    color = Color.White, style = MaterialTheme.typography.labelSmall)
            }
            Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                Text(DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(r.trip.startedAt)), style = MaterialTheme.typography.titleLarge)
                Text("${formatDistance(r.trip.meters)}  •  ${tr("top", "সর্বোচ্চ")} ${r.trip.topKmh.roundToInt()} km/h")
                Text("${r.clips.size} ${tr(if (r.clips.size == 1) "clip" else "clips", "টি ক্লিপ")}  •  ${sizeText(r.clips.sumOf { it.bytes })}", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (r.clips.any { it.locked }) Icon(painterResource(R.drawable.ic_lock), tr("Has locked clips", "লক করা ক্লিপ আছে"), Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun PlayMark(modifier: Modifier) = Box(modifier.size(40.dp).background(Ink.copy(.65f), CircleShape), Alignment.Center) {
    Icon(painterResource(R.drawable.ic_play), null, Modifier.size(26.dp), tint = Color.White)
}

@Composable
fun Thumb(clip: Clip, modifier: Modifier) {
    val picture by produceState<Bitmap?>(null, clip.path) {
        value = withContext(Dispatchers.IO) { runCatching { ThumbnailUtils.createVideoThumbnail(File(clip.path), Size(320, 320), null) }.getOrNull() }
    }
    val p = picture
    if (p != null) Image(p.asImageBitmap(), null, modifier, contentScale = ContentScale.Crop) else Box(modifier)
}

private fun about(t: Trip) = "${formatDistance(t.meters)}, ${tr("top speed", "সর্বোচ্চ গতি")} ${t.topKmh.roundToInt()} km/h\n${tr("Recorded with OpenDashCam", "OpenDashCam দিয়ে রেকর্ড করা")}\n© OpenStreetMap contributors"

@Composable
private fun TripDetail(model: MainViewModel, row: TripRow, play: (Long) -> Unit, back: () -> Unit) {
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
        Button({ play(row.clips.first().id) }, Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
            Icon(painterResource(R.drawable.ic_play), null); Text(tr("Play recording", "রেকর্ডিং চালান"), Modifier.padding(start = 6.dp))
        }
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
                    Box(Modifier.size(84.dp).clip(RoundedCornerShape(8.dp)).clickable { play(c.id) }) {
                        Thumb(c, Modifier.fillMaxSize()); PlayMark(Modifier.align(Alignment.Center))
                    }
                    Column {
                        Text("${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(c.startedAt))}   ${formatTime(c.videoMs)}   ${formatSpeed(c.speed)}   ${"%.1f".format(c.bytes / 1e6)} MB")
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            TextButton({ play(c.id) }) { Text(tr("Play", "চালান")) }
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
