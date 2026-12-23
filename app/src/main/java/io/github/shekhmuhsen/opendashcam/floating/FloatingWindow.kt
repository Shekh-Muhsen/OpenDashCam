package io.github.shekhmuhsen.opendashcam.floating

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.util.Log
import android.view.Display
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.edit
import io.github.shekhmuhsen.opendashcam.R
import io.github.shekhmuhsen.opendashcam.core.formatTime
import io.github.shekhmuhsen.opendashcam.core.snapX
import io.github.shekhmuhsen.opendashcam.data.K
import io.github.shekhmuhsen.opendashcam.data.Settings
import io.github.shekhmuhsen.opendashcam.engine.GlEngine
import io.github.shekhmuhsen.opendashcam.service.TripUi
import io.github.shekhmuhsen.opendashcam.tr
import kotlin.math.roundToInt

/** Sends camera pictures from the engine to a TextureView for as long as the view exists. */
class EngineView(context: Context, private val engine: GlEngine, private val overlay: Boolean) :
    TextureView(context), TextureView.SurfaceTextureListener {
    private var surface: Surface? = null

    init { surfaceTextureListener = this; contentDescription = tr("Live camera", "সরাসরি ক্যামেরা") }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
        surface = Surface(st).also { engine.setPreview(it, w, h, overlay) }
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) { surface?.let { engine.setPreview(it, w, h, overlay) } }

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        surface?.let { engine.clearPreview(it); it.release() }
        surface = null
        return true
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit

    /** Takes the picture back after another view used it. */
    fun attach() { surface?.let { engine.setPreview(it, width, height, overlay) } }
}

enum class Command { TOGGLE, STOP, LOCK, HIGHLIGHT, MUTE, OPEN, CAMERA_ONLY }

/** Live camera and controls over any app. Drag, pinch to resize, double-tap for a speed bubble. */
@SuppressLint("ViewConstructor")
class FloatingWindow(base: Context, engine: GlEngine, private val settings: Settings, private val google: Boolean, private val send: (Command) -> Unit) {
    private val context: Context = base.createDisplayContext(
        base.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY),
    ).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val prefs = base.getSharedPreferences("floating", Context.MODE_PRIVATE)
    private fun dp(v: Int) = (v * context.resources.displayMetrics.density).roundToInt()

    private var width = prefs.getInt("width", dp(230))
    private var small = false
    private var shown = false
    private var ratio = 9f / 16

    private val camera = EngineView(context, engine, overlay = !google)
    private val status = label(15f)
    private val bubble = label(26f).apply { gravity = Gravity.CENTER; visibility = View.GONE }
    private val pause = button("⏸", tr("Pause", "বিরতি")) { send(Command.TOGGLE) }
    private val mute = button("🎤", tr("Microphone", "মাইক")) { send(Command.MUTE) }
    private val controls = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(row(pause, button("★", tr("Highlight", "হাইলাইট")) { send(Command.HIGHLIGHT) }, button("🔒", tr("Lock clip", "ক্লিপ লক")) { send(Command.LOCK) }))
        val last = button("■", tr("Stop: hold 2 seconds", "থামাতে ২ সেকেন্ড চেপে ধরুন")) {}
        hold(last) { send(Command.STOP) }
        last.setTextColor(context.getColor(R.color.rec))
        val open = button("↗", tr("Open app", "অ্যাপ খুলুন")) { send(Command.OPEN) }
        addView(if (google) row(mute, button("▣", tr("Camera only or screen", "শুধু ক্যামেরা বা স্ক্রিন")) { send(Command.CAMERA_ONLY) }, open, last) else row(mute, open, last))
    }
    private val cameraBox = FrameLayout(context).apply {
        addView(camera, FrameLayout.LayoutParams(-1, -1))
        addView(status, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))
        addView(bubble, FrameLayout.LayoutParams(-1, -1))
    }
    private val root = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(context.getColor(R.color.panel))
        addView(cameraBox, LinearLayout.LayoutParams(-1, 0, 1f))
        addView(controls, LinearLayout.LayoutParams(-1, -2))
    }

    // Starts at the lower left: navigation apps show the next turn at the top.
    private val params = WindowManager.LayoutParams(
        width, width, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = prefs.getInt("x", 0)
        y = prefs.getInt("y", (context.resources.displayMetrics.heightPixels * 0.42).toInt())
    }

    init { gestures() }

    fun show(videoWidth: Int, videoHeight: Int) {
        if (shown) return
        // A tall video would hide the map below it, so the window shows it only its upper part.
        val full = videoHeight / videoWidth.toFloat()
        ratio = full.coerceAtMost(1.2f)
        camera.setTransform(Matrix().apply { setScale(1f, full / ratio) })
        params.alpha = settings[K.floatAlpha] / 100f
        keepOnScreen()
        windowManager.addView(root, params)
        shown = true
        cameraBox.post {
            val at = IntArray(2).also(cameraBox::getLocationOnScreen)
            Log.i("OpenDashCam", "Floating camera at ${at[0]},${at[1]} size ${cameraBox.width}x${cameraBox.height}")
        }
    }

    fun hide() { if (shown) { shown = false; windowManager.removeView(root) } }

    fun update(ui: TripUi) {
        val speed = if (settings[K.mph]) "${(ui.kmh / 1.609344).roundToInt()} mph" else "${ui.kmh.roundToInt()} km/h"
        val time = if (ui.paused) tr("PAUSED", "বিরতি") + " " + formatTime(ui.pausedMs) else "REC " + formatTime(ui.recordedMs)
        status.text = "$time\n$speed"
        bubble.text = if (ui.paused) "⏸ $speed" else speed
        val color = if (ui.paused) context.getColor(R.color.amber) else Color.WHITE
        status.setTextColor(color); bubble.setTextColor(color)
        pause.text = if (ui.paused) "▶" else "⏸"
        pause.contentDescription = if (ui.paused) tr("Resume", "আবার শুরু") else tr("Pause", "বিরতি")
        mute.alpha = if (ui.mic) 1f else .45f
    }

    private fun label(size: Float) = TextView(context).apply {
        textSize = size; setTextColor(Color.WHITE); setPadding(dp(8), dp(3), dp(8), dp(3)); setBackgroundColor(context.getColor(R.color.panel))
    }

    private fun button(symbol: String, description: String, action: () -> Unit) = Button(context).apply {
        text = symbol; contentDescription = description; textSize = 20f; isAllCaps = false; minWidth = 0; minimumWidth = 0
        setPadding(0, 0, 0, 0); setTextColor(Color.WHITE); setBackgroundColor(Color.TRANSPARENT); setOnClickListener { action() }
    }

    private fun row(vararg buttons: View) = LinearLayout(context).apply {
        buttons.forEach { addView(it, LinearLayout.LayoutParams(0, dp(if (settings[K.motorcycle]) 64 else 52), 1f)) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun hold(view: View, action: () -> Unit) {
        val fire = Runnable { action() }
        view.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { v.isPressed = true; v.postDelayed(fire, 2_000) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { v.isPressed = false; v.removeCallbacks(fire) }
            }
            true
        }
    }

    private fun size() {
        val metrics = context.resources.displayMetrics
        val limit = maxOf(dp(190), minOf(metrics.widthPixels, metrics.heightPixels))
        width = width.coerceIn(dp(190), limit)
        params.width = if (small) dp(150) else width
        params.height = if (small) dp(56) else (width * ratio).toInt() + 2 * dp(if (settings[K.motorcycle]) 64 else 52)
    }

    private fun keepOnScreen() {
        size()
        val m = context.resources.displayMetrics
        params.x = snapX(params.x, params.width, m.widthPixels)
        params.y = params.y.coerceIn(0, maxOf(0, m.heightPixels - params.height))
    }

    private fun apply() { if (shown) windowManager.updateViewLayout(root, params) }

    @SuppressLint("ClickableViewAccessibility")
    private fun gestures() {
        var startX = 0; var startY = 0; var touchX = 0f; var touchY = 0f; var pinching = false
        val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean { pinching = true; return !small }
            override fun onScale(detector: ScaleGestureDetector): Boolean { width = (width * detector.scaleFactor).roundToInt(); size(); apply(); return true }
        })
        val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onDoubleTap(e: MotionEvent): Boolean {
                small = !small
                controls.visibility = if (small) View.GONE else View.VISIBLE
                bubble.visibility = if (small) View.VISIBLE else View.GONE
                keepOnScreen(); apply()
                return true
            }
        })
        cameraBox.setOnTouchListener { _, e ->
            pinch.onTouchEvent(e); taps.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { pinching = false; startX = params.x; startY = params.y; touchX = e.rawX; touchY = e.rawY }
                MotionEvent.ACTION_MOVE -> if (!pinching) {
                    params.x = startX + (e.rawX - touchX).roundToInt(); params.y = startY + (e.rawY - touchY).roundToInt(); apply()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    keepOnScreen(); apply()
                    prefs.edit { putInt("x", params.x); putInt("y", params.y); putInt("width", width) }
                }
            }
            true
        }
    }
}
