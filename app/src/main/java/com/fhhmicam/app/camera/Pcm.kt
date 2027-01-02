package com.fhhmicam.app.camera

import java.nio.ByteBuffer

/**
 * Adds the mono PCM16 [voice] to both channels of the stereo PCM16 [music], clipping rather than wrapping around.
 * Both buffers must be in native byte order.
 */
fun mixVoice(music: ByteBuffer, voice: ByteBuffer, voiceBytes: Int) {
    for (sample in 0 until voiceBytes / 2) {
        val spoken = voice.getShort(sample * 2)
        for (channel in 0..1) {
            val at = (sample * 2 + channel) * 2
            val mixed = (music.getShort(at) + spoken).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            music.putShort(at, mixed.toShort())
        }
    }
}
