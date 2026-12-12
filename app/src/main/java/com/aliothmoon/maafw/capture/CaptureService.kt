package com.aliothmoon.maafw.capture

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.aliothmoon.maafw.R
import timber.log.Timber

/** The foreground-service type must be active before obtaining the projection. */
class CaptureService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            OrdinaryCapture.serviceDestroyed(this)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val id = intent?.getStringExtra(OrdinaryCapture.EXTRA_ID).orEmpty()
        try {
            startNotification()
            check(OrdinaryCapture.waitingFor(id))
            @Suppress("DEPRECATION")
            val token = checkNotNull(intent?.getParcelableExtra<Intent>(EXTRA_CONSENT))
            val manager = checkNotNull(getSystemService(MediaProjectionManager::class.java))
            val projection = checkNotNull(manager.getMediaProjection(Activity.RESULT_OK, token))
            try {
                check(OrdinaryCapture.granted(id, this, projection))
            } catch (failure: Exception) {
                projection.stop()
                throw failure
            }
        } catch (failure: Exception) {
            Timber.w(failure, "Screen capture unavailable")
            OrdinaryCapture.denied(id)
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun startNotification() {
        val title = getString(R.string.projection_notification_title)
        val channel = NotificationChannel(CHANNEL, title, NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        val stop = PendingIntent.getService(
            this, 0, Intent(this, CaptureService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(getString(R.string.projection_notification_text))
            .setContentIntent(stop)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION, notification)
        }
    }

    override fun onDestroy() {
        OrdinaryCapture.serviceDestroyed(this)
        super.onDestroy()
    }

    companion object {
        const val EXTRA_CONSENT = "consent"
        private const val CHANNEL = "ordinary_capture"
        private const val NOTIFICATION = 72710
        private const val STOP = "stop_projection"
    }
}
