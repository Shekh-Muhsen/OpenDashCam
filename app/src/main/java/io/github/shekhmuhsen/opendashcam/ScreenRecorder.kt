package io.github.shekhmuhsen.opendashcam

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import java.io.File

/**
 * Records one MediaProjection session. Pausing detaches the encoder but keeps the session,
 * because Android 14+ allows only one virtual display for each user consent.
 */
class ScreenRecorder(
    private val context: Context,
    private val projection: MediaProjection,
    private val output: File,
    private val onEndedBySystem: () -> Unit,
    private val onError: (String) -> Unit,
) {
    private var recorder: MediaRecorder? = null
    private var display: VirtualDisplay? = null
    private var finished = false

    private val callback = object : MediaProjection.Callback() {
        override fun onStop() {
            if (!finished) onEndedBySystem()
        }

        override fun onCapturedContentResize(width: Int, height: Int) = LabState.log("Captured size $width x $height")

        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) =
            LabState.log("Captured content visible: $isVisible")
    }

    fun start() {
        projection.registerCallback(callback, Handler(Looper.getMainLooper()))
        val (screenWidth, screenHeight) = screenSize()
        val size = fitVideoSize(screenWidth, screenHeight)
        LabState.log("Screen $screenWidth x $screenHeight, video ${size.width} x ${size.height}")

        @Suppress("DEPRECATION")
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
        recorder = r
        r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        r.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        r.setVideoSize(size.width, size.height)
        r.setVideoFrameRate(30)
        r.setVideoEncodingBitRate(4_000_000)
        r.setOutputFile(output.absolutePath)
        r.setOnErrorListener { _, what, extra -> onError("Encoder error $what/$extra") }
        r.prepare()
        r.start()
        display = projection.createVirtualDisplay(
            "OpenDashCam", size.width, size.height, context.resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, null,
        )
    }

    fun pause() {
        recorder?.pause()
        display?.surface = null
    }

    fun resume() {
        val r = recorder ?: return
        r.resume()
        display?.surface = r.surface
    }

    /** Returns true when the file is a complete video. */
    fun finish(): Boolean {
        if (finished) return false
        finished = true
        val ok = try {
            recorder?.stop()
            recorder != null
        } catch (e: RuntimeException) {
            LabState.log("No usable video was written", e)
            false
        }
        recorder?.release()
        display?.release()
        projection.unregisterCallback(callback)
        projection.stop()
        return ok
    }

    private fun screenSize(): Pair<Int, Int> {
        val wm = context.getSystemService(WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.maximumWindowMetrics.bounds
            return b.width() to b.height()
        }
        val metrics = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        return metrics.widthPixels to metrics.heightPixels
    }
}
