package com.fhhmicam.app.camera

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import com.fhhmicam.app.R
import kotlinx.coroutines.flow.MutableStateFlow

/** Holds the MediaProjection that lets a recording hear what the phone is playing. */
class DeviceAudioService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Suara HP", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_info)
            .setContentTitle("Suara HP ikut direkam di video")
            .build()
        // Android only hands out a projection to an app that is already running this kind of foreground service.
        startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        @Suppress("DEPRECATION")
        val consent = intent?.getParcelableExtra<Intent>(CONSENT)
        val granted = consent?.let {
            runCatching {
                getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK, it)
            }.getOrNull()
        }
        if (granted == null) {
            stopSelf()
        } else {
            granted.registerCallback(
                object : MediaProjection.Callback() {
                    override fun onStop() {
                        stopSelf()
                    }
                },
                null,
            )
            projection.value = granted
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        projection.value?.stop()
        projection.value = null
    }

    companion object {
        private const val CHANNEL = "device_audio"
        private const val CONSENT = "consent"
        val projection = MutableStateFlow<MediaProjection?>(null)

        fun consent(context: Context): Intent {
            val manager = context.getSystemService(MediaProjectionManager::class.java)
            // Sharing a single app would limit the sound to that app.
            return if (Build.VERSION.SDK_INT >= 34) {
                manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else {
                manager.createScreenCaptureIntent()
            }
        }

        fun start(context: Context, consent: Intent) {
            context.startForegroundService(Intent(context, DeviceAudioService::class.java).putExtra(CONSENT, consent))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, DeviceAudioService::class.java))
        }
    }
}
