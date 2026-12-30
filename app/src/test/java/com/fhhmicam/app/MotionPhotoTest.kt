package com.fhhmicam.app

import com.fhhmicam.app.camera.motionPhoto
import com.fhhmicam.app.camera.motionVideo
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MotionPhotoTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private val exif = bytes(0xFF, 0xE1, 0x00, 0x06, 0x45, 0x78, 0x69, 0x66)
    private val jpeg = bytes(0xFF, 0xD8) + exif + bytes(0xFF, 0xDA, 0x00, 0x02, 0x11, 0xFF, 0xD9)
    private val mp4 = bytes(0, 0, 0, 8, 0x66, 0x74, 0x79, 0x70)

    @Test
    fun clipSurvivesTheRoundTripAndExifStaysFirst() {
        val motion = motionPhoto(jpeg, mp4, 1_500_000)
        assertArrayEquals(mp4, motionVideo(motion))
        assertArrayEquals(bytes(0xFF, 0xD8) + exif, motion.copyOf(2 + exif.size))
        assertNull(motionVideo(jpeg))
    }

    @Test
    fun rewritingReplacesTheOldPacket() {
        val twice = motionPhoto(motionPhoto(jpeg, mp4, 1), mp4, 2)
        assertEquals(1, String(twice, Charsets.ISO_8859_1).split("<x:xmpmeta").size - 1)
    }
}
