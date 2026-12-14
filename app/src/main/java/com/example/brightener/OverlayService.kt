package com.example.brightener

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import java.util.Locale

class OverlayService : Service() {
    private var windowManager: WindowManager? = null
    private var overlayView: View? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WindowManager::class.java)
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                removeOverlayView()
                isRunning = false
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_SET_OPACITY -> {
                val opacity = intent.getFloatExtra(EXTRA_OPACITY, currentOpacity).coerceIn(0f, MAX_OPACITY)
                currentOpacity = opacity
                overlayView?.alpha = opacity
                if (isRunning) {
                    updateNotification(opacity)
                }
                return START_STICKY
            }

            ACTION_START, null -> {
                val opacity = intent?.getFloatExtra(EXTRA_OPACITY, currentOpacity)
                    ?.coerceIn(0f, MAX_OPACITY) ?: currentOpacity
                currentOpacity = opacity

                if (!Settings.canDrawOverlays(this)) {
                    isRunning = false
                    stopSelf()
                    return START_NOT_STICKY
                }

                startInForeground(opacity)
                ensureOverlayView(opacity)
                isRunning = true
                return START_STICKY
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        removeOverlayView()
        isRunning = false
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Black-lift overlay",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps the screen black-lift overlay active"
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(opacity: Float): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, OverlayService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pct = (opacity * 100f).toInt()
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("Black-lift overlay active")
            .setContentText(String.format(Locale.US, "Opacity: %d%% (tap to adjust)", pct))
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openPendingIntent)
            .addAction(0, "Stop", stopPendingIntent)
            .build()
    }

    private fun startInForeground(opacity: Float) {
        val notification = buildNotification(opacity)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(opacity: Float) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification(opacity))
    }

    private fun ensureOverlayView(opacity: Float) {
        val existing = overlayView
        if (existing != null) {
            existing.alpha = opacity
            return
        }

        val view = View(this).apply {
            setBackgroundColor(Color.WHITE)
            alpha = opacity
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        windowManager?.addView(view, params)
        overlayView = view
    }

    private fun removeOverlayView() {
        val view = overlayView ?: return
        overlayView = null
        runCatching {
            windowManager?.removeViewImmediate(view)
        }
    }

    companion object {
        const val ACTION_START = "com.example.brightener.action.OVERLAY_START"
        const val ACTION_STOP = "com.example.brightener.action.OVERLAY_STOP"
        const val ACTION_SET_OPACITY = "com.example.brightener.action.OVERLAY_SET_OPACITY"
        const val EXTRA_OPACITY = "com.example.brightener.extra.OPACITY"

        const val DEFAULT_OPACITY = 0.15f
        const val MAX_OPACITY = 0.50f

        private const val CHANNEL_ID = "brightener_overlay_channel"
        private const val NOTIFICATION_ID = 1001

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var currentOpacity: Float = DEFAULT_OPACITY
            private set
    }
}
