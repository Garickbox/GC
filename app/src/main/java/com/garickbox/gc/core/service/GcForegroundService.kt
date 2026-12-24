package com.garickbox.gc.core.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.garickbox.gc.R
import com.garickbox.gc.core.inject.GcAccessibilityService
import com.garickbox.gc.ui.MainActivity

/**
 * Lightweight SPECIAL_USE foreground service keeping the gyro air-mouse session alive
 * with a persistent Stop notification. Zero camera permissions or FGS camera crashes.
 */
class GcForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            runCatching { GcAccessibilityService.instance?.stopControl() }
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelf()
            return START_NOT_STICKY
        }

        runCatching { ensureChannel() }
        val notif = buildNotification()
        val started = runCatching {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIF_ID, notif, type)
        }.onFailure { e ->
            Log.w(TAG, "startForeground failed: ${e.message}")
        }.isSuccess

        if (!started) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply { setShowBadge(false) }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, GcForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText("Громкость+ + − вместе: пауза · «Остановить» скрывает курсор")
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.notif_stop), stopIntent)
            .build()
    }

    companion object {
        private const val TAG = "GcFgs"
        private const val CHANNEL_ID = "gc_control_channel"
        private const val NOTIF_ID = 2042
        private const val ACTION_STOP = "com.garickbox.gc.action.STOP"

        fun startSafe(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, GcForegroundService::class.java),
                )
            }.onFailure { e ->
                Log.w(TAG, "startSafe ignored: ${e.message}")
            }
        }

        fun stopSafe(context: Context) {
            runCatching {
                context.stopService(Intent(context, GcForegroundService::class.java))
            }
        }
    }
}
