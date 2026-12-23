package io.github.shekhmuhsen.opendashcam.engine

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import kotlin.concurrent.thread
import kotlin.math.sqrt

/** Reads the microphone once and shares the sound with the recorder, voice commands and speech detection. */
class AudioInput(private val onSound: (ByteArray, Int, Long) -> Unit) {
    @Volatile private var running = false
    @Volatile var working = false
        private set
    /** Loudness compared with the usual background; above 3 is likely speech close to the phone. */
    @Volatile var loudness = 0.0
        private set

    @SuppressLint("MissingPermission")
    fun start() {
        if (running) return
        running = true
        thread(name = "microphone") {
            var record: AudioRecord? = null
            try {
                val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                record = AudioRecord(MediaRecorder.AudioSource.CAMCORDER, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 8192) * 4)
                record.startRecording()
                val buffer = ByteArray(4096)
                var usual = 500.0
                while (running) {
                    val n = record.read(buffer, 0, buffer.size)
                    if (n <= 0) { working = false; Thread.sleep(50); continue }
                    var sum = 0.0
                    for (i in 0 until n - 1 step 2) { val s = (buffer[i].toInt() and 0xff) or (buffer[i + 1].toInt() shl 8); sum += s.toDouble() * s }
                    val rms = sqrt(sum / (n / 2))
                    working = rms > 0
                    loudness = rms / usual
                    usual = (usual * 0.995 + rms * 0.005).coerceAtLeast(150.0)
                    onSound(buffer, n, System.nanoTime())
                }
            } catch (e: Exception) { Log.e("OpenDashCam", "Microphone not available; video continues", e) } finally {
                working = false
                running = false
                runCatching { record?.stop() }
                record?.release()
            }
        }
    }

    fun stop() { running = false }

    companion object { const val RATE = 48_000 }
}
