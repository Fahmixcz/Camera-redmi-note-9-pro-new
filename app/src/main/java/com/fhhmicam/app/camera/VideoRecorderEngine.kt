package com.fhhmicam.app.camera

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.view.Surface
import java.nio.ByteBuffer
import kotlin.concurrent.thread

/** H.264 or HEVC + AAC into an MP4 in MediaStore. Video frames arrive through [start]'s input surface. */
class VideoRecorderEngine(private val context: Context) {
    private lateinit var uri: Uri
    private lateinit var file: ParcelFileDescriptor
    private lateinit var muxer: MediaMuxer
    private lateinit var video: MediaCodec
    private var audio: MediaCodec? = null
    private var mic: AudioRecord? = null
    private lateinit var inputSurface: Surface
    private val workers = mutableListOf<Thread>()

    @Volatile private var recording = false
    private val lock = Any()
    private var videoTrack = -1
    private var audioTrack = -1
    private var muxing = false
    private var sawKeyFrame = false

    @SuppressLint("MissingPermission")
    fun start(width: Int, height: Int, fps: Int, bitrate: Int, orientationHint: Int, withAudio: Boolean, hevc: Boolean): Surface {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "${captureName()}.mp4")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/FhhmiCam")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        uri = checkNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values))
        try {
            file = checkNotNull(resolver.openFileDescriptor(uri, "rw"))
            muxer = MediaMuxer(file.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer.setOrientationHint(orientationHint)

            val mime = if (hevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
            video = MediaCodec.createEncoderByType(mime)
            val limits = video.codecInfo.getCapabilitiesForType(mime)
                .videoCapabilities.bitrateRange
            val format = MediaFormat.createVideoFormat(mime, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, limits.clamp(bitrate))
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            video.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            inputSurface = video.createInputSurface()

            if (withAudio) prepareAudio()
        } catch (e: Exception) {
            release(keep = false)
            throw e
        }

        recording = true
        video.start()
        workers += thread(name = "video-drain") { drain(video, isVideo = true) }
        audio?.let { codec ->
            codec.start()
            mic?.startRecording()
            workers += thread(name = "audio") { encodeAudio(codec) }
        }
        return inputSurface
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
                val buffer: ByteBuffer = codec.getInputBuffer(index)!!
                val read = mic?.read(buffer, minOf(buffer.capacity(), AUDIO_CHUNK))?.coerceAtLeast(0) ?: 0
                // Video frames are stamped with System.nanoTime(), so audio must share that clock.
                val timeUs = System.nanoTime() / 1000 - read / 2 * 1_000_000L / SAMPLE_RATE
                done = !recording
                codec.queueInputBuffer(index, 0, read, timeUs, if (done) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
            }
            write(codec, info, isVideo = false, timeoutUs = 0)
        }
        val deadline = System.nanoTime() + EOS_TIMEOUT_NS
        while (!write(codec, info, isVideo = false, timeoutUs = 10_000) && System.nanoTime() < deadline) Unit
    }

    private fun drain(codec: MediaCodec, isVideo: Boolean) {
        val info = MediaCodec.BufferInfo()
        var deadline = Long.MAX_VALUE
        while (!write(codec, info, isVideo, 10_000)) {
            if (!recording && deadline == Long.MAX_VALUE) deadline = System.nanoTime() + EOS_TIMEOUT_NS
            if (System.nanoTime() > deadline) return
        }
    }

    /** Moves one encoder output to the muxer and reports whether the stream has ended. */
    private fun write(codec: MediaCodec, info: MediaCodec.BufferInfo, isVideo: Boolean, timeoutUs: Long): Boolean {
        val index = codec.dequeueOutputBuffer(info, timeoutUs)
        if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
            synchronized(lock) {
                if (isVideo) videoTrack = muxer.addTrack(codec.outputFormat)
                else audioTrack = muxer.addTrack(codec.outputFormat)
                if (videoTrack >= 0 && (audio == null || audioTrack >= 0)) {
                    muxer.start()
                    muxing = true
                    // Frames encoded before the muxer started are gone; begin the file on a fresh keyframe.
                    video.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
                }
            }
        }
        if (index < 0) return false
        val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
        synchronized(lock) {
            if (isVideo && info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0 && muxing) sawKeyFrame = true
            if (muxing && sawKeyFrame && !isConfig && info.size > 0) {
                muxer.writeSampleData(if (isVideo) videoTrack else audioTrack, codec.getOutputBuffer(index)!!, info)
            }
        }
        codec.releaseOutputBuffer(index, false)
        return info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
    }

    /** The caller must have stopped rendering into the input surface. Returns null if nothing was saved. */
    fun stop(): Uri? {
        recording = false
        runCatching { video.signalEndOfInputStream() }
        workers.forEach { it.join() }
        workers.clear()
        val saved = sawKeyFrame && runCatching { muxer.stop() }.isSuccess
        release(keep = saved)
        return uri.takeIf { saved }
    }

    private fun release(keep: Boolean) {
        runCatching { mic?.release() }
        runCatching { audio?.release() }
        if (::video.isInitialized) runCatching { video.release() }
        if (::inputSurface.isInitialized) inputSurface.release()
        if (::muxer.isInitialized) runCatching { muxer.release() }
        if (::file.isInitialized) runCatching { file.close() }
        val resolver = context.contentResolver
        if (keep) {
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } else {
            resolver.delete(uri, null, null)
        }
    }

    private companion object {
        const val SAMPLE_RATE = 48_000
        const val AUDIO_CHUNK = 4096
        const val EOS_TIMEOUT_NS = 2_000_000_000L
    }
}
