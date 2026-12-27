package dev.s4tellite.reader

import android.content.Context
import android.content.res.AssetManager
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.TextureView

/** Phone only. There is no render loop. The original illustration sits behind this texture. */
internal class GarageModelView(context: Context) : TextureView(context), TextureView.SurfaceTextureListener {
    var onFailure: () -> Unit = {}
    private var running = false
    private var yaw = PhoneGarage.DEFAULT_YAW
    private var worker: RenderQueue? = null

    init {
        isOpaque = false
        surfaceTextureListener = this
    }

    fun active(enabled: Boolean) {
        if (enabled == running) return
        running = enabled
        if (running) render() else worker?.pause()
    }

    fun angle(degrees: Float) {
        yaw = degrees
        render()
    }

    private fun render() {
        if (running && width > 0 && height > 0) worker?.request(width, height, yaw)
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        worker = RenderQueue(resources.assets, surface) {
            post { if (surfaceTexture === surface) onFailure() }
        }
        render()
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = render()
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        val queue = worker ?: return true
        worker = null
        queue.finish()
        return false // Release after the last in-flight frame on the EGL thread.
    }
}

private class RenderQueue(
    private val assets: AssetManager, private val surface: SurfaceTexture, private val onFailure: () -> Unit
) {
    private val thread = HandlerThread("Garage 3D").apply { start() }
    private val handler = Handler(thread.looper)
    private val frame = Any()
    // Only the render thread touches EGL. Coalesce pending moves without dropping cleanup work.
    private var scene: GarageScene? = null
    private var failed = false

    fun request(width: Int, height: Int, yaw: Float) {
        handler.removeCallbacksAndMessages(frame)
        handler.postDelayed({
            if (!failed) try {
                val model = scene ?: GarageScene().also {
                    scene = it
                    it.open(assets, surface)
                }
                model.draw(width, height, yaw)
            } catch (error: Exception) {
                failed = true
                close()
                onFailure()
                Log.w("Garage", "3D unavailable, using the fixed exterior", error)
            }
        }, frame, 0)
    }

    private fun close() {
        scene?.release()
        scene = null
    }

    fun pause() {
        handler.removeCallbacksAndMessages(frame)
        handler.post {
            close()
            failed = false
        }
    }

    fun finish() {
        pause()
        handler.post { surface.release() }
        thread.quitSafely()
    }
}

private class GarageScene {
    private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private var context = EGL14.EGL_NO_CONTEXT
    private var window = EGL14.EGL_NO_SURFACE
    private lateinit var painter: GaragePainter

    fun open(assets: AssetManager, texture: SurfaceTexture) {
        check(display != EGL14.EGL_NO_DISPLAY && EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 0))
        val config = config(4) ?: checkNotNull(config(0))
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        check(context != EGL14.EGL_NO_CONTEXT)
        window = EGL14.eglCreateWindowSurface(display, config, texture, intArrayOf(EGL14.EGL_NONE), 0)
        check(window != EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(display, window, window, context))

        val program = GLES20.glCreateProgram()
        fun attach(file: String, kind: Int) {
            val shader = GLES20.glCreateShader(kind)
            GLES20.glShaderSource(shader, assets.open(file).bufferedReader().use { it.readText() })
            GLES20.glCompileShader(shader)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { GLES20.glGetShaderInfoLog(shader) }
            GLES20.glAttachShader(program, shader)
            GLES20.glDeleteShader(shader)
        }
        attach("garage.vert", GLES20.GL_VERTEX_SHADER)
        attach("garage.frag", GLES20.GL_FRAGMENT_SHADER)
        GLES20.glLinkProgram(program)
        val linked = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0)
        check(linked[0] != 0) { GLES20.glGetProgramInfoLog(program) }
        GLES20.glUseProgram(program)
        painter = GaragePainter(program, assets)
        check(GLES20.glGetError() == GLES20.GL_NO_ERROR)
    }

    private fun config(samples: Int): EGLConfig? {
        val spec = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_DEPTH_SIZE, 16, EGL14.EGL_SAMPLES, samples, EGL14.EGL_NONE
        )
        val list = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        return if (EGL14.eglChooseConfig(display, spec, 0, list, 0, 1, count, 0) && count[0] > 0) list[0] else null
    }

    fun draw(width: Int, height: Int, degrees: Float) {
        painter.draw(width, height, degrees)
        check(GLES20.glGetError() == GLES20.GL_NO_ERROR && EGL14.eglSwapBuffers(display, window))
    }

    fun release() {
        if (display == EGL14.EGL_NO_DISPLAY) return
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window)
        // The entire context is private to this view, so this frees the buffers, textures and program.
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        EGL14.eglTerminate(display)
        EGL14.eglReleaseThread()
    }
}
