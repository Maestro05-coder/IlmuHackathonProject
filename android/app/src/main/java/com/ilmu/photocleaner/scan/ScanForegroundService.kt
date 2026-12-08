package com.ilmu.photocleaner.scan

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.ilmu.photocleaner.R

/**
 * Foreground anchor for the whole-gallery background scan: keeps the
 * process alive and shows live progress while the user is outside the
 * app. The scan itself runs in the activity-scoped ViewModel — this
 * service holds the process (dataSync type) and mirrors [PROGRESS]
 * updates into its notification. Started/stopped by the app shell while
 * the app is visible (an Android 14+ requirement for dataSync FGS).
 */
class ScanForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START, ACTION_PROGRESS -> {
                val progress = intent.getIntExtra(EXTRA_PROGRESS, 0)
                startAsForeground(progress)
            }

            ACTION_STOP -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun startAsForeground(progress: Int) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.scan_notification_channel),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
        val notification = notification(progress)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun notification(progress: Int): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.scan_notification_title))
            .setContentText(getString(R.string.scan_notification_progress, progress))
            .setProgress(100, progress, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

    companion object {
        const val ACTION_START = "com.ilmu.photocleaner.scan.START"
        const val ACTION_PROGRESS = "com.ilmu.photocleaner.scan.PROGRESS"
        const val ACTION_STOP = "com.ilmu.photocleaner.scan.STOP"
        const val EXTRA_PROGRESS = "progress"
        private const val CHANNEL_ID = "gallery_scan"
        private const val NOTIFICATION_ID = 1
    }
}
