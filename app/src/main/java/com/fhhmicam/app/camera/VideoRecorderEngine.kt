package com.fhhmicam.app.camera

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.projection.MediaProjection
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.view.Surface
import java.nio.ByteBuffer

/** An [AvEncoder] muxed into an MP4 in MediaStore. */
class VideoRecorderEngine(private val context: Context) {
    private lateinit var uri: Uri
    private lateinit var file: ParcelFileDescriptor
    private lateinit var muxer: MediaMuxer
    private lateinit var encoder: AvEncoder

    private val lock = Any()
    private var videoTrack = -1
    private var audioTrack = -1
    private var muxing = false
    private var sawKeyFrame = false
    private var pausedAtUs = 0L
    private val pauses = mutableListOf<Pair<Long, Long>>()
    private val early = mutableListOf<Pair<ByteBuffer, MediaCodec.BufferInfo>>()
    private val lastUs = longArrayOf(Long.MIN_VALUE, Long.MIN_VALUE)

    /** Paused time is cut out of the file by shifting every later timestamp back. */
    fun setPaused(paused: Boolean) = synchronized<Unit>(lock) {
        val now = System.nanoTime() / 1000
        if (paused) {
            if (pausedAtUs == 0L) pausedAtUs = now
        } else if (pausedAtUs != 0L) {
            pauses += pausedAtUs to now
            pausedAtUs = 0
        }
    }

    fun start(
        width: Int, height: Int, fps: Int, bitrate: Int, orientationHint: Int, hevc: Boolean,
        withMic: Boolean, playback: MediaProjection?,
    ): Surface {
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
            encoder = AvEncoder(width, height, fps, bitrate, hevc, withMic, playback, 1f, ::addTrack, ::write)
        } catch (e: Exception) {
            release(keep = false)
            throw e
        }
        encoder.start()
        return encoder.surface
    }

    private fun addTrack(isVideo: Boolean, format: MediaFormat) = synchronized<Unit>(lock) {
        if (isVideo) videoTrack = muxer.addTrack(format) else audioTrack = muxer.addTrack(format)
        if (videoTrack >= 0 && (!encoder.hasAudio || audioTrack >= 0)) {
            muxer.start()
            muxing = true
            early.forEach { (data, info) -> append(false, data, info) }
            early.clear()
            // Frames encoded before the muxer started are gone; begin the file on a fresh keyframe.
            encoder.requestKeyFrame()
        }
    }

    private fun write(isVideo: Boolean, data: ByteBuffer, info: MediaCodec.BufferInfo) = synchronized<Unit>(lock) {
        if (!muxing) {
            // Video is held back for stabilisation, so the sound from before the muxer can start is kept for it.
            if (!isVideo) early += copy(data, info)
            return@synchronized
        }
        if (isVideo && info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0) sawKeyFrame = true
        if (!isVideo || sawKeyFrame) append(isVideo, data, info)
    }

    private fun append(isVideo: Boolean, data: ByteBuffer, info: MediaCodec.BufferInfo) {
        val time = info.presentationTimeUs
        // The microphone keeps running through a pause; the renderer sends no picture for one.
        if (!isVideo && (pausedAtUs in 1..time || pauses.any { time in it.first..it.second })) return
        info.presentationTimeUs = time - pauses.sumOf { (from, to) -> if (from < time) to - from else 0L }
        val track = if (isVideo) 0 else 1
        if (info.presentationTimeUs <= lastUs[track]) return
        lastUs[track] = info.presentationTimeUs
        muxer.writeSampleData(if (isVideo) videoTrack else audioTrack, data, info)
    }

    private fun copy(data: ByteBuffer, info: MediaCodec.BufferInfo): Pair<ByteBuffer, MediaCodec.BufferInfo> {
        val bytes = ByteBuffer.allocate(info.size)
        data.position(info.offset)
        data.limit(info.offset + info.size)
        bytes.put(data).flip()
        return bytes to MediaCodec.BufferInfo().apply { set(0, info.size, info.presentationTimeUs, info.flags) }
    }

    /** The caller must have stopped rendering into the input surface. Returns null if nothing was saved. */
    fun stop(): Uri? {
        encoder.stop()
        val saved = sawKeyFrame && runCatching { muxer.stop() }.isSuccess
        release(keep = saved)
        return uri.takeIf { saved }
    }

    private fun release(keep: Boolean) {
        if (::muxer.isInitialized) runCatching { muxer.release() }
        if (::file.isInitialized) runCatching { file.close() }
        val resolver = context.contentResolver
        if (keep) {
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } else {
            resolver.delete(uri, null, null)
        }
    }
}
