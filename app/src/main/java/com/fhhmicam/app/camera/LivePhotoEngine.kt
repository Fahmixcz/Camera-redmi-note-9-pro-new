package com.fhhmicam.app.camera

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

const val LIVE_HALF_US = 1_500_000L

/** Keeps the last few seconds of encoded preview so a clip can start before the shutter was pressed. */
class LivePhotoEngine(width: Int, height: Int, withMic: Boolean) {
    private class Sample(val video: Boolean, val data: ByteArray, val timeUs: Long, val flags: Int)

    private val ring = ArrayDeque<Sample>()
    private var videoFormat: MediaFormat? = null
    private var audioFormat: MediaFormat? = null
    private var keyFrameUs = 0L
    private val encoder = AvEncoder(width, height, 30, 16_000_000, hevc = false, withMic, null, 0.5f, ::keep, ::add)
    val surface get() = encoder.surface

    init {
        encoder.start()
    }

    private fun keep(isVideo: Boolean, format: MediaFormat) = synchronized<Unit>(ring) {
        if (isVideo) videoFormat = format else audioFormat = format
    }

    private fun add(isVideo: Boolean, data: ByteBuffer, info: MediaCodec.BufferInfo) {
        val bytes = ByteArray(info.size)
        data.position(info.offset)
        data.get(bytes)
        // Encoders count the keyframe interval in frames, so a slow camera (low light) needs it by the clock.
        if (isVideo && info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0) {
            keyFrameUs = info.presentationTimeUs
        } else if (isVideo && info.presentationTimeUs - keyFrameUs > 500_000) {
            keyFrameUs = info.presentationTimeUs
            encoder.requestKeyFrame()
        }
        synchronized(ring) {
            ring.addLast(Sample(isVideo, bytes, info.presentationTimeUs, info.flags))
            while (ring.first().timeUs < info.presentationTimeUs - KEEP_US) ring.removeFirst()
        }
    }

    /**
     * Writes the clip around [shutterUs] (System.nanoTime based) and returns where in it the still was
     * taken. Call once [LIVE_HALF_US] has passed since the shutter. Works after [release] too.
     */
    fun clip(shutterUs: Long, orientationHint: Int, file: File): Long {
        val (samples, video, audio) = synchronized(ring) {
            Triple(ring.toList(), checkNotNull(videoFormat) { "Encoder belum siap" }, audioFormat)
        }
        val keys = samples.filter { it.video && it.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0 }
        val start = (keys.lastOrNull { it.timeUs <= shutterUs - LIVE_HALF_US } ?: keys.firstOrNull())?.timeUs
            ?: error("Belum ada frame")
        val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            muxer.setOrientationHint(orientationHint)
            val videoTrack = muxer.addTrack(video)
            val audioTrack = audio?.let(muxer::addTrack)
            muxer.start()
            val info = MediaCodec.BufferInfo()
            samples.filter { it.timeUs in start..shutterUs + LIVE_HALF_US }.forEach {
                val track = if (it.video) videoTrack else audioTrack ?: return@forEach
                info.set(0, it.data.size, it.timeUs - start, it.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv())
                muxer.writeSampleData(track, ByteBuffer.wrap(it.data), info)
            }
            muxer.stop()
        } finally {
            muxer.release()
        }
        return (shutterUs - start).coerceAtLeast(0)
    }

    /** The caller must have stopped rendering into [surface]. */
    fun release() = encoder.stop()

    private companion object {
        const val KEEP_US = 2 * LIVE_HALF_US + 3_000_000
    }
}
