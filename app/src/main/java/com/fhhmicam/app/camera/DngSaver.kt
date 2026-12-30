package com.fhhmicam.app.camera

import android.content.ContentValues
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.media.Image
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun captureName(): String = "FHHMI_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())

class DngSaver(private val context: Context) {

    fun saveJpeg(name: String, bytes: ByteArray): Uri =
        write("$name.jpg", "image/jpeg") { it.write(bytes) }

    fun read(uri: Uri): ByteArray = checkNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() }

    fun rewrite(uri: Uri, bytes: ByteArray) =
        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }

    fun saveDng(
        name: String,
        characteristics: CameraCharacteristics,
        result: CaptureResult,
        image: Image,
        rotationDegrees: Int,
    ): Uri = write("$name.dng", "image/x-adobe-dng") { out ->
        DngCreator(characteristics, result).use {
            it.setOrientation(
                when (rotationDegrees) {
                    90 -> ExifInterface.ORIENTATION_ROTATE_90
                    180 -> ExifInterface.ORIENTATION_ROTATE_180
                    270 -> ExifInterface.ORIENTATION_ROTATE_270
                    else -> ExifInterface.ORIENTATION_NORMAL
                },
            )
            it.writeImage(out, image)
        }
    }

    /** Edited pixels are already upright; re-encoding drops metadata, so the shooting tags are carried over from the HAL's JPEG. */
    fun copyExif(source: ByteArray, target: Uri) {
        val from = ExifInterface(ByteArrayInputStream(source))
        context.contentResolver.openFileDescriptor(target, "rw")?.use { pfd ->
            val to = ExifInterface(pfd.fileDescriptor)
            EXIF_TAGS.forEach { tag -> from.getAttribute(tag)?.let { to.setAttribute(tag, it) } }
            to.saveAttributes()
        }
    }

    private fun write(displayName: String, mime: String, block: (OutputStream) -> Unit): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/FhhmiCam")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
        try {
            checkNotNull(resolver.openOutputStream(uri)).use(block)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return uri
    }

    private companion object {
        val EXIF_TAGS = listOf(
            ExifInterface.TAG_DATETIME,
            ExifInterface.TAG_DATETIME_ORIGINAL,
            ExifInterface.TAG_MAKE,
            ExifInterface.TAG_MODEL,
            ExifInterface.TAG_EXPOSURE_TIME,
            ExifInterface.TAG_F_NUMBER,
            ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
            ExifInterface.TAG_FOCAL_LENGTH,
            ExifInterface.TAG_FLASH,
            ExifInterface.TAG_WHITE_BALANCE,
        )
    }
}
