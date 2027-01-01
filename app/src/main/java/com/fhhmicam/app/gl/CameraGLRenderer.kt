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
import android.os.SystemClock
import android.util.Size
import android.view.Surface
import com.fhhmicam.app.camera.ColorProfile
import com.fhhmicam.app.camera.Look
import com.fhhmicam.app.camera.PortraitLight
import com.fhhmicam.app.camera.SubjectMask
import com.fhhmicam.app.camera.Subject
import com.fhhmicam.app.camera.findDocument
import com.fhhmicam.app.sensors.CameraPath
import com.fhhmicam.app.sensors.Stabilizer
import kotlinx.coroutines.flow.MutableStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay

/** [x] and [y] are the focus point from the top left; [blur] is the sample spacing at [CameraGLRenderer]'s blur size. */
data class Effect(
    val tiltShift: Boolean, val x: Float, val y: Float, val blur: Float, val smooth: Boolean, val light: PortraitLight,
)

/** Camera frames are copied into an FBO once, then drawn to screen, histogram and encoder. */
class CameraGLRenderer : GLSurfaceView.Renderer {
    @Volatile var profile = ColorProfile.NATURAL
    @Volatile var look = Look.NONE
    @Volatile var peaking = false
    @Volatile var zebra = 0f
    @Volatile var falseColor = false
    @Volatile var wantThumbnails = false
    @Volatile var onSurfaceReady: ((SurfaceTexture) -> Unit)? = null
    @Volatile var effect: Effect? = null
    @Volatile var face: Subject? = null
    @Volatile var scanning = false
    @Volatile var stabilizer: Stabilizer? = null
    @Volatile var paused = false
    @Volatile var metering = false
    val histogram = MutableStateFlow(FloatArray(BINS))
    val document = MutableStateFlow<FloatArray?>(null)
    val thumbnails = MutableStateFlow(emptyList<Bitmap>())

    private var view: GLSurfaceView? = null
    private lateinit var copy: ShaderProgram
    private lateinit var steady: ShaderProgram
    private val mesh = ByteBuffer.allocateDirect((CameraPath.COLUMNS + 1) * 32).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private lateinit var grade: ShaderProgram
    private var surfaceTexture: SurfaceTexture? = null
    private var externalTexture = 0
    private var frame: Target? = null
    private var meter: Target? = null
    private lateinit var blur: ShaderProgram
    private lateinit var premask: ShaderProgram
    private lateinit var bokeh: ShaderProgram
    private var maskTexture = 0
    private var maskTarget: Target? = null
    private var mask: FloatArray? = null
    private var maskWidth = 0
    private var maskHeight = 0
    private lateinit var compose: ShaderProgram
    private var effected: Target? = null
    private var blurA: Target? = null
    private var blurB: Target? = null
    private var placed = Subject(0.5f, 0.45f, 0.64f, 0.72f)
    @Volatile private var bufferSize = Size(1440, 1080)
    private var viewWidth = 1
    private var viewHeight = 1
    private val stMatrix = FloatArray(16)
    private val identity = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    private var frameCount = 0
    private var latest: Target? = null
    private val pixels = ByteBuffer.allocateDirect(METER_W * METER_H * 4).order(ByteOrder.nativeOrder())
    private var encoder: Encoder? = null
    private lateinit var split: ShaderProgram
    private lateinit var merge: ShaderProgram
    private val history = ArrayDeque<Held>()
    private val spare = mutableListOf<Held>()
    private var holder: Stabilizer? = null
    private var delayed: Target? = null
    private var lastTimestamp = 0L

    /** A camera frame waiting for its future, as YUV 4:2:0 so that a full second of them fits in memory. */
    private class Held(val luma: Target, val chroma: Target, var timestamp: Long = 0) {
        fun release() {
            luma.release()
            chroma.release()
        }
    }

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
        var clockOffset: Long? = null
    }

    private class Target(
        val width: Int, val height: Int, storage: Int = GLES30.GL_RGBA, format: Int = GLES30.GL_RGBA,
    ) {
        val texture = newTexture(GLES30.GL_TEXTURE_2D)
        val framebuffer = IntArray(1).also { GLES30.glGenFramebuffers(1, it, 0) }[0]

        init {
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, storage, width, height, 0, format, GLES30.GL_UNSIGNED_BYTE, null,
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
        steady = ShaderProgram(Shaders.MESH_VERTEX, Shaders.EXTERNAL_COPY)
        blur = ShaderProgram(Shaders.VERTEX, Shaders.BLUR)
        compose = ShaderProgram(Shaders.VERTEX, Shaders.COMPOSE)
        premask = ShaderProgram(Shaders.VERTEX, Shaders.PREMASK)
        bokeh = ShaderProgram(Shaders.VERTEX, Shaders.BOKEH)
        maskTexture = newTexture(GLES30.GL_TEXTURE_2D)
        maskTarget = null
        mask = null
        frame = null
        meter = null
        effected = null
        latest = null
        blurA = null
        blurB = null
        encoder = null
        history.clear()
        spare.clear()
        delayed = null
        split = ShaderProgram(Shaders.VERTEX, Shaders.EXTERNAL_PLANE)
        merge = ShaderProgram(Shaders.MESH_VERTEX, Shaders.YUV)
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
        val stabilizing = stabilizer
        val program = if (stabilizing == null) copy else steady
        program.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, externalTexture)
        GLES30.glUniformMatrix4fv(program.uniform("uTexMatrix"), 1, false, stMatrix, 0)
        if (stabilizing == null) {
            copy.drawQuad()
        } else {
            mesh.position(0)
            mesh.put(stabilizing.warp(source.timestamp, size.width.toFloat() / size.height))
            steady.drawMesh(mesh)
        }
        val recording = encoder
        val current = effect
        // A live effect is masked on the current frame, so with one nothing is held back.
        val delaying = recording != null && stabilizing != null && current == null
        if (delaying && !paused && source.timestamp != lastTimestamp) {
            holder = stabilizing
            hold(source.timestamp, target.width, target.height)
        }
        lastTimestamp = source.timestamp

        val shown = current?.let {
            placed = ease(placed, subject(current))
            val out = effected?.takeIf { it.width == target.width && it.height == target.height }
                ?: Target(target.width, target.height).also {
                    effected?.release()
                    effected = it
                }
            if (!current.tiltShift && (mask == null || frameCount % 3 == 0)) segment(current, target)
            // FBO rows run bottom up on screen, so the top-left based subject is flipped here.
            render(current, target.texture, out, placed.x, 1 - placed.y, topFirst = false)
            out
        } ?: target

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, viewWidth, viewHeight)
        drawGraded(shown.texture, centerCrop(shown), shown.width, shown.height, overlays = true)

        if (metering && frameCount % 6 == 0) updateHistogram(shown)
        if (wantThumbnails && frameCount % 15 == 0) updateThumbnails(shown)
        if (scanning && frameCount % 10 == 0) scan(target)
        frameCount++
        val gyro = holder
        if (recording != null && gyro != null) {
            // Held frames go out once enough footage follows them, or when no more of it is coming. Two a frame
            // at most while delaying, so that emptying the queue on pause does not stall the viewfinder.
            var budget = if (delaying) 2 else history.size
            while (budget-- > 0 && history.isNotEmpty() && (
                    !delaying || paused || history.size > maxHeld(target) ||
                        history.last().timestamp - history.first().timestamp >= gyro.delayNs
                    )
            ) release(recording, gyro)
        }
        if (recording != null && !delaying && !paused) encode(recording, shown, source.timestamp)
        latest = shown
    }

    private fun maxHeld(frame: Target) = (HELD_BYTES / (frame.width * frame.height * 3 / 2)).coerceIn(1, 36)

    /** Keeps an untouched copy of the frame just updated. */
    private fun hold(timestamp: Long, width: Int, height: Int) {
        val free = spare.removeLastOrNull()?.takeIf { it.luma.width == width && it.luma.height == height }
            ?: Held(
                Target(width, height, GLES30.GL_R8, GLES30.GL_RED),
                Target(width / 2, height / 2, GLES30.GL_RG8, GLES30.GL_RG),
            )
        split.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, externalTexture)
        GLES30.glUniformMatrix4fv(split.uniform("uTexMatrix"), 1, false, stMatrix, 0)
        listOf(free.luma, free.chroma).forEachIndexed { plane, target ->
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.framebuffer)
            GLES30.glViewport(0, 0, target.width, target.height)
            GLES30.glUniform1i(split.uniform("uPlane"), plane)
            split.drawQuad()
        }
        free.timestamp = timestamp
        history.addLast(free)
    }

    /** Stabilises the oldest held frame against the gyro path around it, and encodes it. */
    private fun release(out: Encoder, stabilizing: Stabilizer) {
        val held = history.removeFirst()
        val width = held.luma.width
        val height = held.luma.height
        val output = delayed?.takeIf { it.width == width && it.height == height }
            ?: Target(width, height).also {
                delayed?.release()
                delayed = it
            }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, output.framebuffer)
        GLES30.glViewport(0, 0, width, height)
        merge.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, held.chroma.texture)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, held.luma.texture)
        GLES30.glUniform1i(merge.uniform("uChroma"), 1)
        GLES30.glUniformMatrix4fv(merge.uniform("uTexMatrix"), 1, false, identity, 0)
        mesh.position(0)
        mesh.put(stabilizing.lookAhead(held.timestamp, height.toFloat() / width))
        merge.drawMesh(mesh)
        encode(out, output, held.timestamp)
        spare += held
    }

    private fun discardHeld() {
        history.forEach { it.release() }
        spare.forEach { it.release() }
        delayed?.release()
        history.clear()
        spare.clear()
        delayed = null
    }

    private fun subject(current: Effect) = face?.takeUnless { current.tiltShift }
        ?.let { Subject(it.x, it.y + it.height * 0.4f, it.width * 1.6f, it.height * 2f) }
        ?: Subject(current.x, current.y, 0.64f, if (current.tiltShift) 0.24f else 0.72f)

    /** Moving a little each frame turns a new focus point into a rack focus instead of a jump. */
    private fun ease(from: Subject, to: Subject): Subject {
        fun step(a: Float, b: Float) = a + (b - a) * 0.15f
        return Subject(step(from.x, to.x), step(from.y, to.y), step(from.width, to.width), step(from.height, to.height))
    }

    private fun segment(current: Effect, source: Target) {
        val height = MASK_W * source.height / source.width
        val small = maskTarget?.takeIf { it.height == height }
            ?: Target(MASK_W, height).also {
                maskTarget?.release()
                maskTarget = it
            }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, small.framebuffer)
        GLES30.glViewport(0, 0, small.width, small.height)
        drawGraded(source.texture, flipped(1f), source.width, source.height, overlays = false, color = ColorProfile.NATURAL, film = Look.NONE)
        val buffer = ByteBuffer.allocateDirect(small.width * small.height * 4).order(ByteOrder.nativeOrder())
        GLES30.glReadPixels(0, 0, small.width, small.height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buffer)
        val pixels = IntArray(small.width * small.height) {
            val r = buffer.get(it * 4).toInt() and 0xFF
            val g = buffer.get(it * 4 + 1).toInt() and 0xFF
            val b = buffer.get(it * 4 + 2).toInt() and 0xFF
            (r shl 16) or (g shl 8) or b
        }
        upload(current, pixels, small.width, small.height, previous = mask.takeIf { maskHeight == small.height })
    }

    /** Finds the subject in [pixels] (top row first) and puts the mask on the GPU. */
    private fun upload(current: Effect, pixels: IntArray, width: Int, height: Int, previous: FloatArray?) {
        val prior = SubjectMask.prior(width, height, face.takeUnless { current.tiltShift }, current.x, current.y)
        val found = SubjectMask.refine(pixels, width, height, prior)
        // Blending with the last mask keeps the outline from shimmering.
        if (previous != null) for (i in found.indices) found[i] = previous[i] + (found[i] - previous[i]) * 0.6f
        mask = found
        maskWidth = width
        maskHeight = height
        val bytes = ByteBuffer.allocateDirect(found.size)
        found.forEach { bytes.put((it * 255).toInt().toByte()) }
        bytes.position(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, maskTexture)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, width, height, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, bytes)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
    }

    private fun render(current: Effect, source: Int, out: Target, x: Float, y: Float, topFirst: Boolean) {
        val small = if (out.width < out.height) Size(BLUR_SHORT, BLUR_SHORT * out.height / out.width)
        else Size(BLUR_SHORT * out.width / out.height, BLUR_SHORT)
        fun sized(existing: Target?) = existing?.takeIf { it.width == small.width && it.height == small.height }
            ?: Target(small.width, small.height).also { existing?.release() }
        val first = sized(blurA).also { blurA = it }
        val second = sized(blurB).also { blurB = it }

        fun pass(program: ShaderProgram, input: Int, target: Target, dx: Float, dy: Float) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.framebuffer)
            GLES30.glViewport(0, 0, target.width, target.height)
            program.use()
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, input)
            GLES30.glUniformMatrix4fv(program.uniform("uTexMatrix"), 1, false, identity, 0)
            GLES30.glUniform2f(program.uniform("uStep"), dx / target.width, dy / target.height)
            program.drawQuad()
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, maskTexture)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        premask.use()
        GLES30.glUniform1i(premask.uniform("uMask"), 1)
        GLES30.glUniform1i(premask.uniform("uBand"), if (current.tiltShift) 1 else 0)
        GLES30.glUniform1i(premask.uniform("uTopFirst"), if (topFirst) 1 else 0)
        pass(premask, source, first, 0f, 0f)
        val radius = current.blur * BOKEH_PER_BLUR
        pass(bokeh, first.texture, second, radius, radius)
        // A narrow Gaussian over the disc hides the sample pattern.
        pass(blur, second.texture, first, 1f, 0f)
        pass(blur, first.texture, second, 0f, 1f)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, out.framebuffer)
        GLES30.glViewport(0, 0, out.width, out.height)
        compose.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, second.texture)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, source)
        GLES30.glUniform1i(compose.uniform("uTexture"), 0)
        GLES30.glUniform1i(compose.uniform("uMask"), 1)
        GLES30.glUniform1i(compose.uniform("uBlurred"), 2)
        GLES30.glUniformMatrix4fv(compose.uniform("uTexMatrix"), 1, false, identity, 0)
        GLES30.glUniform1i(compose.uniform("uBand"), if (current.tiltShift) 1 else 0)
        GLES30.glUniform1i(compose.uniform("uTopFirst"), if (topFirst) 1 else 0)
        GLES30.glUniform1i(compose.uniform("uSmooth"), if (current.smooth) 1 else 0)
        GLES30.glUniform1i(compose.uniform("uLight"), current.light.ordinal)
        GLES30.glUniform2f(compose.uniform("uCenter"), x, y)
        GLES30.glUniform2f(compose.uniform("uRadius"), placed.width / 2, placed.height / 2)
        GLES30.glUniform2f(compose.uniform("uTexel"), 1.5f / 720f, 1.5f / 720f * out.width / out.height)
        GLES30.glUniform2f(compose.uniform("uMaskTexel"), 1f / maxOf(1, maskWidth), 1f / maxOf(1, maskHeight))
        compose.drawQuad()
    }

    private fun scan(source: Target) {
        val small = Target(SCAN_W, SCAN_H)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, small.framebuffer)
        GLES30.glViewport(0, 0, SCAN_W, SCAN_H)
        drawGraded(source.texture, flipped(1f), source.width, source.height, overlays = false, color = ColorProfile.NATURAL, film = Look.NONE)
        val buffer = ByteBuffer.allocateDirect(SCAN_W * SCAN_H * 4).order(ByteOrder.nativeOrder())
        GLES30.glReadPixels(0, 0, SCAN_W, SCAN_H, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buffer)
        small.release()
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        val luma = IntArray(SCAN_W * SCAN_H) {
            val r = buffer.get(it * 4).toInt() and 0xFF
            val g = buffer.get(it * 4 + 1).toInt() and 0xFF
            val b = buffer.get(it * 4 + 2).toInt() and 0xFF
            r * 54 + g * 183 + b * 19 shr 8
        }
        document.value = findDocument(luma, SCAN_W, SCAN_H)
            ?.let { c -> FloatArray(8) { c[it] / if (it % 2 == 0) SCAN_W else SCAN_H } }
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
        texture: Int, matrix: FloatArray, width: Int, height: Int, overlays: Boolean, color: ColorProfile = profile,
        film: Look = look,
    ) {
        grade.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glUniformMatrix4fv(grade.uniform("uTexMatrix"), 1, false, matrix, 0)
        GLES30.glUniform1i(grade.uniform("uProfile"), color.ordinal)
        GLES30.glUniform1i(grade.uniform("uPeaking"), if (overlays && peaking) 1 else 0)
        GLES30.glUniform1f(grade.uniform("uZebra"), if (overlays) zebra else 0f)
        GLES30.glUniform1i(grade.uniform("uFalseColor"), if (overlays && falseColor) 1 else 0)
        GLES30.glUniform1f(grade.uniform("uTime"), (System.nanoTime() % 100_000_000_000L) / 1e9f)
        GLES30.glUniform2f(grade.uniform("uTexel"), 1.5f / width, 1.5f / height)
        GLES30.glUniform4f(grade.uniform("uTone"), film.warmth, film.saturation, film.contrast, film.lift)
        GLES30.glUniform4f(grade.uniform("uOptics"), film.grain, film.vignette, film.shoulder, film.clarity)
        // About 1080 grain cells across the short side, so grain looks the same in the viewfinder and a 16 MP still.
        val cell = minOf(width, height) / 1080f
        GLES30.glUniform2f(grade.uniform("uGrain"), width / maxOf(1f, cell), height / maxOf(1f, cell))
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
        discardHeld()
        paused = false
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

    /** Camera timestamps may count time asleep; the audio and the Live shutter use System.nanoTime(). */
    private fun clockOffset(timestamp: Long): Long {
        val awake = System.nanoTime()
        val sinceBoot = SystemClock.elapsedRealtimeNanos()
        return if (abs(awake - timestamp) <= abs(sinceBoot - timestamp)) 0 else awake - sinceBoot
    }

    /** Frames are stamped with when the camera saw them, not when they were drawn, so motion stays even. */
    private fun encode(out: Encoder, source: Target, timestamp: Long) {
        val now = timestamp + (out.clockOffset ?: clockOffset(timestamp).also { out.clockOffset = it })
        if (now - out.lastFrame < maxOf(1, out.intervalNs)) return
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
            val out = encoder
            // The frames still held are the end of the recording.
            if (out != null) holder?.let { while (history.isNotEmpty()) release(out, it) }
            discardHeld()
            encoder?.let { EGL14.eglDestroySurface(EGL14.eglGetCurrentDisplay(), it.surface) }
            encoder = null
        }
    }

    /** Applies the live effect and colour profile to an upright still; null if the GL surface is gone. */
    fun gradeStill(bitmap: Bitmap, film: Look): Bitmap? {
        var output: Bitmap? = null
        onGlThread {
            val input = newTexture(GLES30.GL_TEXTURE_2D)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
            val effected = effect?.let { current ->
                if (!current.tiltShift) {
                    val small = Bitmap.createScaledBitmap(bitmap, MASK_W, MASK_W * bitmap.height / bitmap.width, true)
                    val pixels = IntArray(small.width * small.height)
                    small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
                    upload(current, pixels, small.width, small.height, previous = null)
                }
                // An uploaded bitmap keeps its top row at v = 0, so no flip here.
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                Target(bitmap.width, bitmap.height).also { render(current, input, it, placed.x, placed.y, topFirst = true) }
            }
            output = read(effected?.texture ?: input, identity, bitmap.width, bitmap.height, profile, film)
            effected?.release()
            GLES30.glDeleteTextures(1, intArrayOf(input), 0)
        }
        return output
    }

    fun snapshot(done: (Bitmap) -> Unit) = view?.queueEvent {
        val source = latest ?: return@queueEvent
        read(source.texture, flipped(1f), source.width, source.height, profile)?.let(done)
    }

    private fun updateThumbnails(source: Target) {
        val matrix = flipped(source.width.toFloat() / source.height)
        thumbnails.value = ColorProfile.entries.mapNotNull { read(source.texture, matrix, THUMB, THUMB, it, Look.NONE) }
    }

    /** glReadPixels starts at the bottom row, so an FBO frame is flipped to come out upright. */
    private fun flipped(heightShare: Float) = FloatArray(16).also {
        Matrix.setIdentityM(it, 0)
        Matrix.translateM(it, 0, 0.5f, 0.5f, 0f)
        Matrix.scaleM(it, 0, 1f, -heightShare, 1f)
        Matrix.translateM(it, 0, -0.5f, -0.5f, 0f)
    }

    private fun read(texture: Int, matrix: FloatArray, width: Int, height: Int, color: ColorProfile, film: Look = look): Bitmap? {
        val target = Target(width, height)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.framebuffer)
        GLES30.glViewport(0, 0, width, height)
        drawGraded(texture, matrix, width, height, overlays = false, color = color, film = film)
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
        const val HELD_BYTES = 115_000_000
        const val METER_W = 64
        const val METER_H = 48
        const val THUMB = 144
        const val BLUR_SHORT = 360
        const val BOKEH_PER_BLUR = 4f
        const val MASK_W = 96
        const val SCAN_W = 96
        const val SCAN_H = 128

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
