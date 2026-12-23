package io.github.shekhmuhsen.opendashcam

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.camera.view.PreviewView
import androidx.core.content.edit
import androidx.lifecycle.Observer
import kotlin.math.roundToInt

/** Live camera and controls over any app. Drag to move, pinch to resize, double-tap to shrink. */
class FloatingWindow(
    base: Context,
    private val onPauseResume: () -> Unit,
    private val onStop: () -> Unit,
    private val onOpenApp: () -> Unit,
) {
    private val context: Context = if (Build.VERSION.SDK_INT >= 30) {
        val display = base.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        base.createDisplayContext(display)
            .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    } else {
        base
    }
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val prefs = base.getSharedPreferences("floating", Context.MODE_PRIVATE)
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).roundToInt()

    private var width = prefs.getInt("width", dp(200))
    private var small = false
    private var shown = false

    private val camera = PreviewView(context).apply {
        // TextureView mode: SurfaceView does not resize or clip cleanly inside an overlay window.
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        contentDescription = context.getString(R.string.camera_preview)
    }
    private val streamObserver = Observer<PreviewView.StreamState> { LabState.log("Floating camera picture: $it") }
    private val status = TextView(context).apply {
        textSize = 16f
        setPadding(dp(8), dp(4), dp(8), dp(4))
        setBackgroundColor(context.getColor(R.color.panel))
    }
    private val pauseButton = button(R.string.pause) { onPauseResume() }
    private val controls = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        val share = LinearLayout.LayoutParams(0, dp(56), 1f)
        addView(pauseButton, share)
        addView(button(R.string.open_app) { onOpenApp() }, share)
        addView(button(R.string.stop) { onStop() }, share)
    }
    private val cameraBox = FrameLayout(context).apply {
        addView(camera, FrameLayout.LayoutParams(-1, -1))
        addView(status, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))
    }
    private val root = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(context.getColor(R.color.panel))
        addView(cameraBox, LinearLayout.LayoutParams(-1, 0, 1f))
        addView(controls, LinearLayout.LayoutParams(-1, -2))
    }

    // Starts at the lower left: navigation apps show the next turn at the top.
    private val params = WindowManager.LayoutParams(
        width, heightFor(width),
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = prefs.getInt("x", 0)
        y = prefs.getInt("y", context.resources.displayMetrics.heightPixels / 2)
    }

    init {
        attachGestures()
    }

    fun show() {
        if (shown) return
        keepOnScreen()
        windowManager.addView(root, params)
        shown = true
        CameraHub.show(camera.surfaceProvider)
        camera.previewStreamState.observeForever(streamObserver)
        cameraBox.post {
            val at = IntArray(2).also { cameraBox.getLocationOnScreen(it) }
            LabState.log("Floating camera at ${at[0]},${at[1]} size ${cameraBox.width}x${cameraBox.height}")
        }
    }

    fun hide() {
        if (!shown) return
        camera.previewStreamState.removeObserver(streamObserver)
        windowManager.removeView(root)
        shown = false
    }

    fun update(ui: LabUi) {
        val paused = ui.phase == Phase.PAUSED
        status.text = context.getString(if (paused) R.string.paused else R.string.rec, formatTime(ui.elapsedMs))
        status.setTextColor(if (paused) context.getColor(R.color.amber) else Color.WHITE)
        pauseButton.setText(if (paused) R.string.resume else R.string.pause)
    }

    private fun heightFor(w: Int) = if (small) dp(48) else w * 9 / 16 + dp(56)

    private fun button(label: Int, action: () -> Unit) = Button(context).apply {
        setText(label)
        textSize = 12f
        isAllCaps = false
        setPadding(0, 0, 0, 0)
        setOnClickListener { action() }
    }

    private fun keepOnScreen() {
        val metrics = context.resources.displayMetrics
        params.width = if (small) dp(120) else width.coerceIn(dp(180), maxOf(dp(180), metrics.widthPixels))
        params.height = heightFor(params.width)
        params.x = snapX(params.x, params.width, metrics.widthPixels)
        params.y = params.y.coerceIn(0, maxOf(0, metrics.heightPixels - params.height))
    }

    private fun apply() {
        if (shown) windowManager.updateViewLayout(root, params)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachGestures() {
        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var pinching = false
        val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                pinching = true
                return !small
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val limit = maxOf(dp(180), context.resources.displayMetrics.widthPixels)
                width = (width * detector.scaleFactor).roundToInt().coerceIn(dp(180), limit)
                params.width = width
                params.height = heightFor(width)
                apply()
                return true
            }
        })
        val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true

            override fun onDoubleTap(e: MotionEvent): Boolean {
                small = !small
                controls.visibility = if (small) View.GONE else View.VISIBLE
                keepOnScreen()
                apply()
                return true
            }
        })
        cameraBox.setOnTouchListener { _, e ->
            pinch.onTouchEvent(e)
            taps.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pinching = false
                    startX = params.x
                    startY = params.y
                    touchX = e.rawX
                    touchY = e.rawY
                }
                MotionEvent.ACTION_MOVE -> if (!pinching) {
                    params.x = startX + (e.rawX - touchX).roundToInt()
                    params.y = startY + (e.rawY - touchY).roundToInt()
                    apply()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    keepOnScreen()
                    apply()
                    prefs.edit { putInt("x", params.x); putInt("y", params.y); putInt("width", width) }
                }
            }
            true
        }
    }
}
