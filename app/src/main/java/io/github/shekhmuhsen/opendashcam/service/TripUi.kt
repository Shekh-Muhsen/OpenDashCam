package io.github.shekhmuhsen.opendashcam.service

import io.github.shekhmuhsen.opendashcam.core.GeoPos
import io.github.shekhmuhsen.opendashcam.core.NavInfo
import kotlinx.coroutines.flow.MutableStateFlow

enum class Phase { IDLE, STARTING, RECORDING, PAUSED, SAVING }

data class TripUi(
    val phase: Phase = Phase.IDLE,
    val google: Boolean = false,
    val screenSource: Boolean = false,
    val speed: Float = 1f,
    val mbps: Double = 0.0,
    val recordedMs: Long = 0,
    val videoMs: Long = 0,
    val pausedMs: Long = 0,
    val kmh: Double = 0.0,
    val meters: Double = 0.0,
    val topKmh: Double = 0.0,
    val altitude: Double? = null,
    val position: GeoPos? = null,
    val heading: Float = 0f,
    val gps: Boolean = false,
    val battery: Int = 100,
    val freeBytes: Long = 0,
    val mic: Boolean = false,
    val locked: Boolean = false,
    val boost: Boolean = false,
    val impact: Boolean = false,
    val street: String = "",
    val nav: NavInfo? = null,
    val message: String = "",
    val width: Int = 720,
    val height: Int = 1280,
) {
    val active get() = phase == Phase.RECORDING || phase == Phase.PAUSED
    val paused get() = phase == Phase.PAUSED
}

/** Trip state shared by the service, the screens and the floating window. */
object TripBus {
    val ui = MutableStateFlow(TripUi())
    val screenVisible = MutableStateFlow(false)
}
