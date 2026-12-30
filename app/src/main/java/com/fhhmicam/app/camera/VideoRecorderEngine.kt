package com.fhhmicam.app.camera

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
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
            encoder = AvEncoder(width, height, fps, bitrate, hevc, withAudio, 1f, ::addTrack, ::write)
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
            // Frames encoded before the muxer started are gone; begin the file on a fresh keyframe.
            encoder.requestKeyFrame()
        }
    }

    private fun write(isVideo: Boolean, data: ByteBuffer, info: MediaCodec.BufferInfo) = synchronized<Unit>(lock) {
        if (isVideo && info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0 && muxing) sawKeyFrame = true
        if (muxing && sawKeyFrame) muxer.writeSampleData(if (isVideo) videoTrack else audioTrack, data, info)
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
