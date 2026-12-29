package com.fhhmicam.app.gl

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import android.util.Size
import android.view.Surface
import com.fhhmicam.app.camera.ColorProfile
import kotlinx.coroutines.flow.MutableStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay

/** Camera frames are copied into an FBO once, then drawn to screen, histogram and encoder. */
class CameraGLRenderer : GLSurfaceView.Renderer {
    @Volatile var profile = ColorProfile.NATURAL
    @Volatile var peaking = false
    @Volatile var zebra = 0f
    @Volatile var falseColor = false
    @Volatile var wantThumbnails = false
    @Volatile var onSurfaceReady: ((SurfaceTexture) -> Unit)? = null
    val histogram = MutableStateFlow(FloatArray(BINS))
    val thumbnails = MutableStateFlow(emptyList<Bitmap>())

    private var view: GLSurfaceView? = null
    private lateinit var copy: ShaderProgram
    private lateinit var grade: ShaderProgram
    private var surfaceTexture: SurfaceTexture? = null
    private var externalTexture = 0
    private var frame: Target? = null
    private var meter: Target? = null
    @Volatile private var bufferSize = Size(1440, 1080)
    private var viewWidth = 1
    private var viewHeight = 1
    private val stMatrix = FloatArray(16)
    private val identity = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    private var frameCount = 0
    private val pixels = ByteBuffer.allocateDirect(METER_W * METER_H * 4).order(ByteOrder.nativeOrder())
    private var encoder: Encoder? = null

    private class Encoder(
        val surface: EGLSurface,
        val width: Int,
        val height: Int,
        val matrix: FloatArray,
        val intervalNs: Long,
        val stepNs: Long,
    ) {
        var lastFrame = 0L
        var frames = 0L
    }

    private class Target(val width: Int, val height: Int) {
        val texture = newTexture(GLES30.GL_TEXTURE_2D)
        val framebuffer = IntArray(1).also { GLES30.glGenFramebuffers(1, it, 0) }[0]

        init {
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, width, height, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null,
            )
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer)
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, texture, 0,
            )
        }

        fun release() {
            GLES30.glDeleteFramebuffers(1, intArrayOf(framebuffer), 0)
            GLES30.glDeleteTextures(1, intArrayOf(texture), 0)
        }
    }

    fun attach(glView: GLSurfaceView) {
        view = glView
        glView.setEGLContextClientVersion(3)
        glView.setEGLConfigChooser(RecordableConfig)
        glView.setRenderer(this)
        glView.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
    }

    fun setBufferSize(size: Size) {
        bufferSize = size
        surfaceTexture?.setDefaultBufferSize(size.width, size.height)
    }

    fun requestRender() = view?.requestRender()

    override fun onSurfaceCreated(gl: javax.microedition.khronos.opengles.GL10?, config: EGLConfig?) {
        copy = ShaderProgram(Shaders.VERTEX, Shaders.EXTERNAL_COPY)
        grade = ShaderProgram(Shaders.VERTEX, Shaders.GRADE)
        frame = null
        meter = null
        encoder = null
        externalTexture = newTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        surfaceTexture?.release()
        surfaceTexture = SurfaceTexture(externalTexture).also { texture ->
            texture.setDefaultBufferSize(bufferSize.width, bufferSize.height)
            texture.setOnFrameAvailableListener { view?.requestRender() }
            onSurfaceReady?.invoke(texture)
        }
    }

    override fun onSurfaceChanged(gl: javax.microedition.khronos.opengles.GL10?, width: Int, height: Int) {
        viewWidth = width
        viewHeight = height
    }

    override fun onDrawFrame(gl: javax.microedition.khronos.opengles.GL10?) {
        val source = surfaceTexture ?: return
        source.updateTexImage()
        source.getTransformMatrix(stMatrix)

        // The sensor buffer is landscape; the upright image is portrait.
        val size = bufferSize
        val target = frame?.takeIf { it.width == size.height && it.height == size.width }
            ?: Target(size.height, size.width).also {
                frame?.release()
                frame = it
            }

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.framebuffer)
        GLES30.glViewport(0, 0, target.width, target.height)
        copy.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, externalTexture)
        GLES30.glUniformMatrix4fv(copy.uniform("uTexMatrix"), 1, false, stMatrix, 0)
        copy.drawQuad()

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, viewWidth, viewHeight)
        drawGraded(target.texture, centerCrop(target), target.width, target.height, overlays = true)

        if (frameCount % 6 == 0) updateHistogram(target)
        if (wantThumbnails && frameCount % 15 == 0) updateThumbnails(target)
        frameCount++
        encoder?.let { encode(it, target) }
    }

    private fun centerCrop(source: Target): FloatArray {
        val image = source.width.toFloat() / source.height
        val screen = viewWidth.toFloat() / viewHeight
        return FloatArray(16).also {
            Matrix.setIdentityM(it, 0)
            Matrix.translateM(it, 0, 0.5f, 0.5f, 0f)
            Matrix.scaleM(it, 0, minOf(1f, screen / image), minOf(1f, image / screen), 1f)
            Matrix.translateM(it, 0, -0.5f, -0.5f, 0f)
        }
    }

    private fun drawGraded(
        texture: Int, matrix: FloatArray, width: Int, height: Int, overlays: Boolean, look: ColorProfile = profile,
    ) {
        grade.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glUniformMatrix4fv(grade.uniform("uTexMatrix"), 1, false, matrix, 0)
        GLES30.glUniform1i(grade.uniform("uProfile"), look.ordinal)
        GLES30.glUniform1i(grade.uniform("uPeaking"), if (overlays && peaking) 1 else 0)
        GLES30.glUniform1f(grade.uniform("uZebra"), if (overlays) zebra else 0f)
        GLES30.glUniform1i(grade.uniform("uFalseColor"), if (overlays && falseColor) 1 else 0)
        GLES30.glUniform1f(grade.uniform("uTime"), (System.nanoTime() % 100_000_000_000L) / 1e9f)
        GLES30.glUniform2f(grade.uniform("uTexel"), 1.5f / width, 1.5f / height)
        grade.drawQuad()
    }

    private fun updateHistogram(source: Target) {
        val small = meter ?: Target(METER_W, METER_H).also { meter = it }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, small.framebuffer)
        GLES30.glViewport(0, 0, METER_W, METER_H)
        drawGraded(source.texture, identity, source.width, source.height, overlays = false)
        pixels.position(0)
        GLES30.glReadPixels(0, 0, METER_W, METER_H, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels)
        val bins = FloatArray(BINS)
        for (i in 0 until METER_W * METER_H * 4 step 4) {
            val r = pixels.get(i).toInt() and 0xFF
            val g = pixels.get(i + 1).toInt() and 0xFF
            val b = pixels.get(i + 2).toInt() and 0xFF
            bins[(r * 54 + g * 183 + b * 19 shr 8) * BINS / 256]++
        }
        val peak = bins.max().coerceAtLeast(1f)
        histogram.value = FloatArray(BINS) { bins[it] / peak }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    /**
     * Frames are rotated into the encoder's landscape frame; [unmirror] undoes the front-camera flip.
     * A non-zero [stepNs] retimes frames for slow motion and time-lapse.
     */
    fun startEncoding(
        surface: Surface, width: Int, height: Int, unmirror: Boolean, intervalNs: Long, stepNs: Long,
    ) = view?.queueEvent {
        val display = EGL14.eglGetCurrentDisplay()
        val configId = IntArray(1)
        EGL14.eglQueryContext(display, EGL14.eglGetCurrentContext(), EGL14.EGL_CONFIG_ID, configId, 0)
        val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
        EGL14.eglChooseConfig(
            display, intArrayOf(EGL14.EGL_CONFIG_ID, configId[0], EGL14.EGL_NONE), 0, configs, 0, 1, IntArray(1), 0,
        )
        val eglSurface = EGL14.eglCreateWindowSurface(display, configs[0], surface, intArrayOf(EGL14.EGL_NONE), 0)
        val matrix = FloatArray(16)
        Matrix.setIdentityM(matrix, 0)
        Matrix.translateM(matrix, 0, 0.5f, 0.5f, 0f)
        if (unmirror) Matrix.scaleM(matrix, 0, -1f, 1f, 1f)
        Matrix.rotateM(matrix, 0, -90f, 0f, 0f, 1f)
        Matrix.translateM(matrix, 0, -0.5f, -0.5f, 0f)
        encoder = Encoder(eglSurface, width, height, matrix, intervalNs, stepNs)
    }

    private fun encode(out: Encoder, source: Target) {
        val now = System.nanoTime()
        if (now - out.lastFrame < out.intervalNs) return
        out.lastFrame = now
        val display = EGL14.eglGetCurrentDisplay()
        val context = EGL14.eglGetCurrentContext()
        val screen = EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW)
        if (!EGL14.eglMakeCurrent(display, out.surface, out.surface, context)) return
        GLES30.glViewport(0, 0, out.width, out.height)
        drawGraded(source.texture, out.matrix, source.width, source.height, overlays = false)
        EGLExt.eglPresentationTimeANDROID(display, out.surface, if (out.stepNs > 0) out.frames++ * out.stepNs else now)
        EGL14.eglSwapBuffers(display, out.surface)
        EGL14.eglMakeCurrent(display, screen, screen, context)
    }

    /** Blocks until the GL thread has let go of the encoder surface. */
    fun stopEncoding() {
        onGlThread {
            encoder?.let { EGL14.eglDestroySurface(EGL14.eglGetCurrentDisplay(), it.surface) }
            encoder = null
        }
    }

    /** Applies the current colour profile to a captured still; null if the GL surface is gone. */
    fun gradeStill(bitmap: Bitmap): Bitmap? {
        var output: Bitmap? = null
        onGlThread {
            val input = newTexture(GLES30.GL_TEXTURE_2D)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
            output = read(input, identity, bitmap.width, bitmap.height, profile)
            GLES30.glDeleteTextures(1, intArrayOf(input), 0)
        }
        return output
    }

    fun snapshot(done: (Bitmap) -> Unit) = view?.queueEvent {
        val source = frame ?: return@queueEvent
        read(source.texture, flipped(1f), source.width, source.height, profile)?.let(done)
    }

    private fun updateThumbnails(source: Target) {
        val matrix = flipped(source.width.toFloat() / source.height)
        thumbnails.value = ColorProfile.entries.mapNotNull { read(source.texture, matrix, THUMB, THUMB, it) }
    }

    /** glReadPixels starts at the bottom row, so an FBO frame is flipped to come out upright. */
    private fun flipped(heightShare: Float) = FloatArray(16).also {
        Matrix.setIdentityM(it, 0)
        Matrix.translateM(it, 0, 0.5f, 0.5f, 0f)
        Matrix.scaleM(it, 0, 1f, -heightShare, 1f)
        Matrix.translateM(it, 0, -0.5f, -0.5f, 0f)
    }

    private fun read(texture: Int, matrix: FloatArray, width: Int, height: Int, look: ColorProfile): Bitmap? {
        val target = Target(width, height)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.framebuffer)
        GLES30.glViewport(0, 0, width, height)
        drawGraded(texture, matrix, width, height, overlays = false, look = look)
        val buffer = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
        GLES30.glReadPixels(0, 0, width, height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buffer)
        val ok = GLES30.glGetError() == GLES30.GL_NO_ERROR
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        target.release()
        if (!ok) return null
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(buffer) }
    }

    private fun onGlThread(block: () -> Unit) {
        val glView = view ?: return
        val latch = CountDownLatch(1)
        glView.queueEvent {
            try {
                block()
            } finally {
                latch.countDown()
            }
        }
        latch.await(5, TimeUnit.SECONDS)
    }

    /** MediaCodec input surfaces require EGL_RECORDABLE_ANDROID, which the default chooser omits. */
    private object RecordableConfig : GLSurfaceView.EGLConfigChooser {
        override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
            val attributes = intArrayOf(
                EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8,
                EGL10.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                0x3142, 1,
                EGL10.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            check(egl.eglChooseConfig(display, attributes, configs, 1, count) && count[0] > 0) { "No EGL config" }
            return configs[0]!!
        }
    }

    private companion object {
        const val BINS = 64
        const val METER_W = 64
        const val METER_H = 48
        const val THUMB = 144

        fun newTexture(target: Int): Int {
            val id = IntArray(1).also { GLES30.glGenTextures(1, it, 0) }[0]
            GLES30.glBindTexture(target, id)
            GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            return id
        }
    }
}
