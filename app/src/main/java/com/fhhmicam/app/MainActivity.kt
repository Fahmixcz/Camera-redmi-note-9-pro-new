package com.fhhmicam.app

import android.Manifest
import android.content.pm.PackageManager
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.fhhmicam.app.ui.CameraScreen
import com.fhhmicam.app.ui.PermissionScreen
import com.fhhmicam.app.ui.VolumeKey

class MainActivity : ComponentActivity() {
    private val viewModel: CameraViewModel by viewModels()
    private var glView: GLSurfaceView? = null
    private var granted by mutableStateOf(false)
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = hasCamera()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        granted = hasCamera()
        if (!granted) requestPermissions()
        setContent {
            if (granted) {
                CameraScreen(viewModel) {
                    GLSurfaceView(it).also { view ->
                        viewModel.renderer.attach(view)
                        glView = view
                    }
                }
            } else {
                PermissionScreen(::requestPermissions)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        granted = hasCamera()
        glView?.onResume()
        viewModel.resume()
    }

    override fun onPause() {
        // Recording must be finalised while the GL thread is still running.
        viewModel.pause()
        glView?.onPause()
        super.onPause()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode != KeyEvent.KEYCODE_VOLUME_UP && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return super.onKeyDown(keyCode, event)
        }
        val state = viewModel.state.value
        when (state.prefs.volumeKey) {
            VolumeKey.VOLUME -> return super.onKeyDown(keyCode, event)
            VolumeKey.ZOOM -> viewModel.pinch(if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) 1.15f else 1 / 1.15f)
            else -> if (event.repeatCount == 0) event.startTracking()
        }
        return true
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent): Boolean {
        val state = viewModel.state.value
        val burst = keyCode == KeyEvent.KEYCODE_VOLUME_UP && state.prefs.volumeKey == VolumeKey.SHUTTER
        if (!burst || state.mode.video || !granted) return false
        viewModel.shutter(burst = true)
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        val volume = keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
        if (!volume || !event.isTracking || event.isCanceled || !granted) return super.onKeyUp(keyCode, event)
        val countdown = viewModel.state.value.prefs.volumeKey == VolumeKey.COUNTDOWN
        viewModel.shutter(minTimer = if (countdown) 3 else 0)
        return true
    }

    private fun hasCamera() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun requestPermissions() =
        permissions.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
}
