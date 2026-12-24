package com.garickbox.gc.core.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
 * Keeps the user-visible control session alive with a persistent notification and Stop action.
 *
 * Crash-safe for Android 12-15:
 * Always satisfies startForeground() within 5s — if CAMERA type is blocked by background
 * restrictions on Android 14+, gracefully falls back to SPECIAL_USE instead of throwing
 * ForegroundServiceDidNotStartInTimeException (which would kill AccessibilityService too).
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

        val wantsCamera = intent?.getBooleanExtra(EXTRA_USE_CAMERA, false) == true
        val hasCameraPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED

        val started = startForegroundSafe(notif, wantsCamera && hasCameraPerm)
        if (!started) {
            Log.w(TAG, "Unable to promote foreground service; continuing without crashing process")
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun startForegroundSafe(notif: Notification, withCamera: Boolean): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (withCamera) {
                val ok = runCatching {
                    ServiceCompat.startForeground(
                        this,
                        NOTIF_ID,
                        notif,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA,
                    )
                }.onFailure { e ->
                    Log.w(TAG, "CAMERA FGS type denied, falling back to SPECIAL_USE: ${e.message}")
                }.isSuccess
                if (ok) return true
            }
            return runCatching {
                ServiceCompat.startForeground(
                    this,
                    NOTIF_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            }.onFailure { e ->
                Log.w(TAG, "SPECIAL_USE FGS failed: ${e.message}")
            }.isSuccess
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val type = if (withCamera) ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA else 0
            return runCatching {
                ServiceCompat.startForeground(this, NOTIF_ID, notif, type)
            }.onFailure { e ->
                Log.w(TAG, "FGS API 30+ failed: ${e.message}")
            }.isSuccess
        }

        return runCatching {
            ServiceCompat.startForeground(this, NOTIF_ID, notif, 0)
        }.isSuccess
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
            .setContentText("Нажми «Остановить», чтобы скрыть курсор")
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
        private const val EXTRA_USE_CAMERA = "use_camera"

        fun startIntent(context: Context, useCamera: Boolean): Intent =
            Intent(context, GcForegroundService::class.java).apply {
                putExtra(EXTRA_USE_CAMERA, useCamera)
            }

        fun startSafe(context: Context, useCamera: Boolean) {
            runCatching {
                ContextCompat.startForegroundService(context, startIntent(context, useCamera))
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
