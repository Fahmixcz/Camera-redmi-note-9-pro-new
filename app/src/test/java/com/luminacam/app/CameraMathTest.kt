package com.luminacam.app

import com.luminacam.app.camera.kelvinToGains
import com.luminacam.app.camera.shutterLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraMathTest {
    @Test
    fun warmLightBoostsBlueAndCoolLightBoostsRed() {
        val (warmRed, _, warmBlue) = kelvinToGains(2500)
        val (coolRed, _, coolBlue) = kelvinToGains(8000)
        assertTrue(warmBlue > warmRed)
        assertTrue(coolRed > coolBlue)
        for (k in 2000..8000 step 100) assertTrue(kelvinToGains(k).all { it >= 1f && it.isFinite() })
    }

    @Test
    fun shutterLabels() {
        assertEquals("1/8000", shutterLabel(125_000))
        assertEquals("32s", shutterLabel(32_000_000_000))
    }
}
