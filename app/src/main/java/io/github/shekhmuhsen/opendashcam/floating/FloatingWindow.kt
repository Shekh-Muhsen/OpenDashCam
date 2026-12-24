package io.github.shekhmuhsen.opendashcam.floating

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.hardware.display.DisplayManager
import android.text.TextUtils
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
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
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

/** Live camera and controls over any app. Drag, pinch to resize, minimise to a small speed bubble. */
@SuppressLint("ViewConstructor")
class FloatingWindow(base: Context, engine: GlEngine, private val settings: Settings, private val google: Boolean, private val send: (Command) -> Unit) {
    private val context: Context = base.createDisplayContext(
        base.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY),
    ).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val prefs = base.getSharedPreferences("floating", Context.MODE_PRIVATE)
    private fun dp(v: Int) = (v * context.resources.displayMetrics.density).roundToInt()

    private val panel = context.getColor(R.color.float_panel)
    private val soft = context.getColor(R.color.float_button)
    private val red = context.getColor(R.color.rec)
    private val amber = context.getColor(R.color.amber)
    private val ink = context.getColor(R.color.ink)

    private val mainHeight = dp(if (settings[K.motorcycle]) 68 else 56)
    private val toolHeight = dp(if (settings[K.motorcycle]) 56 else 48)
    private val gap = dp(6)

    private var width = prefs.getInt("width", dp(230))
    private var small = false
    private var shown = false
    private var ratio = 9f / 16
    private var openedAt = 0L

    private val camera = EngineView(context, engine, overlay = !google)
    private val dot = View(context)
    private val time = label(13f)
    private val status = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8), dp(4), dp(10), dp(4))
        background = round(panel, 14)
        addView(dot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(6) })
        addView(time)
    }
    private val speed = label(20f).apply { setPadding(dp(10), dp(2), dp(10), dp(2)); background = round(panel, 14) }
    private val minimise = tool(R.drawable.ic_minimize, tr("Make small", "ছোট করুন")) { shrink(true) }.apply { background = pressed(panel, 16) }
    private val bubble = label(20f).apply { gravity = Gravity.CENTER; visibility = View.GONE; setBackgroundColor(ink) }

    private val pause = action(R.drawable.ic_pause, tr("Pause", "বিরতি"), amber, ink) { send(Command.TOGGLE) }
    private val stop = action(R.drawable.ic_stop, tr("Stop", "থামান"), red, Color.WHITE) { ask(true) }
    private val mute = tool(R.drawable.ic_mic, tr("Microphone", "মাইক")) { send(Command.MUTE) }
    private val lock = tool(R.drawable.ic_lock, tr("Lock clip", "ক্লিপ লক")) { send(Command.LOCK) }

    private val buttons = column(
        row(mainHeight, pause, stop),
        row(toolHeight, *listOfNotNull(
            tool(R.drawable.ic_star, tr("Highlight", "হাইলাইট")) { send(Command.HIGHLIGHT) }, lock, mute,
            if (google) tool(R.drawable.ic_screen, tr("Camera only or screen", "শুধু ক্যামেরা বা স্ক্রিন")) { send(Command.CAMERA_ONLY) } else null,
            tool(R.drawable.ic_open, tr("Open app", "অ্যাপ খুলুন")) { send(Command.OPEN) },
        ).toTypedArray()),
    )

    // Yes is on the left, away from the Stop button, so a double tap cannot end a recording.
    private val yes = action(R.drawable.ic_stop, tr("Stop", "থামান"), red, Color.WHITE) { send(Command.STOP) }
    private val question = column(
        label(14f).apply { text = tr("Stop and save?", "থামিয়ে সেভ করবেন?"); gravity = Gravity.CENTER; layoutParams = LinearLayout.LayoutParams(-1, toolHeight) },
        row(mainHeight, yes, action(0, tr("No", "না"), soft, Color.WHITE) { ask(false) }),
    ).apply { visibility = View.GONE }
    private val forget = Runnable { ask(false) }

    private val controls = FrameLayout(context).apply {
        setPadding(gap / 2, gap / 2, gap / 2, gap / 2)
        addView(buttons); addView(question)
    }
    private val cameraBox = FrameLayout(context).apply {
        addView(camera, FrameLayout.LayoutParams(-1, -1))
        addView(status, corner(Gravity.TOP or Gravity.START))
        addView(speed, corner(Gravity.BOTTOM or Gravity.START))
        addView(minimise, corner(Gravity.TOP or Gravity.END).apply { width = dp(40); height = dp(32) })
        addView(bubble, FrameLayout.LayoutParams(-1, -1))
    }
    private val root = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = round(ink, 18)
        clipToOutline = true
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
        // A tall video would hide the map below it, so the window shows only its upper part.
        val full = videoHeight / videoWidth.toFloat()
        ratio = full.coerceAtMost(1.2f)
        camera.addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
            val w = (r - l).toFloat(); val h = (b - t).toFloat(); val tall = full / ratio
            camera.setTransform(Matrix().apply {
                // The time and date in the video would lie under the window's own labels, so that strip is left out.
                if (tall > 1.1f) { setScale(1f, tall); if (!google) postTranslate(0f, -.06f * h * tall) }
                else if (!google) setScale(1.1f, 1.1f, w / 2, h)
            })
        }
        params.alpha = settings[K.floatAlpha] / 100f
        keepOnScreen()
        windowManager.addView(root, params)
        shown = true
        where("camera", cameraBox); where("stop", stop)
    }

    fun hide() { if (shown) { shown = false; root.removeCallbacks(forget); windowManager.removeView(root) } }

    fun update(ui: TripUi) {
        val now = if (settings[K.mph]) "${(ui.kmh / 1.609344).roundToInt()} mph" else "${ui.kmh.roundToInt()} km/h"
        time.text = if (ui.paused) tr("PAUSED", "বিরতি") + " " + formatTime(ui.pausedMs) else formatTime(ui.recordedMs)
        speed.text = now
        bubble.text = if (ui.paused) tr("PAUSED", "বিরতি") else now
        val color = if (ui.paused) amber else Color.WHITE
        time.setTextColor(color); bubble.setTextColor(color)
        dot.background = round(if (ui.paused) amber else red, 4)
        dot.alpha = if (ui.paused || dot.alpha < 1f) 1f else .35f
        face(pause, if (ui.paused) R.drawable.ic_play else R.drawable.ic_pause, if (ui.paused) tr("Resume", "শুরু") else tr("Pause", "বিরতি"), ink)
        mute.setImageResource(if (ui.mic) R.drawable.ic_mic else R.drawable.ic_mic_off)
        mute.contentDescription = if (ui.mic) tr("Mic off", "মাইক বন্ধ") else tr("Mic on", "মাইক চালু")
        mute.alpha = if (ui.mic) 1f else .6f
        lock.setColorFilter(if (ui.locked) amber else Color.WHITE)
    }

    /** Asks before stopping, and goes back by itself when nobody answers. */
    private fun ask(open: Boolean) {
        root.removeCallbacks(forget)
        buttons.visibility = if (open) View.INVISIBLE else View.VISIBLE
        question.visibility = if (open) View.VISIBLE else View.GONE
        if (open) { root.postDelayed(forget, 8_000); where("confirm", yes) }
    }

    private fun shrink(on: Boolean) {
        small = on
        ask(false)
        controls.visibility = if (on) View.GONE else View.VISIBLE
        bubble.visibility = if (on) View.VISIBLE else View.GONE
        keepOnScreen(); apply()
    }

    /** Lets the emulator test find the window, which Android's screen reader tools leave out. */
    private fun where(name: String, view: View) {
        view.post {
            val at = IntArray(2).also(view::getLocationOnScreen)
            Log.i("OpenDashCam", "Floating $name at ${at[0]},${at[1]} size ${view.width}x${view.height}")
        }
    }

    // ---- look

    private fun round(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }

    private fun pressed(color: Int, radius: Int) =
        RippleDrawable(ColorStateList.valueOf(context.getColor(R.color.ripple)), round(color, radius), round(Color.WHITE, radius))

    private fun corner(where: Int) = FrameLayout.LayoutParams(-2, -2, where).apply { setMargins(dp(8), dp(8), dp(8), dp(8)) }

    private fun label(size: Float) = TextView(context).apply {
        textSize = size; setTextColor(Color.WHITE); maxLines = 1; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        fontFeatureSettings = "tnum"
    }

    /** A large button with a picture and a word. */
    private fun action(icon: Int, text: String, back: Int, front: Int, click: () -> Unit) = LinearLayout(context).apply {
        gravity = Gravity.CENTER
        background = pressed(back, 14)
        addView(ImageView(context), LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(4) })
        addView(label(15f).apply { ellipsize = TextUtils.TruncateAt.END })
        face(this, icon, text, front)
        setOnClickListener { click() }
    }

    private fun face(button: LinearLayout, icon: Int, text: String, front: Int) {
        (button.getChildAt(0) as ImageView).apply {
            visibility = if (icon == 0) View.GONE else View.VISIBLE
            if (icon != 0) setImageResource(icon)
            setColorFilter(front)
        }
        (button.getChildAt(1) as TextView).apply { this.text = text; setTextColor(front) }
        button.contentDescription = text
    }

    private fun tool(icon: Int, description: String, click: () -> Unit) = ImageButton(context).apply {
        setImageResource(icon); setColorFilter(Color.WHITE); contentDescription = description
        scaleType = ImageView.ScaleType.CENTER_INSIDE; setPadding(0, 0, 0, 0); minimumWidth = 0
        background = pressed(soft, 12); setOnClickListener { click() }
    }

    private fun row(height: Int, vararg views: View) = LinearLayout(context).apply {
        layoutParams = LinearLayout.LayoutParams(-1, height)
        views.forEach { addView(it, LinearLayout.LayoutParams(0, -1, 1f).apply { setMargins(gap / 2, gap / 2, gap / 2, gap / 2) }) }
    }

    private fun column(vararg views: View) = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; views.forEach(::addView) }

    // ---- size and place

    private fun size() {
        val metrics = context.resources.displayMetrics
        val limit = maxOf(dp(200), minOf(metrics.widthPixels, metrics.heightPixels))
        width = width.coerceIn(dp(200), limit)
        params.width = if (small) dp(120) else width
        params.height = if (small) dp(52) else (width * ratio).toInt() + mainHeight + toolHeight + 2 * (gap / 2)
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
            override fun onSingleTapUp(e: MotionEvent): Boolean { if (small) { shrink(false); openedAt = e.eventTime }; return true }
            override fun onDoubleTap(e: MotionEvent): Boolean { if (!small && e.eventTime - openedAt > 600) shrink(true); return true }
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
