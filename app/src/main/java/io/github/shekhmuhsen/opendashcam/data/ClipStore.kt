package io.github.shekhmuhsen.opendashcam.data

import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.net.toUri
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ClipStore @Inject constructor(
    @ApplicationContext private val context: Context, private val dao: TripDao, private val settings: Settings,
) {
    fun folder(): File {
        val roots = context.getExternalFilesDirs(null).filterNotNull()
        val root = if (settings[K.sdCard]) roots.getOrNull(1) ?: roots.firstOrNull() else roots.firstOrNull()
        return File(root ?: context.filesDir, "clips").apply { mkdirs() }
    }

    fun hasSdCard() = context.getExternalFilesDirs(null).filterNotNull().size > 1
    fun freeBytes() = folder().usableSpace
    fun newFile() = File(folder(), "ODC_${System.currentTimeMillis()}.mp4")

    /** Removes the oldest unprotected clips. Returns false when only locked clips are left and space is still short. */
    suspend fun makeRoom(): Boolean {
        val limit = settings[K.storageGb] * 1_000_000_000L
        while (dao.totalBytes() > limit || freeBytes() < MIN_FREE) {
            val clip = dao.oldestDeletable() ?: return freeBytes() >= MIN_FREE
            delete(clip)
        }
        return true
    }

    suspend fun delete(clip: Clip) {
        File(clip.path).delete()
        dao.deleteClip(clip.id)
    }

    suspend fun deleteTrip(trip: Long) {
        dao.clips(trip).forEach { delete(it) }
        dao.deleteEvents(trip); dao.deletePoints(trip); dao.deleteTrip(trip)
    }

    /** Clips left behind by a crash are playable, because they are written in small complete fragments. */
    suspend fun recover() {
        val known = dao.paths().toSet()
        val lost = folder().listFiles { f -> f.extension == "mp4" && f.path !in known }.orEmpty().sortedBy { it.name }
        var trip = 0L
        for (file in lost) {
            val ms = duration(file)
            if (ms <= 0) { file.delete(); continue }
            val at = file.nameWithoutExtension.removePrefix("ODC_").toLongOrNull() ?: file.lastModified()
            if (trip == 0L) trip = dao.add(Trip(startedAt = at, endedAt = at + ms))
            dao.add(Clip(tripId = trip, path = file.path, startedAt = at, realMs = ms, videoMs = ms, speed = 1f, bytes = file.length(), locked = true))
        }
    }

    fun duration(file: File): Long = try {
        MediaMetadataRetriever().run {
            try {
                setDataSource(file.path)
                extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            } finally { release() }
        }
    } catch (_: RuntimeException) { 0L }

    fun uri(clip: Clip): Uri = File(clip.path).toUri()

    /** Adds a file to the phone's own gallery. */
    fun publish(name: String, mime: String, write: (OutputStream) -> Unit): Uri {
        val video = mime.startsWith("video")
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH,
                "${if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES}/OpenDashCam")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val table = if (video) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(table, values) ?: throw IOException("Media store refused the file")
        try {
            (resolver.openOutputStream(uri) ?: throw IOException("Cannot open $uri")).use(write)
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return uri
    }

    companion object {
        const val MIN_FREE = 500_000_000L
        fun uri(path: String): Uri = if (path.startsWith("content")) path.toUri() else File(path).toUri()
    }
}
