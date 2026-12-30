package com.fhhmicam.app.camera

import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.os.Build
import android.util.Range
import kotlin.math.atan

class CameraLensManager(private val manager: CameraManager) {

    fun probe(): List<Lens> {
        // MIUI/HyperOS omits auxiliary sensors from cameraIdList, yet they answer to direct ids.
        val ids = (manager.cameraIdList.toList() + (0..63).map(Int::toString)).distinct()
        val cameras = ids.mapNotNull { id ->
            runCatching { manager.getCameraCharacteristics(id) }.getOrNull()?.let { id to it }
        }.filter { (_, c) -> c.get(C.SCALER_STREAM_CONFIGURATION_MAP) != null }
            .distinctBy { (_, c) -> Triple(c.get(C.LENS_FACING), c.focal, c.get(C.SENSOR_INFO_PIXEL_ARRAY_SIZE)) }

        val back = cameras.filter { it.second.get(C.LENS_FACING) == CameraMetadata.LENS_FACING_BACK }
        val main = back.maxByOrNull { it.second.megapixels }
        val ultrawide = main?.let { m ->
            back.filter { it.first != m.first && it.second.horizontalFov > m.second.horizontalFov + 15 }
                .maxByOrNull { it.second.horizontalFov }
        }
        // The 2 MP depth sensor falls below this window.
        val macro = back.firstOrNull {
            it.first != main?.first && it.first != ultrawide?.first && it.second.megapixels in 4.0..6.5
        }
        val front = cameras.firstOrNull { it.second.get(C.LENS_FACING) == CameraMetadata.LENS_FACING_FRONT }

        return listOfNotNull(
            ultrawide?.let { lens(it.first, LensKind.ULTRAWIDE, it.second) },
            main?.let { lens(it.first, LensKind.MAIN, it.second) },
            macro?.let { lens(it.first, LensKind.MACRO, it.second) },
            front?.let { lens(it.first, LensKind.FRONT, it.second) },
        )
    }

    private val C.focal get() = get(C.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()

    private val C.megapixels: Double
        get() = get(C.SENSOR_INFO_PIXEL_ARRAY_SIZE)?.let { it.width * it.height / 1e6 } ?: 0.0

    private val C.horizontalFov: Double
        get() {
            val width = get(C.SENSOR_INFO_PHYSICAL_SIZE)?.width ?: return 0.0
            val focal = focal ?: return 0.0
            return Math.toDegrees(2.0 * atan(width / (2.0 * focal)))
        }

    private fun lens(id: String, kind: LensKind, c: C): Lens {
        val map = c.get(C.SCALER_STREAM_CONFIGURATION_MAP)!!
        val capabilities = c.get(C.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
        val raw = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW in capabilities
        return Lens(
            id = id,
            kind = kind,
            characteristics = c,
            sensorOrientation = c.get(C.SENSOR_ORIENTATION) ?: 90,
            activeArray = c.get(C.SENSOR_INFO_ACTIVE_ARRAY_SIZE)!!,
            minFocusDistance = c.get(C.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f,
            exposureRange = c.get(C.SENSOR_INFO_EXPOSURE_TIME_RANGE),
            isoRange = c.get(C.SENSOR_INFO_SENSITIVITY_RANGE),
            manualSensor = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in capabilities,
            manualWhiteBalance =
                CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING in capabilities,
            raw = raw,
            previewSizes = map.getOutputSizes(SurfaceTexture::class.java).orEmpty().toList(),
            jpegSizes = map.getOutputSizes(ImageFormat.JPEG).orEmpty().toList() +
                map.getHighResolutionOutputSizes(ImageFormat.JPEG).orEmpty(),
            rawSize = if (raw) map.getOutputSizes(ImageFormat.RAW_SENSOR)?.maxByOrNull { it.pixels } else null,
            hasFlash = c.get(C.FLASH_INFO_AVAILABLE) == true,
            hdr = c.get(C.CONTROL_AVAILABLE_SCENE_MODES)?.contains(CameraMetadata.CONTROL_SCENE_MODE_HDR) == true,
            evRange = c.get(C.CONTROL_AE_COMPENSATION_RANGE) ?: Range(0, 0),
            evStep = c.get(C.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0f,
            fpsRanges = c.get(C.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty().toList(),
            maxZoom = c.get(C.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f,
            minZoom = if (Build.VERSION.SDK_INT >= 30) c.get(C.CONTROL_ZOOM_RATIO_RANGE)?.lower ?: 1f else 1f,
        )
    }
}
