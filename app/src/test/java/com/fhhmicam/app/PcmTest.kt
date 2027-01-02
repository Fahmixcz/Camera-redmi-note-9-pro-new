package com.fhhmicam.app

import com.fhhmicam.app.camera.mixVoice
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PcmTest {
    private fun pcm(vararg samples: Int) = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.nativeOrder())
        .also { buffer -> samples.forEachIndexed { i, s -> buffer.putShort(i * 2, s.toShort()) } }

    @Test
    fun voiceIsAddedToBothChannelsAndClipsInsteadOfWrapping() {
        val music = pcm(100, -100, 32_000, -32_000, 7, 7)
        mixVoice(music, pcm(50, 2_000, 9_999), voiceBytes = 4)
        assertArrayEquals(pcm(150, -50, 32_767, -30_000, 7, 7).array(), music.array())
    }
}
