package com.fhhmicam.app.sensors

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.tanh

/** A stronger level follows the hand more slowly and needs a wider crop to hide the correction. */
enum class StabilizerLevel(val label: String, val crop: Float, val smoothing: Float) {
    LOW("Rendah", 0.92f, 0.25f),
    NORMAL("Normal", 0.86f, 0.5f),
    STRONG("Kuat", 0.80f, 1f);

    private val margin get() = (1 - crop) / 2
    val maxU get() = margin - 0.025f
    val maxV get() = margin - 0.015f
    val maxRoll get() = minOf(0.03f, margin * 0.43f)
}

/** Gyro angles over time, and the warp that turns the shaky path into a smooth one. */
class CameraPath {
    private val times = LongArray(SIZE)
    private val angles = Array(SIZE) { FloatArray(3) }
    private var count = 0
    private var last = 0L
    private val smooth = FloatArray(3)
    private var frame = 0L

    @Synchronized
    fun add(timeNs: Long, x: Float, y: Float, z: Float) {
        val dt = (timeNs - last) / 1e9f
        val previous = angles[(count + SIZE - 1) % SIZE]
        val next = angles[count % SIZE]
        val step = if (count > 0 && dt in 0f..0.1f) dt else 0f
        next[0] = previous[0] + x * step
        next[1] = previous[1] + y * step
        next[2] = previous[2] + z * step
        times[count % SIZE] = timeNs
        last = timeNs
        count++
    }

    /**
     * A triangle strip of [COLUMNS] slices as x, y, u, v. The sensor is read out line by line, which runs across
     * an upright portrait frame, so each column is corrected for the moment it was actually exposed.
     *
     * [startNs] is mid-exposure of the first line and [readoutNs] the time to the last one. [focal] is the focal
     * length in frame heights, [aspect] is height over width. [leftFirst] is set for sensors mounted at 270 degrees.
     */
    @Synchronized
    fun warp(
        startNs: Long, readoutNs: Long, focal: Float, aspect: Float, level: StabilizerLevel, leftFirst: Boolean,
    ): FloatArray {
        val middleNs = startNs + readoutNs / 2
        val middle = at(middleNs)
        val dt = (middleNs - frame) / 1e9f
        frame = middleNs

        // Pitch is about the device x axis, yaw about y, roll about z. Signs are for the back camera.
        val scale = floatArrayOf(-focal, focal * aspect, 1f)
        val limit = floatArrayOf(level.maxV, level.maxU, level.maxRoll)
        val correction = FloatArray(3) { i ->
            val used = abs((middle[i] - smooth[i]) * scale[i]) / limit[i]
            // Following faster near the edge of the crop avoids hitting it with a jolt.
            val rate = (1 + 4 * used.coerceAtMost(1f) * used.coerceAtMost(1f)) / level.smoothing
            val follow = if (dt in 0f..0.5f) 1 - exp(-dt * rate) else 1f
            smooth[i] += (middle[i] - smooth[i]) * follow
            val wanted = (middle[i] - smooth[i]) * scale[i]
            val allowed = wanted.coerceIn(-limit[i], limit[i])
            // A pan beyond the margin drags the smooth path along with it.
            if (allowed != wanted) smooth[i] = middle[i] - allowed / scale[i]
            allowed
        }

        return strip(startNs, readoutNs, middle, correction, scale, limit, level, leftFirst)
    }

    /**
     * The same warp for a frame held back long enough to know what came after it. Averaging [halfNs] to both
     * sides has no lag, so a steady pan needs no correction and shake cannot ripple through.
     */
    @Synchronized
    fun lookAhead(
        startNs: Long, readoutNs: Long, halfNs: Long, focal: Float, aspect: Float,
        level: StabilizerLevel, leftFirst: Boolean,
    ): FloatArray {
        val middleNs = startNs + readoutNs / 2
        val middle = at(middleNs)
        val steady = average(middleNs, halfNs) ?: middle
        val scale = floatArrayOf(-focal, focal * aspect, 1f)
        val limit = floatArrayOf(level.maxV, level.maxU, level.maxRoll)
        // tanh eases into the edge of the crop instead of stopping there.
        val correction = FloatArray(3) { limit[it] * tanh((middle[it] - steady[it]) * scale[it] / limit[it]) }
        return strip(startNs, readoutNs, middle, correction, scale, limit, level, leftFirst)
    }

    /** Gaussian-weighted mean of the path around [timeNs]. */
    private fun average(timeNs: Long, halfNs: Long): FloatArray? {
        val sum = FloatArray(3)
        var weights = 0f
        var i = count - 1
        val oldest = maxOf(0, count - SIZE)
        while (i >= oldest && times[i % SIZE] >= timeNs - halfNs) {
            val offset = (times[i % SIZE] - timeNs).toFloat() / halfNs
            if (offset <= 1f) {
                val weight = exp(-2 * offset * offset)
                for (axis in 0..2) sum[axis] += angles[i % SIZE][axis] * weight
                weights += weight
            }
            i--
        }
        return if (weights > 0f) FloatArray(3) { sum[it] / weights } else null
    }

    private fun strip(
        startNs: Long, readoutNs: Long, middle: FloatArray, correction: FloatArray, scale: FloatArray,
        limit: FloatArray, level: StabilizerLevel, leftFirst: Boolean,
    ): FloatArray {
        val aspect = scale[1] / -scale[0]
        val strip = FloatArray((COLUMNS + 1) * 8)
        for (column in 0..COLUMNS) {
            val u = column.toFloat() / COLUMNS
            val angle = at(startNs + (readoutNs * if (leftFirst) u else 1 - u).toLong())
            fun total(i: Int) = (correction[i] + (angle[i] - middle[i]) * scale[i]).coerceIn(-limit[i], limit[i])
            val dv = total(0)
            val du = total(1)
            val roll = total(2)
            val c = cos(roll) * level.crop
            val s = sin(roll) * level.crop
            for (row in 0..1) {
                val o = column * 8 + row * 4
                strip[o] = u * 2 - 1
                strip[o + 1] = row * 2f - 1
                strip[o + 2] = 0.5f + du + c * (u - 0.5f) + s * aspect * (row - 0.5f)
                strip[o + 3] = 0.5f + dv - s / aspect * (u - 0.5f) + c * (row - 0.5f)
            }
        }
        return strip
    }

    private fun at(timeNs: Long): FloatArray {
        if (count == 0) return FloatArray(3)
        var i = count - 1
        val oldest = maxOf(0, count - SIZE)
        while (i > oldest && times[i % SIZE] > timeNs) i--
        val a = i % SIZE
        if (i == count - 1 || times[a] > timeNs) return angles[a].copyOf()
        val b = (i + 1) % SIZE
        val t = (timeNs - times[a]).toFloat() / (times[b] - times[a])
        return FloatArray(3) { angles[a][it] + (angles[b][it] - angles[a][it]) * t }
    }

    companion object {
        private const val SIZE = 1024
        const val COLUMNS = 16
    }
}

/** Software stabilisation for the back camera; the renderer asks for one warp per camera frame. */
class Stabilizer(private val sensors: SensorManager) : SensorEventListener {
    private val path = CameraPath()
    private var running = false
    // Its own thread: samples queued behind UI work would arrive too late for the frame they belong to.
    private val thread = HandlerThread("gyro").apply { start() }
    private val handler = Handler(thread.looper)

    @Volatile private var focal = 0.75f
    @Volatile private var realtime = true
    @Volatile private var leftFirst = false
    @Volatile private var level = StabilizerLevel.NORMAL
    @Volatile private var rollingShutter = true
    @Volatile private var exposureNs = 16_000_000L
    @Volatile private var readoutNs = 0L

    fun start(camera: CameraCharacteristics, zoom: Float, level: StabilizerLevel, rollingShutter: Boolean) {
        val length = camera.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
        val width = camera.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width
        focal = (if (length != null && width != null) length / width else 0.75f) * zoom
        realtime = camera.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) ==
            CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
        leftFirst = camera.get(CameraCharacteristics.SENSOR_ORIENTATION) == 270
        this.level = level
        this.rollingShutter = rollingShutter
        if (running) return
        running = sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
            ?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST, handler) } == true
    }

    /** Per-frame values from the capture results. */
    fun timing(exposureNs: Long, readoutNs: Long) {
        this.exposureNs = exposureNs
        this.readoutNs = readoutNs
    }

    fun stop() {
        sensors.unregisterListener(this)
        running = false
    }

    fun release() {
        stop()
        thread.quitSafely()
    }

    fun warp(frameNs: Long, aspect: Float): FloatArray =
        path.warp(midExposure(frameNs), readout, focal, aspect, level, leftFirst)

    fun lookAhead(frameNs: Long, halfNs: Long, aspect: Float): FloatArray =
        path.lookAhead(midExposure(frameNs), readout, halfNs, focal, aspect, level, leftFirst)

    private val readout get() = if (rollingShutter) readoutNs else 0L

    /** Camera time on the gyro's clock. */
    private fun midExposure(frameNs: Long): Long {
        val offset = if (realtime) 0L else SystemClock.elapsedRealtimeNanos() - System.nanoTime()
        return frameNs + offset + exposureNs / 2
    }

    /** How much footage to hold back before it is encoded. */
    val delayNs get() = (level.smoothing.coerceAtMost(0.8f) * 500_000_000).toLong()

    override fun onSensorChanged(event: SensorEvent) =
        path.add(event.timestamp, event.values[0], event.values[1], event.values[2])

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
