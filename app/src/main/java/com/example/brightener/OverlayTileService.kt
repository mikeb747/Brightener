package com.example.brightener

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat
import java.util.Locale

class OverlayTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        updateTile(OverlayService.isRunning, OverlayService.loadSavedOpacity(this))
    }

    override fun onClick() {
        super.onClick()
        if (OverlayService.isRunning) {
            val stopIntent = Intent(this, OverlayService::class.java).apply {
                action = OverlayService.ACTION_STOP
            }
            startService(stopIntent)
            updateTile(false, OverlayService.loadSavedOpacity(this))
            return
        }

        if (!Settings.canDrawOverlays(this)) {
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pendingIntent = PendingIntent.getActivity(
                    this,
                    10,
                    settingsIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                startActivityAndCollapse(pendingIntent)
            } else {
                startActivity(settingsIntent)
            }
            return
        }

        val opacity = OverlayService.loadSavedOpacity(this)
        val startIntent = Intent(this, OverlayService::class.java).apply {
            action = OverlayService.ACTION_START
            putExtra(OverlayService.EXTRA_OPACITY, opacity)
        }
        ContextCompat.startForegroundService(this, startIntent)
        updateTile(true, opacity)
    }

    private fun updateTile(active: Boolean, opacity: Float) {
        val tile = qsTile ?: return
        val pct = (opacity * 100f).toInt().coerceIn(0, 50)
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Black Lift"
        tile.subtitle = if (active) {
            String.format(Locale.US, "%d%%", pct)
        } else {
            String.format(Locale.US, "Off (%d%%)", pct)
        }
        tile.updateTile()
    }
}
