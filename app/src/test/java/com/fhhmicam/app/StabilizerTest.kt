package com.fhhmicam.app

import com.fhhmicam.app.sensors.CameraPath
import com.fhhmicam.app.sensors.StabilizerLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StabilizerTest {
    private val level = StabilizerLevel.NORMAL

    private fun CameraPath.warp(timeNs: Long, readoutNs: Long = 0, level: StabilizerLevel = this@StabilizerTest.level) =
        warp(timeNs, readoutNs, 0.75f, 4f / 3, level, false)

    /** Texture coordinate sampled at the middle of [column]. */
    private fun sample(strip: FloatArray, column: Int = CameraPath.COLUMNS / 2) =
        (strip[column * 8 + 2] + strip[column * 8 + 6]) / 2 to (strip[column * 8 + 3] + strip[column * 8 + 7]) / 2

    @Test
    fun jitterMovesTheSampleTowardsTheSteadyView() {
        val path = CameraPath()
        path.add(0, 0f, 0f, 0f)
        path.warp(0)
        path.add(20_000_000, 0f, 1f, 0f)
        val (u, v) = sample(path.warp(20_000_000))
        assertTrue(u > 0.51f)
        assertEquals(0.5f, v, 1e-4f)
    }

    @Test
    fun rollingShutterShiftsEachColumnByItsReadoutTime() {
        val path = CameraPath()
        for (i in 0..10) path.add(i * 5_000_000L, 0f, 0.5f, 0f)
        path.warp(10_000_000, readoutNs = 30_000_000)
        val strip = path.warp(10_000_000, readoutNs = 30_000_000)
        val spread = { a: Int, b: Int -> sample(strip, b).first - sample(strip, a).first }
        // The right edge is read first here, so it has turned less than the left edge.
        val plain = level.crop
        assertTrue(spread(0, CameraPath.COLUMNS) < plain - 0.01f)
    }

    private fun CameraPath.lookAhead(timeNs: Long) = lookAhead(timeNs, 0, 0.75f, 4f / 3, level, false)

    @Test
    fun lookAheadLeavesASteadyPanAloneEvenWhereTheFootageEnds() {
        val pan = CameraPath()
        for (i in 0..400) pan.add(i * 5_000_000L, 0f, 0.2f, 0f)
        for (timeNs in longArrayOf(1_000_000_000, 2_000_000_000)) {
            assertEquals(0.5f, sample(pan.lookAhead(timeNs)).first, 2e-3f)
        }
    }

    @Test
    fun lookAheadCancelsAWalkingSway() {
        val path = CameraPath()
        // One degree of sway each way, twice a second.
        val rate = { i: Int -> 0.0175 * 4 * Math.PI * kotlin.math.cos(4 * Math.PI * i / 200) }
        for (i in 0..800) path.add(i * 5_000_000L, 0f, rate(i).toFloat(), 0f)
        // At the peak the crop has to move by the whole sway to hold the view still.
        val swayAt = 2_125_000_000L
        assertEquals(0.75f * 4f / 3 * 0.0175f, sample(path.lookAhead(swayAt)).first - 0.5f, 2e-3f)
    }

    @Test
    fun theViewfinderStaysNearTheRealViewWhenAPanStops() {
        val path = CameraPath()
        var farthest = 0f
        for (i in 0..900) {
            val rate = if (i in 200..600) 0.7f else 0f
            path.add(i * 5_000_000L, 0f, rate, 0f)
            if (i % 6 == 0) {
                val u = sample(path.warp(i * 5_000_000L)).first
                if (i > 600) farthest = maxOf(farthest, 0.5f - u)
            }
        }
        assertTrue(farthest < 0.3f * level.margin + 1e-3f)
    }

    @Test
    fun hardShakeNeverSamplesOutsideTheFrame() {
        for (level in StabilizerLevel.entries) for (x in floatArrayOf(-5f, 5f)) for (z in floatArrayOf(-5f, 5f)) {
            val path = CameraPath()
            path.add(0, 0f, 0f, 0f)
            path.warp(0, level = level)
            path.add(90_000_000, x, x, z)
            val strip = path.warp(90_000_000, readoutNs = 30_000_000, level = level)
            for (i in strip.indices step 4) {
                assertTrue(strip[i + 2] in 0f..1f)
                assertTrue(strip[i + 3] in 0f..1f)
            }
        }
    }

    @Test
    fun aHeldViewSettlesBackToTheCentre() {
        val path = CameraPath()
        path.add(0, 0f, 0f, 0f)
        path.warp(0)
        path.add(50_000_000, 0f, 1f, 0f)
        var strip = path.warp(50_000_000)
        for (i in 2..150) strip = path.warp(i * 33_000_000L)
        assertEquals(0.5f, sample(strip).first, 1e-3f)
    }
}
