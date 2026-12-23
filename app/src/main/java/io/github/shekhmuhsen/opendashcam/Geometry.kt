package io.github.shekhmuhsen.opendashcam

import kotlin.math.max
import kotlin.math.roundToInt

data class VideoSize(val width: Int, val height: Int)

/** Scales a screen to fit [maxLongSide]; sides are multiples of 16 because some old encoders reject others. */
fun fitVideoSize(width: Int, height: Int, maxLongSide: Int = 1280): VideoSize {
    require(width > 0 && height > 0)
    val scale = minOf(1.0, maxLongSide.toDouble() / max(width, height))
    fun align(side: Int) = max(16, (side * scale / 16).roundToInt() * 16)
    return VideoSize(align(width), align(height))
}

/** Left position of a floating window after it snaps to the nearest side. */
fun snapX(x: Int, windowWidth: Int, screenWidth: Int): Int =
    if (x + windowWidth / 2 < screenWidth / 2) 0 else max(0, screenWidth - windowWidth)

fun formatTime(millis: Long): String {
    val s = millis / 1000
    val clock = "%02d:%02d".format(java.util.Locale.ROOT, s / 60 % 60, s % 60)
    return if (s >= 3600) "${s / 3600}:$clock" else clock
}

/** Time measured without pauses. The caller supplies the clock value. */
class PausableClock {
    private var total = 0L
    private var startedAt: Long? = null

    fun start(now: Long) { if (startedAt == null) startedAt = now }
    fun pause(now: Long) { startedAt?.let { total += now - it }; startedAt = null }
    fun elapsed(now: Long): Long = total + (startedAt?.let { now - it } ?: 0L)
}
