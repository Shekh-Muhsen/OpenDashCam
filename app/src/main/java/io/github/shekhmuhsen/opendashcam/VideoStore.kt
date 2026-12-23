package io.github.shekhmuhsen.opendashcam

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.IOException

object VideoStore {
    private const val FOLDER = "OpenDashCam"

    fun newFile(context: Context): File {
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir
        return File(dir, "ODC_${System.currentTimeMillis()}.mp4")
    }

    /** Copies the video to the phone's Movies folder. The private copy is deleted only after a full copy. */
    fun publish(context: Context, source: File) {
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, source.name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/$FOLDER")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = resolver.insert(collection, values) ?: throw IOException("Media store refused the file")
            try {
                val out = resolver.openOutputStream(uri) ?: throw IOException("Cannot open the new file")
                val copied = out.use { o -> source.inputStream().use { it.copyTo(o) } }
                if (copied != source.length()) throw IOException("Incomplete copy")
                resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
        } else {
            @Suppress("DEPRECATION")
            val movies = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
            val target = File(File(movies, FOLDER).apply { mkdirs() }, source.name)
            source.copyTo(target)
            MediaScannerConnection.scanFile(context, arrayOf(target.path), arrayOf("video/mp4"), null)
        }
        source.delete()
    }
}
