package io.github.shekhmuhsen.opendashcam

import android.os.Build
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.time.LocalTime
import java.time.temporal.ChronoUnit

enum class Phase { IDLE, RECORDING, PAUSED, SAVING }

enum class Layout { CAMERA_FULL, MAPS_FULL, ANY_APP }

data class LabUi(
    val phase: Phase = Phase.IDLE,
    val layout: Layout = Layout.CAMERA_FULL,
    val elapsedMs: Long = 0,
    val report: List<String> = emptyList(),
) {
    val active get() = phase == Phase.RECORDING || phase == Phase.PAUSED
}

/** Single source of truth shared by the service, the activity and the floating window. */
object LabState {
    val ui = MutableStateFlow(LabUi())
    val activityVisible = MutableStateFlow(false)

    fun log(message: String, error: Throwable? = null) {
        val line = "${LocalTime.now().truncatedTo(ChronoUnit.SECONDS)} $message" +
            (error?.let { " (${it.javaClass.simpleName}: ${it.message})" } ?: "")
        Log.i("OpenDashCam", line, error)
        ui.update { it.copy(report = (it.report + line).takeLast(200)) }
    }

    fun deviceLine() = "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
}
