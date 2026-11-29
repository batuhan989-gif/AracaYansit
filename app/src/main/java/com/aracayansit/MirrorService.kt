package com.aracayansit

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.IntentCompat

/**
 * Ekran yakalama izni (MediaProjection) ön plan hizmeti içinde tutulmak zorunda.
 * Bu hizmet izni alır, MirrorManager'a verir ve bildirimi gösterir.
 */
class MirrorService : Service() {

    companion object {
        const val ACTION_START = "com.aracayansit.START"
        const val ACTION_STOP = "com.aracayansit.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL_ID = "mirror"
        private const val NOTIFICATION_ID = 1

        fun startIntent(context: Context, resultCode: Int, data: Intent) =
            Intent(context, MirrorService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_RESULT_DATA, data)

        fun stopIntent(context: Context) =
            Intent(context, MirrorService::class.java).setAction(ACTION_STOP)
    }

    private var started = false

    private val stateListener: () -> Unit = {
        if (started && !MirrorManager.isProjecting) {
            stopForegroundCompat()
            stopSelf()
        } else if (started) {
            updateNotification()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        MirrorManager.addListener(stateListener)
    }

    override fun onDestroy() {
        MirrorManager.removeListener(stateListener)
        MirrorManager.stop()
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> handleStart(intent)
            ACTION_STOP -> {
                MirrorManager.stop()
                stopForegroundCompat()
                stopSelf()
            }
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun handleStart(intent: Intent) {
        // Android 14+: getMediaProjection'dan ÖNCE ön plan hizmeti başlamış olmalı.
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        )

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        val data = IntentCompat.getParcelableExtra(intent, EXTRA_RESULT_DATA, Intent::class.java)
        val manager = getSystemService(MediaProjectionManager::class.java)
        val projection = if (data != null) {
            try { manager.getMediaProjection(resultCode, data) } catch (_: Exception) { null }
        } else null

        if (projection == null) {
            stopForegroundCompat()
            stopSelf()
            return
        }
        started = true
        MirrorManager.start(projection)
    }

    private fun stopForegroundCompat() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(CHANNEL_ID, "Ekran yansıtma", NotificationManager.IMPORTANCE_LOW)
        nm.createNotificationChannel(channel)
    }

    private fun updateNotification() {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, stopIntent(this), PendingIntent.FLAG_IMMUTABLE
        )
        val text = if (MirrorManager.isCarConnected) "Araç ekranına yansıtılıyor"
        else "Hazır — Android Auto'da Araca Yansıt'ı açın"

        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_slideshow)
            .setContentTitle("Araca Yansıt")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openApp)
            .addAction(
                Notification.Action.Builder(null, "Durdur", stop).build()
            )
            .build()
    }
}
