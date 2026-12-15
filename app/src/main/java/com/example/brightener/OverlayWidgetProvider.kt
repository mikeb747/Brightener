package com.example.brightener

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt

class OverlayWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        for (appWidgetId in appWidgetIds) {
            appWidgetManager.updateAppWidget(appWidgetId, buildRemoteViews(context))
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action != ACTION_SET_PRESET) return

        val percent = intent.getIntExtra(EXTRA_PRESET_PERCENT, -1)
        if (percent == 0) {
            val stopIntent = Intent(context, OverlayService::class.java).apply {
                action = OverlayService.ACTION_STOP
            }
            if (OverlayService.isRunning) {
                context.startService(stopIntent)
            } else {
                context.stopService(stopIntent)
            }
            updateAllWidgets(context, activeOverride = false, opacityOverride = OverlayService.loadSavedOpacity(context))
            return
        }

        if (percent in PRESET_PERCENTS) {
            val opacity = (percent / 100f).coerceIn(0f, OverlayService.MAX_OPACITY)
            OverlayService.saveOpacity(context, opacity)

            if (!Settings.canDrawOverlays(context)) {
                val permIntent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(permIntent)
                updateAllWidgets(context, activeOverride = false, opacityOverride = opacity)
                return
            }

            val startIntent = Intent(context, OverlayService::class.java).apply {
                action = OverlayService.ACTION_START
                putExtra(OverlayService.EXTRA_OPACITY, opacity)
            }
            ContextCompat.startForegroundService(context, startIntent)
            updateAllWidgets(context, activeOverride = true, opacityOverride = opacity)
        }
    }

    companion object {
        private const val ACTION_SET_PRESET = "com.example.brightener.action.WIDGET_SET_PRESET"
        private const val EXTRA_PRESET_PERCENT = "com.example.brightener.extra.PRESET_PERCENT"
        private val PRESET_PERCENTS = intArrayOf(5, 10, 12, 15)

        private const val COLOR_ACTIVE_TEXT = 0xFF111111.toInt()
        private const val COLOR_INACTIVE_TEXT = 0xFFFFFFFF.toInt()

        fun updateAllWidgets(
            context: Context,
            activeOverride: Boolean? = null,
            opacityOverride: Float? = null
        ) {
            val appWidgetManager = AppWidgetManager.getInstance(context) ?: return
            val component = ComponentName(context, OverlayWidgetProvider::class.java)
            val ids = appWidgetManager.getAppWidgetIds(component)
            if (ids.isEmpty()) return

            val views = buildRemoteViews(context, activeOverride, opacityOverride)
            for (id in ids) {
                appWidgetManager.updateAppWidget(id, views)
            }
        }

        private fun buildRemoteViews(
            context: Context,
            activeOverride: Boolean? = null,
            opacityOverride: Float? = null
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_black_lift)
            val isActive = activeOverride ?: OverlayService.isRunning
            val activePercent = if (isActive) {
                ((opacityOverride ?: OverlayService.loadSavedOpacity(context)) * 100f).roundToInt()
            } else {
                0
            }

            bindPresetButton(context, views, R.id.btn_preset_5, 5, isActive && activePercent == 5)
            bindPresetButton(context, views, R.id.btn_preset_10, 10, isActive && activePercent == 10)
            bindPresetButton(context, views, R.id.btn_preset_12, 12, isActive && activePercent == 12)
            bindPresetButton(context, views, R.id.btn_preset_15, 15, isActive && activePercent == 15)
            bindPresetButton(context, views, R.id.btn_preset_off, 0, !isActive)

            return views
        }

        private fun bindPresetButton(
            context: Context,
            views: RemoteViews,
            viewId: Int,
            percent: Int,
            selected: Boolean
        ) {
            val bgRes = if (selected) R.drawable.widget_btn_active else R.drawable.widget_btn_inactive
            val textColor = if (selected) COLOR_ACTIVE_TEXT else COLOR_INACTIVE_TEXT
            views.setInt(viewId, "setBackgroundResource", bgRes)
            views.setTextColor(viewId, textColor)

            val clickIntent = Intent(context, OverlayWidgetProvider::class.java).apply {
                action = ACTION_SET_PRESET
                putExtra(EXTRA_PRESET_PERCENT, percent)
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                200 + percent,
                clickIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(viewId, pendingIntent)
        }
    }
}
