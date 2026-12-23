package io.github.shekhmuhsen.opendashcam.auto

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.shekhmuhsen.opendashcam.App
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream
import javax.inject.Inject
import javax.inject.Singleton

/** Offline English commands with Vosk. It listens to the sound the recorder already has, so the microphone is opened once. */
@Singleton
class VoiceCommands @Inject constructor(@ApplicationContext private val context: Context) {
    private val folder = File(context.filesDir, "vosk")
    private var model: Model? = null
    private var recognizer: Recognizer? = null
    private val small = ShortArray(4096)
    val installed get() = File(folder, "ready").exists()

    suspend fun install(progress: (String) -> Unit) = withContext(Dispatchers.IO) {
        folder.deleteRecursively(); folder.mkdirs()
        val c = URL(MODEL).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 20_000; c.readTimeout = 30_000
            c.setRequestProperty("User-Agent", App.USER_AGENT)
            if (c.responseCode != 200) throw IOException("Server answered ${c.responseCode}")
            var bytes = 0L
            ZipInputStream(c.inputStream).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    val out = File(folder, e.name.substringAfter('/'))
                    if (!out.canonicalPath.startsWith(folder.canonicalPath)) throw IOException("Bad file name")
                    if (e.isDirectory) out.mkdirs() else {
                        out.parentFile?.mkdirs()
                        bytes += out.outputStream().use { zip.copyTo(it) }
                        progress("${bytes / 1_000_000} MB")
                    }
                }
            }
            File(folder, "ready").createNewFile()
        } finally { c.disconnect() }
    }

    @Synchronized fun start() {
        if (recognizer != null || !installed) return
        try {
            model = Model(folder.path)
            recognizer = Recognizer(model, 16_000f, "[\"pause\",\"resume\",\"lock video\",\"highlight\",\"take photo\",\"stop recording\",\"[unk]\"]")
        } catch (e: Exception) { Log.e("OpenDashCam", "Voice commands not available", e) }
    }

    /** 48 kHz sound in; returns a command when one was heard. */
    @Synchronized fun hear(pcm: ByteArray, size: Int): String? {
        val r = recognizer ?: return null
        val n = size / 6
        for (i in 0 until n) {
            var sum = 0
            for (k in 0..2) { val at = (i * 3 + k) * 2; sum += (pcm[at].toInt() and 0xff) or (pcm[at + 1].toInt() shl 8) }
            small[i] = (sum / 3).toShort()
        }
        if (!r.acceptWaveForm(small, n)) return null
        return JSONObject(r.result).optString("text").takeIf { it.isNotEmpty() && "[unk]" !in it }
    }

    @Synchronized fun stop() { recognizer?.close(); recognizer = null; model?.close(); model = null }

    private companion object { const val MODEL = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip" }
}
