package com.fhhmicam.app

import com.fhhmicam.app.camera.stillSize
import org.junit.Assert.assertEquals
import org.junit.Test

class StillSizeTest {
    private val sizes = listOf(64_000_000L, 42_900_000L, 16_000_000L, 8_000_000L, 2_000_000L)

    @Test
    fun eachLevelIsLighterAndHugeSizesAreNeverPicked() {
        assertEquals(listOf(16_000_000L, 8_000_000L, 2_000_000L), (0..2).map { level -> stillSize(sizes, level) { it } })
        assertEquals(20_000_000L, stillSize(listOf(20_000_000L, 40_000_000L), 0) { it })
    }
}
