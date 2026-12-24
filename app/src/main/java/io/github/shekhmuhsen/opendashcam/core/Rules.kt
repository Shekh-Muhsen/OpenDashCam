package io.github.shekhmuhsen.opendashcam.core

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class SizeOption { DIVIDE, MAXIMUM }

data class Quality(val shortSide: Int, val fps: Int)

/** File size rules. All rates are megabits per second of finished video. */
object SizeRules {
    const val AUDIO_BPS = 32_000
    const val HIGH_MBPS = 8.0
    val SPEEDS = listOf(1f, 2f, 3f, 4f, 5f, 6f, 7f, 8f, 9f, 10f)
    val SIZES = listOf(100, 200, 300, 400, 500, 600)

    fun mbps(mbPerHour: Int, option: SizeOption, speed: Float, limitMbps: Double): Double {
        val base = mbPerHour * 8.0 / 3600
        return if (option == SizeOption.DIVIDE) base else min(base * speed, limitMbps)
    }

    fun quality(mbps: Double): Quality = when {
        mbps < 0.4 -> Quality(480, 10)
        mbps < 0.6 -> Quality(480, 15)
        mbps < 0.8 -> Quality(540, 15)
        mbps < 1.0 -> Quality(720, 15)
        mbps < 1.2 -> Quality(720, 24)
        mbps <= 2.0 -> Quality(720, 30)
        else -> Quality(1080, 30)
    }

    /** Megabytes written for one real hour of driving. */
    fun mbPerRealHour(mbps: Double, speed: Float): Double = mbps * 3600 / 8 / speed

    fun hoursLeft(freeBytes: Long, mbps: Double, speed: Float) = freeBytes / 1e6 / mbPerRealHour(mbps, speed)

    /** Next bitrate factor, so that the total stays near the target. */
    fun correct(factor: Double, targetBytes: Double, actualBytes: Double): Double =
        if (actualBytes <= 0 || targetBytes <= 0) factor
        else (factor * (0.5 + 0.5 * targetBytes / actualBytes)).coerceIn(0.5, 1.6)
}

/** Chooses camera frames before encoding and gives each its time in the finished video. */
class FrameGate(fps: Int, private val speed: Float) {
    private val step = 1_000_000_000L / fps
    private var next = 0L

    /** Returns the output time in nanoseconds, or -1 when the frame must be skipped. */
    fun accept(realNanos: Long): Long {
        val out = (realNanos / speed.toDouble()).toLong()
        if (out < next - step / 4) return -1
        next = max(next + step, out + step / 2)
        return out
    }
}

fun formatTime(millis: Long): String {
    val s = millis / 1000
    val clock = "%02d:%02d".format(Locale.ROOT, s / 60 % 60, s % 60)
    return if (s >= 3600) "${s / 3600}:$clock" else clock
}

fun formatSpeed(speed: Float) = if (speed % 1f == 0f) "${speed.toInt()}x" else "${speed}x"

fun formatDistance(meters: Double) =
    if (meters < 1000) "${(meters / 10).roundToInt() * 10} m" else "%.1f km".format(Locale.ROOT, meters / 1000)

fun snapX(x: Int, windowWidth: Int, screenWidth: Int): Int =
    if (x + windowWidth / 2 < screenWidth / 2) 0 else max(0, screenWidth - windowWidth)

/** Finds a crash in accelerometer data. A motorcycle needs a longer, stronger hit so that bumps are ignored. */
class ImpactDetector(motorcycle: Boolean) {
    private val limitG = if (motorcycle) 4.0 else 2.5
    private val needMs = if (motorcycle) 24L else 8L
    private var aboveSince = -1L
    private var quietUntil = 0L

    fun sample(timeMs: Long, x: Float, y: Float, z: Float): Boolean {
        val g = abs(sqrt((x * x + y * y + z * z).toDouble()) / 9.80665 - 1.0)
        if (g < limitG) { aboveSince = -1; return false }
        if (aboveSince < 0) aboveSince = timeMs
        if (timeMs < quietUntil || timeMs - aboveSince < needMs) return false
        quietUntil = timeMs + 10_000
        return true
    }
}

/** Vlog mode: normal speed for interesting moments, fast on a plain road. */
class VlogRules(private val holdMs: Long = 10_000) {
    private var interestingUntil = 0L
    fun mark(nowMs: Long) { interestingUntil = nowMs + holdMs }
    fun speed(nowMs: Long, roadSpeed: Float): Float = if (nowMs < interestingUntil) 1f else roadSpeed
}

data class SprintResult(val fromKmh: Int, val toKmh: Int, val seconds: Double)
data class BrakeResult(val startKmh: Int, val seconds: Double, val meters: Double, val decelG: Double)

/** Sprint and braking timers from GPS speed. Results are approximate: GPS reports about once a second. */
class SportMeter(var customTarget: Int = 80) {
    private var last: Pair<Long, Double>? = null
    private var launchAt = -1.0
    private val done = mutableSetOf<Int>()
    private var brakeStart: Pair<Long, Double>? = null
    private var brakeMeters = 0.0
    val sprints = mutableListOf<SprintResult>()
    var brake: BrakeResult? = null
        private set

    fun sample(timeMs: Long, kmh: Double) {
        val prev = last
        last = timeMs to kmh
        if (prev == null || timeMs <= prev.first) return
        val (t0, v0) = prev
        if (kmh < 1.0) { launchAt = -1.0; done.clear() }
        if (v0 < 1.0 && kmh >= 1.0) launchAt = cross(t0, v0, timeMs, kmh, 1.0)
        if (launchAt >= 0) for (target in setOf(50, 100, 200, customTarget)) {
            if (target !in done && v0 < target && kmh >= target) {
                done += target
                sprints.add(0, SprintResult(0, target, (cross(t0, v0, timeMs, kmh, target.toDouble()) - launchAt) / 1000))
            }
        }
        val dt = (timeMs - t0) / 1000.0
        val decel = (v0 - kmh) / 3.6 / dt
        if (brakeStart == null && decel > 2.5) { brakeStart = prev; brakeMeters = 0.0 }
        brakeStart?.let { (bt, bv) ->
            if (decel > 0.5) brakeMeters += (v0 + kmh) / 2 / 3.6 * dt
            if (kmh < 1.0 || decel <= 0.5) {
                val end = if (kmh < 1.0) timeMs else t0
                val vEnd = if (kmh < 1.0) kmh else v0
                val s = (end - bt) / 1000.0
                if (s > 0) brake = BrakeResult(bv.roundToInt(), s, brakeMeters, (bv - vEnd) / 3.6 / s / 9.80665)
                brakeStart = null
            }
        }
    }

    private fun cross(t0: Long, v0: Double, t1: Long, v1: Double, v: Double) = t0 + (v - v0) / (v1 - v0) * (t1 - t0)
}

object Timing {
    /** Time for the last picture before [end], so that repeating the gap before it ends exactly at [end]. */
    fun lastFrameUs(previous: Long, own: Long, end: Long): Long = if (own > previous && end > own) (previous + end) / 2 else own
}

/** Compares versions such as 0.1.2; a suffix such as "-test" is ignored. */
fun isNewer(candidate: String, installed: String): Boolean {
    fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
    val a = parts(candidate); val b = parts(installed)
    for (i in 0 until maxOf(a.size, b.size)) { val d = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }; if (d != 0) return d > 0 }
    return false
}
