package com.fhhmicam.app.sensors

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.os.SystemClock
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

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
     * Column-major texture matrix for an upright portrait frame. [focal] is the focal length in frame heights,
     * [aspect] is height over width.
     */
    @Synchronized
    fun warp(timeNs: Long, focal: Float, aspect: Float): FloatArray {
        val actual = at(timeNs)
        val dt = (timeNs - frame) / 1e9f
        frame = timeNs
        val follow = if (dt in 0f..0.5f) 1 - exp(-dt / SMOOTHING_S) else 1f
        for (i in 0..2) smooth[i] += (actual[i] - smooth[i]) * follow

        // Pitch is about the device x axis, yaw about y, roll about z. Signs are for the back camera.
        val u = bounded(1, actual, focal * aspect, MAX_U)
        val v = -bounded(0, actual, focal, MAX_V)
        val roll = bounded(2, actual, 1f, MAX_ROLL)

        val c = cos(roll) * CROP
        val s = sin(roll) * CROP
        return FloatArray(16).also {
            it[0] = c
            it[1] = -s / aspect
            it[4] = s * aspect
            it[5] = c
            it[10] = 1f
            it[15] = 1f
            it[12] = 0.5f + u - (it[0] + it[4]) / 2
            it[13] = 0.5f + v - (it[1] + it[5]) / 2
        }
    }

    /** Limits the correction to the cropped margin; past it the smooth path is dragged along, so pans still move. */
    private fun bounded(axis: Int, actual: FloatArray, scale: Float, limit: Float): Float {
        val wanted = (actual[axis] - smooth[axis]) * scale
        val allowed = wanted.coerceIn(-limit, limit)
        if (allowed != wanted) smooth[axis] = actual[axis] - allowed / scale
        return allowed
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
        private const val SIZE = 256
        private const val SMOOTHING_S = 0.5f
        const val CROP = 0.86f
        const val MAX_U = 0.045f
        const val MAX_V = 0.055f
        const val MAX_ROLL = 0.03f
    }
}

/** Software stabilisation for the back camera; the renderer asks for one warp per camera frame. */
class Stabilizer(private val sensors: SensorManager) : SensorEventListener {
    private val path = CameraPath()
    private var running = false

    @Volatile private var focal = 0.75f
    @Volatile private var realtime = true

    fun start(camera: CameraCharacteristics, zoom: Float) {
        val length = camera.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
        val width = camera.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width
        focal = (if (length != null && width != null) length / width else 0.75f) * zoom
        realtime = camera.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) ==
            CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
        if (running) return
        running = sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
            ?.let { sensors.registerListener(this, it, SAMPLE_US) } == true
    }

    fun stop() {
        sensors.unregisterListener(this)
        running = false
    }

    fun warp(frameNs: Long, aspect: Float): FloatArray {
        val offset = if (realtime) 0L else SystemClock.elapsedRealtimeNanos() - System.nanoTime()
        return path.warp(frameNs + offset + MID_FRAME_NS, focal, aspect)
    }

    override fun onSensorChanged(event: SensorEvent) =
        path.add(event.timestamp, event.values[0], event.values[1], event.values[2])

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private companion object {
        /** 200 Hz, the fastest rate that needs no extra permission. */
        const val SAMPLE_US = 5000

        /** The sensor timestamp marks the start of exposure; the middle row is read out about this much later. */
        const val MID_FRAME_NS = 15_000_000L
    }
}
