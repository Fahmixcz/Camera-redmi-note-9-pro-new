package com.fhhmicam.app

import com.fhhmicam.app.sensors.CameraPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StabilizerTest {
    private fun centre(m: FloatArray) = (m[0] + m[4]) / 2 + m[12] to (m[1] + m[5]) / 2 + m[13]

    @Test
    fun jitterMovesTheSampleTowardsTheSteadyView() {
        val path = CameraPath()
        path.add(0, 0f, 0f, 0f)
        path.warp(0, 0.75f, 4f / 3)
        path.add(20_000_000, 0f, 1f, 0f)
        val (u, v) = centre(path.warp(20_000_000, 0.75f, 4f / 3))
        assertTrue(u > 0.51f)
        assertEquals(0.5f, v, 1e-4f)
    }

    @Test
    fun hardShakeNeverSamplesOutsideTheFrame() {
        for (sign in floatArrayOf(-1f, 1f)) for (roll in floatArrayOf(-1f, 1f)) {
            val path = CameraPath()
            path.add(0, 0f, 0f, 0f)
            path.warp(0, 0.75f, 16f / 9)
            path.add(90_000_000, 5 * sign, 5 * sign, 5 * roll)
            val m = path.warp(90_000_000, 0.75f, 16f / 9)
            for (x in 0..1) for (y in 0..1) {
                assertTrue(m[0] * x + m[4] * y + m[12] in 0f..1f)
                assertTrue(m[1] * x + m[5] * y + m[13] in 0f..1f)
            }
        }
    }

    @Test
    fun aHeldViewSettlesBackToTheCentre() {
        val path = CameraPath()
        path.add(0, 0f, 0f, 0f)
        path.warp(0, 0.75f, 4f / 3)
        path.add(50_000_000, 0f, 1f, 0f)
        var m = path.warp(50_000_000, 0.75f, 4f / 3)
        for (i in 2..150) m = path.warp(i * 33_000_000L, 0.75f, 4f / 3)
        assertEquals(0.5f, centre(m).first, 1e-3f)
    }
}
