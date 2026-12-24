package io.github.shekhmuhsen.opendashcam.vlog

import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Mutex
import java.io.RandomAccessFile
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.shekhmuhsen.opendashcam.core.formatDistance
import io.github.shekhmuhsen.opendashcam.core.formatTime
import io.github.shekhmuhsen.opendashcam.data.Clip
import io.github.shekhmuhsen.opendashcam.data.ClipStore
import io.github.shekhmuhsen.opendashcam.data.TrackPoint
import io.github.shekhmuhsen.opendashcam.data.Trip
import io.github.shekhmuhsen.opendashcam.data.TripDao
import io.github.shekhmuhsen.opendashcam.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** WHATSAPP aims below 16 MB. */
enum class Shape(val width: Int, val height: Int, val bps: Int) {
    ORIGINAL(0, 0, 0), WIDE(1920, 1080, 8_000_000), TALL(1080, 1920, 8_000_000), WHATSAPP(848, 480, 1_500_000)
}

private class Part(val clip: Clip, val fromMs: Long, val toMs: Long)

@OptIn(UnstableApi::class)
@Singleton
class Exporter @Inject constructor(@ApplicationContext private val context: Context, private val dao: TripDao, private val store: ClipStore) {
    private val temp get() = File(context.externalCacheDir ?: context.cacheDir, "export").apply { mkdirs() }

    fun bps(shape: Shape, videoMs: Long): Int =
        if (shape == Shape.WHATSAPP) min(shape.bps.toLong(), 15_000_000L * 8 * 1000 / max(1, videoMs)).toInt().coerceAtLeast(150_000) else shape.bps

    fun expectedBytes(clips: List<Clip>, shape: Shape, speed: Float): Long {
        if (shape == Shape.ORIGINAL && speed == 1f) return clips.sumOf { it.bytes }
        val ms = (clips.sumOf { it.videoMs } / speed).toLong()
        val rate = if (shape == Shape.ORIGINAL) (clips.sumOf { it.bytes } * 8000 / max(1, clips.sumOf { it.videoMs })) else bps(shape, ms).toLong()
        return rate * ms / 8000
    }

    /** One continuous video in the phone's gallery. Copies the pictures without re-encoding whenever that is possible. */
    suspend fun export(trip: Trip, shape: Shape, speed: Float, progress: (Int) -> Unit): Uri {
        val clips = dao.clips(trip.id).filter { File(it.path).exists() }
        if (clips.isEmpty()) throw IOException("No clips")
        val out = File(temp, "OpenDashCam_${trip.startedAt}_${shape.name.lowercase()}.mp4")
        try {
            val copied = shape == Shape.ORIGINAL && speed == 1f && withContext(Dispatchers.IO) { join(clips.map { File(it.path) }, out) }
            if (!copied) {
                val total = (clips.sumOf { it.videoMs } / speed).toLong()
                val rate = if (shape == Shape.ORIGINAL) 0 else bps(shape, total)
                transform(clips.map { item(Part(it, 0, it.videoMs), shape, speed) }, out, rate, progress)
            }
            return withContext(Dispatchers.IO) { store.publish(out.name, "video/mp4") { o -> out.inputStream().use { it.copyTo(o) } } }
        } finally { out.delete() }
    }

    private val indexing = Mutex()

    /**
     * Clips are recorded in small fragments, so that a crash cannot spoil them, but players cannot jump inside such files.
     * This rewrites a clip once as an ordinary MP4 with an index. The pictures are copied, not re-encoded.
     */
    suspend fun makeSeekable(clip: Clip) = indexing.withLock {
        withContext(Dispatchers.IO) {
            val file = File(clip.path)
            if (!file.exists() || !fragmented(file) || file.parentFile!!.usableSpace < 2 * file.length()) return@withContext
            val copy = File("${clip.path}.tmp")
            try {
                // The clip can be deleted meanwhile, and must then stay deleted.
                if (join(listOf(file), copy) && abs(store.duration(copy) - clip.videoMs) < 2_000 && file.exists() && copy.renameTo(file)) dao.resize(clip.id, file.length())
            } catch (e: IOException) { Log.w("OpenDashCam", "Clip keeps its first form", e) } finally { copy.delete() }
        }
    }

    private fun fragmented(file: File): Boolean = RandomAccessFile(file, "r").use { f ->
        var at = 0L
        while (at + 8 <= f.length()) {
            f.seek(at)
            val size = f.readInt().toLong() and 0xFFFFFFFFL
            val type = f.readInt()
            if (type == 0x6D6F6F66) return true // "moof"
            at += if (size == 1L) f.readLong() else size
            if (size == 0L || size in 2..7) return false
        }
        false
    }

    /** Returns false when the clips differ, so that they must be re-encoded. */
    private fun join(files: List<File>, out: File): Boolean {
        class Tracks(val x: MediaExtractor, val video: MediaFormat, val v: Int, val audio: MediaFormat?, val a: Int)
        val all = files.map { f ->
            val x = MediaExtractor().apply { setDataSource(f.path) }
            var v = -1; var a = -1
            for (i in 0 until x.trackCount) if (x.getTrackFormat(i).getString(MediaFormat.KEY_MIME)!!.startsWith("video")) v = i else a = i
            if (v < 0) { x.release(); null } else Tracks(x, x.getTrackFormat(v), v, if (a >= 0) x.getTrackFormat(a) else null, a)
        }.filterNotNull()
        if (all.isEmpty()) return false
        var muxer: MediaMuxer? = null
        try {
            val first = all[0].video
            fun same(f: MediaFormat) = listOf(MediaFormat.KEY_MIME).all { f.getString(it) == first.getString(it) } &&
                listOf(MediaFormat.KEY_WIDTH, MediaFormat.KEY_HEIGHT).all { f.getInteger(it) == first.getInteger(it) } &&
                listOf("csd-0", "csd-1").all { f.getByteBuffer(it) == first.getByteBuffer(it) }
            if (!all.all { same(it.video) }) return false
            val m = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).also { muxer = it }
            val vOut = m.addTrack(first)
            val aOut = all.firstNotNullOfOrNull { it.audio }?.let(m::addTrack) ?: -1
            m.start()
            val buffer = ByteBuffer.allocate(4 shl 20)
            val info = MediaCodec.BufferInfo()
            var offset = 0L
            var lastAudio = -1L
            for (t in all) {
                t.x.selectTrack(t.v); if (t.a >= 0) t.x.selectTrack(t.a)
                var end = 0L; var previous = 0L; var step = 33_000L
                while (true) {
                    val n = t.x.readSampleData(buffer, 0)
                    if (n < 0) break
                    val at = t.x.sampleTime
                    val isVideo = t.x.sampleTrackIndex == t.v
                    if (isVideo) { if (at > previous) step = at - previous; previous = at; end = max(end, at + step) }
                    info.set(0, n, offset + at, if (t.x.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    if (isVideo) m.writeSampleData(vOut, buffer, info)
                    else if (info.presentationTimeUs > lastAudio) { m.writeSampleData(aOut, buffer, info); lastAudio = info.presentationTimeUs }
                    t.x.advance()
                }
                offset += end
            }
            m.stop()
            return true
        } catch (e: RuntimeException) {
            Log.w("OpenDashCam", "Copying failed; encoding instead", e); return false
        } finally { all.forEach { it.x.release() }; runCatching { muxer?.release() } }
    }

    private fun item(p: Part, shape: Shape, speed: Float): EditedMediaItem {
        val media = MediaItem.Builder().setUri(ClipStore.uri(p.clip.path)).setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder().setStartPositionMs(p.fromMs)
                .setEndPositionMs(if (p.toMs >= p.clip.videoMs) C.TIME_END_OF_SOURCE else p.toMs).build()).build()
        val b = EditedMediaItem.Builder(media).setEffects(Effects(emptyList(), fit(shape)))
        if (speed != 1f) b.setRemoveAudio(true).setSpeed(object : SpeedProvider {
            override fun getSpeed(timeUs: Long) = speed
            override fun getNextSpeedChangeTimeUs(timeUs: Long) = C.TIME_UNSET
        })
        return b.build()
    }

    private fun fit(shape: Shape): List<Effect> = if (shape == Shape.ORIGINAL) emptyList()
    else listOf(Presentation.createForWidthAndHeight(shape.width, shape.height, Presentation.LAYOUT_SCALE_TO_FIT))

    private suspend fun transform(items: List<EditedMediaItem>, out: File, bps: Int, progress: (Int) -> Unit) = withContext(Dispatchers.Main) {
        lateinit var transformer: Transformer
        val watcher = launch { val h = ProgressHolder(); while (true) { delay(500); if (transformer.getProgress(h) == Transformer.PROGRESS_STATE_AVAILABLE) progress(h.progress) } }
        try {
            suspendCancellableCoroutine { c ->
                val encoders = DefaultEncoderFactory.Builder(context).apply {
                    if (bps > 0) setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bps).build())
                }.build()
                transformer = Transformer.Builder(context).setEncoderFactory(encoders).setPortraitEncodingEnabled(true)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) = c.resume(Unit)
                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) = c.resumeWithException(exportException)
                    }).build()
                val sound = items.any { !it.removeAudio }
                val sequence = if (sound) EditedMediaItemSequence.withAudioAndVideoFrom(items) else EditedMediaItemSequence.withVideoFrom(items)
                transformer.start(Composition.Builder(sequence).build(), out.path)
                c.invokeOnCancellation { transformer.cancel() }
            }
        } finally { watcher.cancel() }
    }

    /** A short film from highlights, impacts, top speed and hard braking, ending with a route card. */
    suspend fun recap(trip: Trip, seconds: Int, shape: Shape, progress: (Int) -> Unit): Uri {
        val clips = dao.clips(trip.id).filter { File(it.path).exists() && it.videoMs > 1500 }
        if (clips.isEmpty()) throw IOException("No clips")
        val track = dao.track(trip.id)
        val moments = dao.events(trip.id).filter { it.kind in setOf("highlight", "impact", "brake") }.map { it.at } +
            listOfNotNull(track.maxByOrNull { it.kmh }?.at)
        val need = (seconds - CARD) / PIECE
        val parts = mutableListOf<Part>()
        fun add(at: Long) {
            val clip = clips.lastOrNull { it.startedAt <= at } ?: return
            val center = ((at - clip.startedAt) / clip.speed).toLong()
            val from = (center - PIECE * 500L).coerceIn(0, max(0, clip.videoMs - PIECE * 1000L))
            val to = min(clip.videoMs, from + PIECE * 1000L)
            if (parts.size < need && parts.none { it.clip.id == clip.id && it.fromMs < to && from < it.toMs }) parts += Part(clip, from, to)
        }
        moments.distinct().forEach(::add)
        val start = clips.first().startedAt; val length = clips.last().let { it.startedAt + it.realMs } - start
        for (i in 0 until need * 2) add(start + length * (2 * i + 1) / (need * 4L))
        parts.sortBy { it.clip.startedAt + it.fromMs }
        val target = if (shape == Shape.ORIGINAL) Shape.WIDE else shape
        val card = File(temp, "card.png")
        val out = File(temp, "OpenDashCam_recap_${trip.startedAt}_$seconds.mp4")
        try {
            withContext(Dispatchers.IO) { card.outputStream().use { card(trip, track, target).compress(Bitmap.CompressFormat.PNG, 100, it) } }
            val last = EditedMediaItem.Builder(MediaItem.Builder().setUri(Uri.fromFile(card)).setImageDurationMs(CARD * 1000L).build())
                .setFrameRate(30).setEffects(Effects(emptyList(), fit(target))).build()
            transform(parts.map { item(it, target, 1f) } + last, out, bps(target, seconds * 1000L), progress)
            return withContext(Dispatchers.IO) { store.publish(out.name, "video/mp4") { o -> out.inputStream().use { it.copyTo(o) } } }
        } finally { card.delete(); out.delete() }
    }

    private fun card(trip: Trip, track: List<TrackPoint>, shape: Shape): Bitmap {
        val w = shape.width; val h = shape.height; val u = min(w, h) / 100f
        val page = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(page).apply { drawColor(0xFF101418.toInt()) }
        drawRoute(c, track, w * .08f, h * .08f, w * .84f, h * .55f, u)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; isFakeBoldText = true }
        val ms = max(1, trip.endedAt - trip.startedAt)
        text.textSize = 11 * u
        c.drawText(formatDistance(trip.meters), w / 2f, h * .75f, text)
        text.textSize = 5 * u
        c.drawText("${formatTime(ms)}   ${tr("Average", "গড়")} ${(trip.meters / ms * 3600).roundToInt()} km/h   ${tr("Top", "সর্বোচ্চ")} ${trip.topKmh.roundToInt()} km/h", w / 2f, h * .84f, text)
        return page
    }

    /** Deletes the original only when the new file is complete, playable and really smaller. */
    suspend fun shrink(clip: Clip) {
        val source = File(clip.path)
        val out = File(source.parentFile, source.nameWithoutExtension + "_s.tmp")
        try {
            val rate = (clip.bytes * 8000 / max(1, clip.videoMs) / 2).toInt().coerceAtLeast(150_000)
            transform(listOf(item(Part(clip, 0, clip.videoMs), Shape.ORIGINAL, 1f)
                .buildUpon().setEffects(Effects(emptyList(), listOf(Presentation.createForShortSide(480)))).build()), out, rate) {}
            val good = withContext(Dispatchers.IO) { abs(store.duration(out) - store.duration(source)) < 500 && out.length() in 1 until clip.bytes * 8 / 10 }
            if (good) {
                val final = File(source.parentFile, source.nameWithoutExtension + "_s.mp4")
                if (out.renameTo(final)) { dao.update(clip.copy(path = final.path, bytes = final.length(), shrunk = true)); source.delete() }
            } else dao.update(clip.copy(shrunk = true))
        } catch (e: ExportException) { Log.w("OpenDashCam", "Clip was not shrunk; the original is kept", e) } finally { out.delete() }
    }

    companion object {
        private const val PIECE = 5
        private const val CARD = 5

        fun drawRoute(c: Canvas, track: List<TrackPoint>, x: Float, y: Float, w: Float, h: Float, u: Float) {
            if (track.size < 2) return
            val k = cos(Math.toRadians(track[0].lat))
            val minLon = track.minOf { it.lon }; val maxLat = track.maxOf { it.lat }
            val dx = max(1e-5, (track.maxOf { it.lon } - minLon) * k); val dy = max(1e-5, maxLat - track.minOf { it.lat })
            val s = min(w / dx, h / dy)
            val ox = x + (w - dx * s) / 2; val oy = y + (h - dy * s) / 2
            val path = Path()
            track.forEachIndexed { i, p ->
                val px = (ox + (p.lon - minLon) * k * s).toFloat(); val py = (oy + (maxLat - p.lat) * s).toFloat()
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = 1.2f * u; color = 0xFFFFC233.toInt(); strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
            })
        }
    }
}
