package com.fhhmicam.app

import com.fhhmicam.app.camera.findDocument
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DocumentScannerTest {
    private fun frame(paint: (Int, Int) -> Boolean) = IntArray(100 * 100) { if (paint(it % 100, it / 100)) 220 else 40 }

    @Test
    fun findsTheCornersOfASheet() {
        val corners = findDocument(frame { x, y -> x in 20..70 && y in 10..90 }, 100, 100)
        assertArrayEquals(floatArrayOf(20f, 10f, 70f, 10f, 70f, 90f, 20f, 90f), corners, 0f)
    }

    @Test
    fun ignoresFlatFramesSmallBlobsAndOddShapes() {
        assertNull(findDocument(IntArray(100 * 100) { 128 }, 100, 100))
        assertNull(findDocument(frame { x, y -> x < 20 && y < 20 }, 100, 100))
        assertNull(findDocument(frame { x, y -> x in 10..25 || y in 75..90 }, 100, 100))
    }
}
