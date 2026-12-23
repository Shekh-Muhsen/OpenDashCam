package io.github.shekhmuhsen.opendashcam.engine

import android.content.Context
import android.util.Log
import android.util.Range
import android.util.Size
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.CompositionSettings
import androidx.camera.core.ConcurrentCamera.SingleCameraConfig
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.shekhmuhsen.opendashcam.data.K
import io.github.shekhmuhsen.opendashcam.data.Settings
import javax.inject.Inject
import javax.inject.Singleton

/** One camera session with its own lifecycle, so neither the screen nor the floating window can end it. Main thread only. */
@Singleton
class CameraHub @Inject constructor(
    @ApplicationContext private val context: Context, private val engine: GlEngine, private val settings: Settings,
) : LifecycleOwner {
    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry
    private val main = ContextCompat.getMainExecutor(context)
    private val users = mutableSetOf<String>()
    private var bound: String? = null
    var slowMotion = 1f
        private set
    var slowSpeeds: List<Float> = emptyList()
        private set
    var dualSupported = false
        private set

    init { registry.currentState = Lifecycle.State.CREATED }

    /** The camera runs while at least one user (screen or recording) needs it. */
    fun use(user: String, on: Boolean) {
        if (on) users += user else users -= user
        if (users.isEmpty()) registry.currentState = Lifecycle.State.CREATED
        else { registry.currentState = Lifecycle.State.STARTED; bind() }
    }

    fun setSlowMotion(speed: Float) { slowMotion = if (speed in slowSpeeds) speed else 1f; if (users.isNotEmpty()) bind() }

    fun rebind() { if (users.isNotEmpty()) bind() }

    private fun bind() {
        val dual = settings[K.dual]
        val wanted = "$dual/${settings[K.stabilize]}/$slowMotion"
        engine.sideBySide = dual == "SIDE"
        if (wanted == bound) return
        bound = wanted
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val provider = future.get()
                provider.unbindAll()
                val back = if (provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
                val info = provider.getCameraInfo(back)
                val fastest = info.supportedFrameRateRanges.maxOfOrNull { it.upper } ?: 30
                slowSpeeds = listOf(0.5f to 60, 0.25f to 120).filter { fastest >= it.second }.map { it.first }
                val pairs = provider.availableConcurrentCameraInfos
                dualSupported = pairs.isNotEmpty()
                if (dual != "OFF" && dualSupported) {
                    val infos = pairs.first().sortedBy { if (it.lensFacing == CameraSelector.LENS_FACING_BACK) 0 else 1 }
                    provider.bindToLifecycle(infos.take(2).mapIndexed { i, c ->
                        val group = UseCaseGroup.Builder().addUseCase(preview(c, i == 1, 1f)).build()
                        SingleCameraConfig(c.cameraSelector, group, CompositionSettings.DEFAULT, this)
                    })
                } else {
                    provider.bindToLifecycle(this, back, preview(info, false, slowMotion))
                }
            } catch (e: Exception) {
                bound = null
                Log.e("OpenDashCam", "Camera could not start", e)
            }
        }, main)
    }

    private fun preview(info: CameraInfo, isSecond: Boolean, slow: Float): Preview {
        val builder = Preview.Builder().setResolutionSelector(
            ResolutionSelector.Builder().setResolutionStrategy(
                ResolutionStrategy(Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER),
            ).build(),
        )
        if (slow < 1f) builder.setTargetFrameRate(Range((30 / slow).toInt(), (30 / slow).toInt()))
        else if (settings[K.stabilize] && !isSecond && Preview.getPreviewCapabilities(info).isStabilizationSupported) {
            builder.setPreviewStabilizationEnabled(true)
        }
        return builder.build().apply {
            setSurfaceProvider(main) { request ->
                val size = request.resolution
                engine.cameraSurface(isSecond, size.width, size.height, info.sensorRotationDegrees) { surface ->
                    request.provideSurface(surface, main) { engine.releaseCamera(surface) }
                }
            }
        }
    }
}
