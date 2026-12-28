package com.luminacam.app.sensors

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt

class OrientationMonitor(private val sensors: SensorManager) : SensorEventListener {
    /** Degrees off the nearest horizon, or null while the phone lies too flat to tell. */
    val tilt = MutableStateFlow<Float?>(null)

    /** Clockwise device rotation from portrait: 0, 90, 180 or 270. */
    var rotation = 0
        private set

    private val gravity = FloatArray(3)

    fun start() {
        sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    fun stop() = sensors.unregisterListener(this)

    override fun onSensorChanged(event: SensorEvent) {
        for (i in 0..2) gravity[i] += 0.2f * (event.values[i] - gravity[i])
        val (x, y, z) = gravity
        if (abs(z) > 8.5f) {
            tilt.value = null
            return
        }
        val roll = Math.toDegrees(atan2(-x, y).toDouble()).toFloat()
        val quarter = (roll / 90f).roundToInt()
        rotation = ((quarter * 90) % 360 + 360) % 360
        tilt.value = ((roll - quarter * 90f) * 2).roundToInt() / 2f
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
