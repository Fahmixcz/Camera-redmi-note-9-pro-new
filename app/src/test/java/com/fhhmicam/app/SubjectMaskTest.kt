package com.fhhmicam.app

import com.fhhmicam.app.camera.SubjectMask
import com.fhhmicam.app.camera.alignment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubjectMaskTest {
    @Test
    fun maskFollowsTheObjectRatherThanTheGuessedOval() {
        val width = 64
        val height = 64
        val red = 0xFFCC2020.toInt()
        val blue = 0xFF2040C0.toInt()
        val pixels = IntArray(width * height) { if (it % width in 20..43 && it / width in 20..43) red else blue }
        val mask = SubjectMask.refine(pixels, width, height, SubjectMask.prior(width, height, null, 0.5f, 0.5f))
        assertTrue(mask[32 * width + 32] > 0.9f)
        assertTrue(mask[22 * width + 22] > 0.7f)
        assertTrue(mask[32 * width + 14] < 0.3f)
    }

    @Test
    fun alignmentFindsAKnownShift() {
        fun scene(x: Int, y: Int) = (x * 37 + y * 91 + x * y * 13) % 251
        val reference = IntArray(48 * 48) { scene(it % 48, it / 48) }
        val moved = IntArray(48 * 48) { scene(it % 48 - 3, it / 48 + 2) }
        assertEquals(-3 to 2, alignment(reference, moved, 48, 48, 6))
    }
}
