package io.github.shekhmuhsen.opendashcam.service

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.VibrationEffect
import android.os.VibratorManager

enum class Cue(val tone: Int, val ms: Int) {
    START(ToneGenerator.TONE_PROP_BEEP, 150), PAUSE(ToneGenerator.TONE_PROP_PROMPT, 300), RESUME(ToneGenerator.TONE_PROP_ACK, 300),
    DONE(ToneGenerator.TONE_PROP_BEEP2, 250), REMIND(ToneGenerator.TONE_CDMA_ABBR_ALERT, 700), ERROR(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 900),
}

class Sounds(context: Context) {
    private val tones = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 95) }.getOrNull()
    private val vibrator = context.getSystemService(VibratorManager::class.java).defaultVibrator

    fun play(cue: Cue) {
        tones?.startTone(cue.tone, cue.ms)
        vibrator.vibrate(VibrationEffect.createOneShot(if (cue == Cue.ERROR) 600 else 120, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    fun close() { tones?.release() }
}
