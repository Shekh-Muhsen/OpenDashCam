package io.github.shekhmuhsen.opendashcam.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max

data class GeoPos(val lat: Double, val lon: Double)

/** [command] uses BRouter's numbers. */
data class Turn(val index: Int, val command: Int, val exit: Int)

class Route(val points: List<GeoPos>, val turns: List<Turn>, val seconds: Int) {
    val along: DoubleArray = DoubleArray(points.size).also { for (i in 1 until points.size) it[i] = it[i - 1] + meters(points[i - 1], points[i]) }
    val meters: Double get() = along.lastOrNull() ?: 0.0
}

data class NavInfo(
    val turn: Turn?, val toTurn: Double, val remaining: Double, val secondsLeft: Int, val offRoute: Boolean, val arrived: Boolean,
)

fun meters(a: GeoPos, b: GeoPos): Double {
    val k = cos(Math.toRadians((a.lat + b.lat) / 2))
    return hypot((b.lat - a.lat) * 111_195, (b.lon - a.lon) * 111_195 * k)
}

fun bearing(a: GeoPos, b: GeoPos): Double {
    val k = cos(Math.toRadians(a.lat))
    return (Math.toDegrees(atan2((b.lon - a.lon) * k, b.lat - a.lat)) + 360) % 360
}

/** Follows one route. Feed it every GPS position. */
class RouteFollower(val route: Route) {
    private var segment = 0
    private var offCount = 0

    fun update(p: GeoPos): NavInfo {
        val pts = route.points
        var best = Double.MAX_VALUE
        var bestSeg = segment
        var along = 0.0
        fun scan(range: IntRange) {
            for (i in range) {
                val a = pts[i]; val b = pts[i + 1]
                val k = cos(Math.toRadians(a.lat))
                val bx = (b.lon - a.lon) * k; val by = b.lat - a.lat
                val px = (p.lon - a.lon) * k; val py = p.lat - a.lat
                val len = bx * bx + by * by
                val t = if (len == 0.0) 0.0 else ((px * bx + py * by) / len).coerceIn(0.0, 1.0)
                val d = hypot(px - t * bx, py - t * by) * 111_195
                if (d < best) { best = d; bestSeg = i; along = route.along[i] + t * (route.along[i + 1] - route.along[i]) }
            }
        }
        scan(max(0, segment - 3)..minOf(pts.size - 2, segment + 60))
        if (best > OFF_METERS) scan(0..pts.size - 2)
        segment = bestSeg
        offCount = if (best > OFF_METERS) offCount + 1 else 0
        val turn = route.turns.firstOrNull { route.along[it.index] > along + 5 && it.command != 1 }
        val left = route.meters - along
        val share = if (route.meters > 0) left / route.meters else 0.0
        return NavInfo(
            turn, (turn?.let { route.along[it.index] } ?: route.meters) - along, left,
            (route.seconds * share).toInt(), offCount >= 3, left < 25,
        )
    }

    private companion object { const val OFF_METERS = 45.0 }
}

object Phrases {
    fun turn(command: Int, exit: Int, bangla: Boolean): String = when (command) {
        2 -> if (bangla) "বামে ঘুরুন" else "turn left"
        3 -> if (bangla) "সামান্য বামে যান" else "turn slightly left"
        4 -> if (bangla) "তীক্ষ্ণ বামে ঘুরুন" else "turn sharply left"
        5 -> if (bangla) "ডানে ঘুরুন" else "turn right"
        6 -> if (bangla) "সামান্য ডানে যান" else "turn slightly right"
        7 -> if (bangla) "তীক্ষ্ণ ডানে ঘুরুন" else "turn sharply right"
        8 -> if (bangla) "বাম দিকে থাকুন" else "keep left"
        9 -> if (bangla) "ডান দিকে থাকুন" else "keep right"
        10, 11, 15 -> if (bangla) "ইউ টার্ন নিন" else "make a U-turn"
        13, 14 -> if (bangla) "গোলচত্বরে $exit নম্বর পথ দিয়ে বের হন" else "at the roundabout, take exit $exit"
        17 -> if (bangla) "বামের পথ দিয়ে বের হন" else "take the exit on the left"
        18 -> if (bangla) "ডানের পথ দিয়ে বের হন" else "take the exit on the right"
        else -> if (bangla) "সোজা যান" else "continue straight"
    }

    fun ahead(meters: Double, turn: String, bangla: Boolean): String {
        val d = if (meters >= 950) (if (bangla) "%.1f কিলোমিটার" else "%.1f kilometers").format(java.util.Locale.ROOT, meters / 1000)
        else "${(meters / 50).toInt().coerceAtLeast(1) * 50} ${if (bangla) "মিটার" else "meters"}"
        return if (bangla) "$d পরে $turn" else "In $d, $turn"
    }

    fun arrow(command: Int): String = when (command) {
        2, 4 -> "↰"; 3, 8, 17 -> "↖"; 5, 7 -> "↱"; 6, 9, 18 -> "↗"; 10, 11, 15 -> "⤵"; 13, 14 -> "↻"; else -> "↑"
    }
}

/** Decides when to speak: once early and once at the turn. */
class TurnAnnouncer(private val bangla: Boolean) {
    private var early = -1
    private var near = -1

    fun next(info: NavInfo, metersPerSecond: Double): String? {
        val turn = info.turn ?: return null
        val phrase = Phrases.turn(turn.command, turn.exit, bangla)
        if (info.toTurn < max(30.0, metersPerSecond * 4)) {
            if (near == turn.index) return null
            near = turn.index; early = turn.index
            return phrase
        }
        if (info.toTurn < max(200.0, metersPerSecond * 22) && early != turn.index) {
            early = turn.index
            return Phrases.ahead(info.toTurn, phrase, bangla)
        }
        return null
    }
}
