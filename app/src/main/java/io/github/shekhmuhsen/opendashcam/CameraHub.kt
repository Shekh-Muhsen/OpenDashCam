package io.github.shekhmuhsen.opendashcam

import android.content.Context
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner

/** Owns the one camera session and moves its picture between the full screen and the floating window. Main thread only. */
object CameraHub {
    private val preview = Preview.Builder().build()

    fun bind(context: Context, owner: LifecycleOwner) {
        val app = context.applicationContext
        val future = ProcessCameraProvider.getInstance(app)
        future.addListener({
            if (owner.lifecycle.currentState == Lifecycle.State.DESTROYED) return@addListener
            try {
                val provider = future.get()
                val selector = if (provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
                    CameraSelector.DEFAULT_BACK_CAMERA
                } else {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                }
                provider.unbindAll()
                provider.bindToLifecycle(owner, selector, preview).cameraInfo.cameraState.observe(owner) { state ->
                    state.error?.let { LabState.log("Camera error code ${it.code}, state ${state.type}", it.cause) }
                }
            } catch (e: Exception) {
                LabState.log("Camera could not start", e)
            }
        }, ContextCompat.getMainExecutor(app))
    }

    fun show(surfaceProvider: Preview.SurfaceProvider) {
        preview.surfaceProvider = surfaceProvider
    }
}
