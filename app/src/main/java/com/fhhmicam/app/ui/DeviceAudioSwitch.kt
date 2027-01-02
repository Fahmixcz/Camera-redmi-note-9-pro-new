package com.fhhmicam.app.ui

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.fhhmicam.app.camera.DeviceAudioService

/** Turns recording of the phone's own sound on, after Android's capture prompt, or off. */
@Composable
fun rememberDeviceAudioSwitch(): (Boolean) -> Unit {
    val context = LocalContext.current
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.takeIf { result.resultCode == Activity.RESULT_OK }?.let { DeviceAudioService.start(context, it) }
    }
    return { on -> if (on) consent.launch(DeviceAudioService.consent(context)) else DeviceAudioService.stop(context) }
}
