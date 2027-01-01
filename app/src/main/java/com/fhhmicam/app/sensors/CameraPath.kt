package com.fhhmicam.app.sensors

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.tanh
import kotlin.math.withSign

/**
 * A stronger level averages the hand's path over more time and needs a wider crop to hide the correction.
 * [windowNs] is how far recorded frames look to each side, [lagSeconds] how slowly the viewfinder follows.
 */
enum class StabilizerLevel(val label: String, val crop: Float, val windowNs: Long, val lagSeconds: Float) {
    LOW("Rendah", 0.92f, 500_000_000, 0.2f),
    NORMAL("Normal", 0.85f, 900_000_000, 0.35f),
    STRONG("Kuat", 0.78f, 1_200_000_000, 0.5f);

    val margin get() = (1 - crop) / 2
    val maxRoll get() = margin * 0.5f
}

/** Gyro angles over time, and the warp that turns the shaky path into a smooth one. */
class CameraPath {
    private val times = LongArray(SIZE)
    private val angles = Array(SIZE) { FloatArray(3) }
    private var count = 0
    private var last = 0L
    private val once = FloatArray(3)
    private val twice = FloatArray(3)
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
     *
     * This one only knows the past, for the viewfinder.
     */
    @Synchronized
    fun warp(
        startNs: Long, readoutNs: Long, focal: Float, aspect: Float, level: StabilizerLevel, leftFirst: Boolean,
    ): FloatArray {
        val middleNs = startNs + readoutNs / 2
        val middle = at(middleNs)
        val dt = (middleNs - frame) / 1e9f
        frame = middleNs
        val follow = if (dt in 0f..0.5f) 1 - exp(-dt / level.lagSeconds) else 1f
        val scale = scale(focal, aspect)
        val correction = FloatArray(3) { i ->
            once[i] += (middle[i] - once[i]) * follow
            twice[i] += (once[i] - twice[i]) * follow
            // Two passes remove far more shake than one but trail behind a pan, so most of the trail is added back
            // as it outgrows the crop. The bounds stop that from swinging past the real view when the pan stops.
            val room = level.margin / abs(scale[i])
            val trail = once[i] - twice[i]
            val led = twice[i] + 1.8f * trail * (abs(trail) / room).coerceAtMost(1f)
            val slack = 0.3f * room
            val view = led.coerceIn(minOf(middle[i], twice[i]) - slack, maxOf(middle[i], twice[i]) + slack)
            (middle[i] - view) * scale[i]
        }
        return strip(startNs, readoutNs, middle, correction, scale, level, leftFirst)
    }

    /**
     * The same warp for a frame held back long enough to know what came after it. This has no lag, so a steady
     * pan needs no correction and slow sway can be removed as well as fast shake.
     */
    @Synchronized
    fun lookAhead(
        startNs: Long, readoutNs: Long, focal: Float, aspect: Float, level: StabilizerLevel, leftFirst: Boolean,
    ): FloatArray {
        val middleNs = startNs + readoutNs / 2
        val middle = at(middleNs)
        val steady = steady(middleNs, level.windowNs) ?: middle
        val scale = scale(focal, aspect)
        val correction = FloatArray(3) { (middle[it] - steady[it]) * scale[it] }
        return strip(startNs, readoutNs, middle, correction, scale, level, leftFirst)
    }

    /** Pitch is about the device x axis, yaw about y, roll about z. Signs are for the back camera. */
    private fun scale(focal: Float, aspect: Float) = floatArrayOf(-focal, focal * aspect, 1f)

    /**
     * Where the path would be at [timeNs] without the shake: a Gaussian-weighted straight line through [halfNs]
     * to both sides. A line rather than a mean, so a pan keeps its speed where one side has no samples yet,
     * which is the case for the last frames of a clip.
     */
    private fun steady(timeNs: Long, halfNs: Long): FloatArray? {
        var w0 = 0.0
        var w1 = 0.0
        var w2 = 0.0
        val x0 = DoubleArray(3)
        val x1 = DoubleArray(3)
        var i = count - 1
        val oldest = maxOf(0, count - SIZE)
        while (i >= oldest && times[i % SIZE] >= timeNs - halfNs) {
            val d = (times[i % SIZE] - timeNs).toDouble() / halfNs
            if (d <= 1) {
                val w = exp(-3 * d * d)
                w0 += w
                w1 += w * d
                w2 += w * d * d
                for (axis in 0..2) {
                    x0[axis] += w * angles[i % SIZE][axis]
                    x1[axis] += w * d * angles[i % SIZE][axis]
                }
            }
            i--
        }
        if (w0 == 0.0) return null
        val determinant = w0 * w2 - w1 * w1
        return FloatArray(3) {
            (if (determinant > 1e-9) (w2 * x0[it] - w1 * x1[it]) / determinant else x0[it] / w0).toFloat()
        }
    }

    /** Untouched up to 70 % of the room, so ordinary shake goes completely, then eases in instead of stopping. */
    private fun soft(value: Float, room: Float): Float {
        val knee = 0.7f * room
        val size = abs(value)
        if (size <= knee) return value
        return (knee + (room - knee) * tanh((size - knee) / (room - knee))).withSign(value)
    }

    private fun strip(
        startNs: Long, readoutNs: Long, middle: FloatArray, wanted: FloatArray, scale: FloatArray,
        level: StabilizerLevel, leftFirst: Boolean,
    ): FloatArray {
        val aspect = scale[1] / -scale[0]
        // Rotating the crop swings its corners outwards, which leaves less room to shift it.
        fun roomU(roll: Float) = level.margin - abs(sin(roll)) * aspect * level.crop / 2
        fun roomV(roll: Float) = level.margin - abs(sin(roll)) / aspect * level.crop / 2
        val frameRoll = soft(wanted[2], level.maxRoll)
        val correction = floatArrayOf(
            soft(wanted[0], roomV(frameRoll) * 0.93f), soft(wanted[1], roomU(frameRoll) * 0.93f), frameRoll,
        )
        val strip = FloatArray((COLUMNS + 1) * 8)
        for (column in 0..COLUMNS) {
            val u = column.toFloat() / COLUMNS
            val angle = at(startNs + (readoutNs * if (leftFirst) u else 1 - u).toLong())
            fun total(i: Int, room: Float) = (correction[i] + (angle[i] - middle[i]) * scale[i]).coerceIn(-room, room)
            val roll = total(2, level.maxRoll)
            val dv = total(0, roomV(roll))
            val du = total(1, roomU(roll))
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
        // About eight seconds of a 500 Hz gyro, more than the widest window needs.
        private const val SIZE = 4096
        const val COLUMNS = 16
    }
}
