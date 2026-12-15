package com.example.brightener

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.service.quicksettings.TileService
import android.view.View
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import java.util.Locale

class OverlayService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var stopKeepAliveRunnable: Runnable? = null
    private var pendingNotificationUpdate: Runnable? = null
    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var overlayParams: WindowManager.LayoutParams? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WindowManager::class.java)
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                cancelKeepAliveTimer()
                cancelPendingNotificationUpdate()
                removeOverlayView()
                isRunning = false
                requestTileRefresh()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_KEEP_ALIVE_FOR_DUMP -> {
                val durationMs = intent.getLongExtra(EXTRA_KEEP_ALIVE_MS, 15_000L)
                if (!isRunning) {
                    startInForeground(buildDumpNotification())
                    cancelKeepAliveTimer()
                    val runnable = Runnable {
                        stopKeepAliveRunnable = null
                        if (!isRunning) {
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf()
                        }
                    }
                    stopKeepAliveRunnable = runnable
                    mainHandler.postDelayed(runnable, durationMs)
                }
                return START_NOT_STICKY
            }

            ACTION_STOP_KEEP_ALIVE -> {
                cancelKeepAliveTimer()
                if (!isRunning) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
                return START_NOT_STICKY
            }

            ACTION_SET_OPACITY -> {
                val opacity = intent.getFloatExtra(EXTRA_OPACITY, currentOpacity).coerceIn(0f, MAX_OPACITY)
                currentOpacity = opacity
                saveOpacity(this, opacity)
                applyOverlayOpacity(opacity)
                if (isRunning) {
                    scheduleNotificationUpdate(opacity)
                }
                return START_STICKY
            }

            ACTION_START, null -> {
                cancelKeepAliveTimer()
                val opacity = intent?.getFloatExtra(EXTRA_OPACITY, loadSavedOpacity(this))
                    ?.coerceIn(0f, MAX_OPACITY) ?: loadSavedOpacity(this)
                currentOpacity = opacity
                saveOpacity(this, opacity)

                if (!Settings.canDrawOverlays(this)) {
                    isRunning = false
                    requestTileRefresh()
                    stopSelf()
                    return START_NOT_STICKY
                }

                startInForeground(buildNotification(opacity))
                ensureOverlayView(opacity)
                isRunning = true
                requestTileRefresh()
                return START_STICKY
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        cancelKeepAliveTimer()
        cancelPendingNotificationUpdate()
        removeOverlayView()
        isRunning = false
        requestTileRefresh()
        super.onDestroy()
    }

    private fun requestTileRefresh() {
        runCatching {
            TileService.requestListeningState(
                this,
                ComponentName(this, OverlayTileService::class.java)
            )
        }
        runCatching {
            OverlayWidgetProvider.updateAllWidgets(this)
        }
    }

    private fun cancelKeepAliveTimer() {
        stopKeepAliveRunnable?.let { mainHandler.removeCallbacks(it) }
        stopKeepAliveRunnable = null
    }

    private fun cancelPendingNotificationUpdate() {
        pendingNotificationUpdate?.let { mainHandler.removeCallbacks(it) }
        pendingNotificationUpdate = null
    }

    private fun scheduleNotificationUpdate(opacity: Float) {
        cancelPendingNotificationUpdate()
        val task = Runnable {
            pendingNotificationUpdate = null
            if (isRunning) {
                updateNotification(opacity)
                requestTileRefresh()
            }
        }
        pendingNotificationUpdate = task
        mainHandler.postDelayed(task, 400L)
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
            .setSmallIcon(R.drawable.ic_tile_black_lift)
            .setContentTitle("Black-lift overlay active")
            .setContentText(String.format(Locale.US, "Opacity: %d%% (tap to adjust)", pct))
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openPendingIntent)
            .addAction(0, "Stop", stopPendingIntent)
            .build()
    }

    private fun buildDumpNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            2,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_black_lift)
            .setContentTitle("SurfaceFlinger dump armed")
            .setContentText("Switch to Prime Video and play — dumping in 10 s")
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openPendingIntent)
            .build()
    }

    private fun startInForeground(notification: Notification) {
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
            applyOverlayOpacity(opacity)
            return
        }

        // Static opaque white buffer + hardware plane alpha (params.alpha):
        // - RGB_565 halves DPU memory bandwidth vs RGBA_8888 (13.6 MB vs 27.3 MB at 3200x2136).
        // - params.alpha updates HWC plane alpha directly with zero view redraws / buffer swaps.
        // - REQUESTED_FRAME_RATE_CATEGORY_NO_PREFERENCE avoids fighting video refresh-rate matching.
        val view = View(this).apply {
            setBackgroundColor(Color.WHITE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                requestedFrameRate = View.REQUESTED_FRAME_RATE_CATEGORY_NO_PREFERENCE
            }
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.RGB_565
        ).apply {
            alpha = opacity
            windowAnimations = 0
            preferredRefreshRate = 0f
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        windowManager?.addView(view, params)
        overlayView = view
        overlayParams = params
    }

    private fun applyOverlayOpacity(opacity: Float) {
        val view = overlayView ?: return
        val params = overlayParams ?: return
        if (params.alpha != opacity) {
            params.alpha = opacity
            runCatching {
                windowManager?.updateViewLayout(view, params)
            }
        }
    }

    private fun removeOverlayView() {
        val view = overlayView ?: return
        overlayView = null
        overlayParams = null
        runCatching {
            windowManager?.removeViewImmediate(view)
        }
    }

    companion object {
        const val ACTION_START = "com.example.brightener.action.OVERLAY_START"
        const val ACTION_STOP = "com.example.brightener.action.OVERLAY_STOP"
        const val ACTION_SET_OPACITY = "com.example.brightener.action.OVERLAY_SET_OPACITY"
        const val ACTION_KEEP_ALIVE_FOR_DUMP = "com.example.brightener.action.KEEP_ALIVE_FOR_DUMP"
        const val ACTION_STOP_KEEP_ALIVE = "com.example.brightener.action.STOP_KEEP_ALIVE"
        const val EXTRA_OPACITY = "com.example.brightener.extra.OPACITY"
        const val EXTRA_KEEP_ALIVE_MS = "com.example.brightener.extra.KEEP_ALIVE_MS"

        const val DEFAULT_OPACITY = 0.10f
        const val MAX_OPACITY = 0.50f

        private const val CHANNEL_ID = "brightener_overlay_channel"
        private const val NOTIFICATION_ID = 1001
        private const val PREFS_NAME = "brightener_prefs"
        private const val KEY_OVERLAY_OPACITY = "overlay_opacity"

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var currentOpacity: Float = DEFAULT_OPACITY
            private set

        fun loadSavedOpacity(context: Context): Float {
            val saved = context.getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .getFloat(KEY_OVERLAY_OPACITY, DEFAULT_OPACITY)
                .coerceIn(0f, MAX_OPACITY)
            currentOpacity = saved
            return saved
        }

        fun saveOpacity(context: Context, opacity: Float) {
            val clamped = opacity.coerceIn(0f, MAX_OPACITY)
            currentOpacity = clamped
            context.getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putFloat(KEY_OVERLAY_OPACITY, clamped)
                .apply()
        }
    }
}
