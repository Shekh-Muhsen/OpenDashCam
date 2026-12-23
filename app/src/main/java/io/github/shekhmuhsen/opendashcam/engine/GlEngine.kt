package io.github.shekhmuhsen.opendashcam.engine

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max

enum class Source { CAMERA, SCREEN }

/**
 * Draws camera or screen frames once for the preview and once for the encoder, with the overlay on top.
 * Frames that the chosen speed does not need are dropped here, before any encoding.
 */
@Singleton
class GlEngine @Inject constructor() {
    private class Input(val texture: Int, val st: SurfaceTexture, val surface: Surface) {
        var width = 1; var height = 1
        val matrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
        var ready = false
    }

    private class Target(val surface: Surface, val egl: EGLSurface, val width: Int, val height: Int)

    private val thread = HandlerThread("gl", -8).apply { start() }
    private val handler = Handler(thread.looper)
    private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private lateinit var config: EGLConfig
    private var context = EGL14.EGL_NO_CONTEXT
    private var idle = EGL14.EGL_NO_SURFACE
    private var oes = 0
    private var flat = 0
    private var overlayTexture = 0
    private var hasOverlay = false

    private var main: Input? = null
    private var second: Input? = null
    private var screen: Input? = null
    private var preview: Target? = null
    private var previewOverlay = false
    private var clip: ClipEncoder? = null
    private var clipTarget: Target? = null

    @Volatile var source = Source.CAMERA
    @Volatile var rotation = 0
    @Volatile var sideBySide = false
    @Volatile var lastFrameNanos = 0L
        private set

    private val quad = floats(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
    private val uv = floats(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)
    private val uvFlipped = floats(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f)

    init { handler.post { setUp() } }

    private fun sync(block: () -> Unit) {
        if (Thread.currentThread() === thread) return block()
        val done = CountDownLatch(1)
        handler.post { try { block() } finally { done.countDown() } }
        done.await(3, TimeUnit.SECONDS)
    }

    private fun setUp() {
        val v = IntArray(2)
        EGL14.eglInitialize(display, v, 0, v, 1)
        val configs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        EGL14.eglChooseConfig(display, intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGLExt.EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE,
        ), 0, configs, 0, 1, n, 0)
        config = configs[0] ?: error("No OpenGL configuration")
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        idle = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(display, idle, idle, context)
        oes = program("#extension GL_OES_EGL_image_external : require\nprecision mediump float; varying vec2 t; uniform samplerExternalOES s; void main(){ gl_FragColor = texture2D(s, t); }")
        flat = program("precision mediump float; varying vec2 t; uniform sampler2D s; void main(){ gl_FragColor = texture2D(s, t); }")
        overlayTexture = texture(GLES20.GL_TEXTURE_2D)
    }

    // ---- inputs

    private fun input(width: Int, height: Int, onFrame: (Input) -> Unit): Input {
        EGL14.eglMakeCurrent(display, idle, idle, context)
        val id = texture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        val st = SurfaceTexture(id).apply { setDefaultBufferSize(width, height) }
        val input = Input(id, st, Surface(st))
        st.setOnFrameAvailableListener({
            try {
                EGL14.eglMakeCurrent(display, idle, idle, context)
                st.updateTexImage(); st.getTransformMatrix(input.matrix)
                input.ready = true
                onFrame(input)
            } catch (e: RuntimeException) { Log.w("OpenDashCam", "Frame lost", e) }
        }, handler)
        return input
    }

    /** Creates a camera surface. [sensorRotation] tells how the sensor is mounted. */
    fun cameraSurface(isSecond: Boolean, width: Int, height: Int, sensorRotation: Int, ready: (Surface) -> Unit) {
        handler.post {
            val swap = sensorRotation % 180 == 90
            val i = input(width, height) { if (it === main) onCameraFrame() }
            i.width = if (swap) height else width; i.height = if (swap) width else height
            if (isSecond) second = i else main = i
            ready(i.surface)
        }
    }

    fun releaseCamera(surface: Surface) = handler.post {
        for (i in listOfNotNull(main, second)) if (i.surface === surface) {
            if (main === i) main = null else second = null
            drop(i)
        }
    }

    fun screenSurface(width: Int, height: Int): Surface? {
        sync {
            screen?.let(::drop)
            screen = input(width, height) {}.apply { this.width = width; this.height = height }
            handler.removeCallbacks(screenTick); handler.post(screenTick)
        }
        return screen?.surface
    }

    fun releaseScreen() = sync { handler.removeCallbacks(screenTick); screen?.let(::drop); screen = null }

    private fun drop(i: Input) {
        i.st.setOnFrameAvailableListener(null); i.surface.release(); i.st.release()
        EGL14.eglMakeCurrent(display, idle, idle, context)
        GLES20.glDeleteTextures(1, intArrayOf(i.texture), 0)
    }

    /** A still screen sends no frames, so screen recording runs on its own clock. */
    private val screenTick = object : Runnable {
        override fun run() {
            if (source == Source.SCREEN && screen?.ready == true) { lastFrameNanos = System.nanoTime(); encode() }
            handler.postDelayed(this, 33)
        }
    }

    // ---- outputs

    fun setPreview(surface: Surface, width: Int, height: Int, overlay: Boolean) = sync {
        closePreview()
        if (surface.isValid && width > 0 && height > 0) {
            preview = target(surface, width, height)
            previewOverlay = overlay
        }
    }

    fun clearPreview(surface: Surface) = sync { if (preview?.surface === surface) closePreview() }

    private fun closePreview() {
        EGL14.eglMakeCurrent(display, idle, idle, context)
        preview?.let { EGL14.eglDestroySurface(display, it.egl) }
        preview = null
    }

    private fun target(surface: Surface, w: Int, h: Int): Target? {
        val egl = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
        if (egl == null || egl === EGL14.EGL_NO_SURFACE) { Log.w("OpenDashCam", "Surface refused"); return null }
        return Target(surface, egl, w, h)
    }

    /** Changes to a new clip between two frames, so no moment is lost. Null pauses. The old clip goes to [onOld]. */
    fun swapClip(next: ClipEncoder?, onOld: (ClipEncoder?) -> Unit) = handler.post {
        val now = System.nanoTime()
        val old = clip
        EGL14.eglMakeCurrent(display, idle, idle, context)
        clipTarget?.let { EGL14.eglDestroySurface(display, it.egl) }
        if (old != null && old.startNanos != 0L) old.realNanos = now - old.startNanos
        clip = next
        clipTarget = next?.let { it.startNanos = now; target(it.surface, it.spec.width, it.spec.height) }
        onOld(old)
    }

    fun clipNanos(): Long = clip?.let { if (it.startNanos == 0L) 0 else System.nanoTime() - it.startNanos } ?: 0

    fun setOverlay(bitmap: Bitmap?) = handler.post {
        EGL14.eglMakeCurrent(display, idle, idle, context)
        hasOverlay = bitmap != null
        if (bitmap != null) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, overlayTexture)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        }
    }

    /** Takes a clean photo from the live camera, without overlay. */
    fun photo(done: (Bitmap?) -> Unit) = handler.post {
        val cam = main
        if (cam?.ready != true) { done(null); return@post }
        val sideways = rotation % 2 == 1
        val w = if (sideways) cam.height else cam.width
        val h = if (sideways) cam.width else cam.height
        val surface = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, w, EGL14.EGL_HEIGHT, h, EGL14.EGL_NONE), 0)
        val picture = try {
            EGL14.eglMakeCurrent(display, surface, surface, context)
            GLES20.glViewport(0, 0, w, h)
            drawInput(cam, w, h, rotation)
            val pixels = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
            val raw = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(pixels) }
            Bitmap.createBitmap(raw, 0, 0, w, h, android.graphics.Matrix().apply { setScale(1f, -1f) }, false)
        } catch (e: RuntimeException) { Log.e("OpenDashCam", "Photo failed", e); null }
        EGL14.eglMakeCurrent(display, idle, idle, context)
        EGL14.eglDestroySurface(display, surface)
        done(picture)
    }

    // ---- drawing

    private fun onCameraFrame() {
        if (source == Source.CAMERA) { lastFrameNanos = System.nanoTime(); encode() }
        val p = preview ?: return
        if (!EGL14.eglMakeCurrent(display, p.egl, p.egl, context)) return
        drawCameras(p.width, p.height, 0)
        if (previewOverlay && hasOverlay) drawOverlay(p.width, p.height)
        EGL14.eglSwapBuffers(display, p.egl)
    }

    private fun encode() {
        val c = clip ?: return
        val t = clipTarget ?: return
        val pts = c.gate.accept(System.nanoTime() - c.startNanos)
        if (pts < 0 || c.failed || !EGL14.eglMakeCurrent(display, t.egl, t.egl, context)) return
        val s = screen
        if (source == Source.SCREEN && s != null) {
            GLES20.glViewport(0, 0, t.width, t.height); drawInput(s, t.width, t.height, 0)
        } else drawCameras(t.width, t.height, 0)
        if (hasOverlay) drawOverlay(t.width, t.height)
        EGLExt.eglPresentationTimeANDROID(display, t.egl, pts)
        if (!EGL14.eglSwapBuffers(display, t.egl)) c.failed = true
        c.lastPtsUs = pts / 1000
    }

    private fun drawCameras(w: Int, h: Int, extra: Int) {
        val a = main ?: return
        val b = second?.takeIf { it.ready }
        GLES20.glClearColor(0f, 0f, 0f, 1f); GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        if (b != null && sideBySide) {
            val wide = w > h
            val w2 = if (wide) w / 2 else w; val h2 = if (wide) h else h / 2
            GLES20.glViewport(0, h - h2, w2, h2); drawInput(a, w2, h2, rotation + extra)
            GLES20.glViewport(w - w2, 0, w2, h2); drawInput(b, w2, h2, rotation + extra)
        } else {
            GLES20.glViewport(0, 0, w, h); drawInput(a, w, h, rotation + extra)
            if (b != null) { GLES20.glViewport(w / 40, h / 5, w / 4, h / 4); drawInput(b, w / 4, h / 4, rotation + extra) }
        }
    }

    /** Fills the area, cropping the longer side. */
    private fun drawInput(i: Input, w: Int, h: Int, turn: Int) {
        val r = ((turn % 4) + 4) % 4
        val cw = if (r % 2 == 1) i.height else i.width
        val ch = if (r % 2 == 1) i.width else i.height
        val fill = max(w / cw.toFloat(), h / ch.toFloat())
        val m = FloatArray(16)
        Matrix.setIdentityM(m, 0)
        Matrix.scaleM(m, 0, fill * 2 / w, fill * 2 / h, 1f)
        Matrix.rotateM(m, 0, r * 90f, 0f, 0f, 1f)
        Matrix.scaleM(m, 0, i.width / 2f, i.height / 2f, 1f)
        GLES20.glDisable(GLES20.GL_BLEND)
        draw(oes, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, i.texture, m, i.matrix, uv)
    }

    private fun drawOverlay(w: Int, h: Int) {
        GLES20.glViewport(0, 0, w, h)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        draw(flat, GLES20.GL_TEXTURE_2D, overlayTexture, IDENTITY, IDENTITY, uvFlipped)
    }

    private fun draw(program: Int, kind: Int, texture: Int, position: FloatArray, coords: FloatArray, uvs: java.nio.FloatBuffer) {
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(kind, texture)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "m"), 1, false, position, 0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "u"), 1, false, coords, 0)
        val p = GLES20.glGetAttribLocation(program, "p"); val c = GLES20.glGetAttribLocation(program, "c")
        GLES20.glEnableVertexAttribArray(p); GLES20.glVertexAttribPointer(p, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glEnableVertexAttribArray(c); GLES20.glVertexAttribPointer(c, 2, GLES20.GL_FLOAT, false, 0, uvs)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun texture(kind: Int): Int {
        val id = IntArray(1)
        GLES20.glGenTextures(1, id, 0)
        GLES20.glBindTexture(kind, id[0])
        GLES20.glTexParameteri(kind, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(kind, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(kind, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(kind, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return id[0]
    }

    private fun program(fragment: String): Int {
        fun shader(type: Int, code: String) = GLES20.glCreateShader(type).also {
            GLES20.glShaderSource(it, code); GLES20.glCompileShader(it)
            val ok = IntArray(1); GLES20.glGetShaderiv(it, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] == 1) { GLES20.glGetShaderInfoLog(it) }
        }
        val id = GLES20.glCreateProgram()
        GLES20.glAttachShader(id, shader(GLES20.GL_VERTEX_SHADER,
            "attribute vec2 p; attribute vec2 c; uniform mat4 m; uniform mat4 u; varying vec2 t; void main(){ gl_Position = m * vec4(p, 0.0, 1.0); t = (u * vec4(c, 0.0, 1.0)).xy; }"))
        GLES20.glAttachShader(id, shader(GLES20.GL_FRAGMENT_SHADER, fragment))
        GLES20.glLinkProgram(id)
        return id
    }

    private companion object {
        val IDENTITY = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
        fun floats(vararg v: Float): java.nio.FloatBuffer =
            ByteBuffer.allocateDirect(v.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(v).apply { position(0) }
    }
}
