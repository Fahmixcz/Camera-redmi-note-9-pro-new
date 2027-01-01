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

    fun lookAhead(frameNs: Long, aspect: Float): FloatArray =
        path.lookAhead(midExposure(frameNs), readout, focal, aspect, level, leftFirst)

    private val readout get() = if (rollingShutter) readoutNs else 0L

    /** Camera time on the gyro's clock. */
    private fun midExposure(frameNs: Long): Long {
        val offset = if (realtime) 0L else SystemClock.elapsedRealtimeNanos() - System.nanoTime()
        return frameNs + offset + exposureNs / 2
    }

    /** How much footage to hold back before it is encoded. */
    val delayNs get() = minOf(level.windowNs, 1_100_000_000L)

    override fun onSensorChanged(event: SensorEvent) =
        path.add(event.timestamp, event.values[0], event.values[1], event.values[2])

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
