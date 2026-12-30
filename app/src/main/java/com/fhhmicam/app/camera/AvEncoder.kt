package com.fhhmicam.app.camera

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.os.Bundle
import android.view.Surface
import java.nio.ByteBuffer
import kotlin.concurrent.thread

/**
 * H.264 or HEVC + mono AAC. Video frames arrive through [surface]; encoded output is handed to the
 * callbacks, which run on two different threads.
 */
class AvEncoder(
    width: Int,
    height: Int,
    fps: Int,
    bitrate: Int,
    hevc: Boolean,
    withAudio: Boolean,
    keyFrameSeconds: Float,
    private val onFormat: (isVideo: Boolean, format: MediaFormat) -> Unit,
    private val onSample: (isVideo: Boolean, data: ByteBuffer, info: MediaCodec.BufferInfo) -> Unit,
) {
    private lateinit var video: MediaCodec
    private var audio: MediaCodec? = null
    private var mic: AudioRecord? = null
    lateinit var surface: Surface
        private set
    private val workers = mutableListOf<Thread>()
    @Volatile private var running = false

    val hasAudio get() = audio != null

    init {
        try {
            val mime = if (hevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
            video = MediaCodec.createEncoderByType(mime)
            val limits = video.codecInfo.getCapabilitiesForType(mime).videoCapabilities.bitrateRange
            val format = MediaFormat.createVideoFormat(mime, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, limits.clamp(bitrate))
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setFloat(MediaFormat.KEY_I_FRAME_INTERVAL, keyFrameSeconds)
            }
            video.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            surface = video.createInputSurface()
            if (withAudio) prepareAudio()
        } catch (e: Exception) {
            release()
            throw e
        }
    }

    fun start() {
        running = true
        video.start()
        workers += thread(name = "video-drain") { drain(video) }
        audio?.let { codec ->
            codec.start()
            mic?.startRecording()
            workers += thread(name = "audio") { encodeAudio(codec) }
        }
    }

    fun requestKeyFrame() = video.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })

    /** Flushes both streams. The caller must have stopped rendering into [surface]. */
    fun stop() {
        running = false
        runCatching { video.signalEndOfInputStream() }
        workers.forEach { it.join() }
        workers.clear()
        release()
    }

    private fun release() {
        runCatching { mic?.release() }
        runCatching { audio?.release() }
        if (::video.isInitialized) runCatching { video.release() }
        if (::surface.isInitialized) surface.release()
    }

    @SuppressLint("MissingPermission")
    private fun prepareAudio() {
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        mic = AudioRecord(
            MediaRecorder.AudioSource.CAMCORDER, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuffer, AUDIO_CHUNK) * 4,
        )
        audio = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, AUDIO_CHUNK)
            }
            configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
    }

    private fun encodeAudio(codec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        var done = false
        while (!done) {
            val index = codec.dequeueInputBuffer(10_000)
            if (index >= 0) {
                val buffer = codec.getInputBuffer(index)!!
                val read = mic?.read(buffer, minOf(buffer.capacity(), AUDIO_CHUNK))?.coerceAtLeast(0) ?: 0
                // Video frames are stamped with System.nanoTime(), so audio must share that clock.
                val timeUs = System.nanoTime() / 1000 - read / 2 * 1_000_000L / SAMPLE_RATE
                done = !running
                codec.queueInputBuffer(index, 0, read, timeUs, if (done) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
            }
            emit(codec, info, isVideo = false, timeoutUs = 0)
        }
        val deadline = System.nanoTime() + EOS_TIMEOUT_NS
        while (!emit(codec, info, isVideo = false, timeoutUs = 10_000) && System.nanoTime() < deadline) Unit
    }

    private fun drain(codec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        var deadline = Long.MAX_VALUE
        while (!emit(codec, info, isVideo = true, timeoutUs = 10_000)) {
            if (!running && deadline == Long.MAX_VALUE) deadline = System.nanoTime() + EOS_TIMEOUT_NS
            if (System.nanoTime() > deadline) return
        }
    }

    /** Hands one encoder output on and reports whether the stream has ended. */
    private fun emit(codec: MediaCodec, info: MediaCodec.BufferInfo, isVideo: Boolean, timeoutUs: Long): Boolean {
        val index = codec.dequeueOutputBuffer(info, timeoutUs)
        if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) onFormat(isVideo, codec.outputFormat)
        if (index < 0) return false
        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
            onSample(isVideo, codec.getOutputBuffer(index)!!, info)
        }
        codec.releaseOutputBuffer(index, false)
        return info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
    }

    private companion object {
        const val SAMPLE_RATE = 48_000
        const val AUDIO_CHUNK = 4096
        const val EOS_TIMEOUT_NS = 2_000_000_000L
    }
}
