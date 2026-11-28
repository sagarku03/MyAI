package com.jarvisai.assistant.service

import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import androidx.annotation.RequiresApi
import com.example.MainActivity

/**
 * JarvisTileService — Android Quick Settings Tile.
 * Placed inside Android status bar swipe-down tile menu.
 * Enables 1-tap Agentra summon and Live Voice wake from Quick Settings.
 */
@RequiresApi(Build.VERSION_CODES.N)
class JarvisTileService : TileService() {

    companion object {
        private const val TAG = "JarvisTileService"
    }

    override fun onStartListening() {
        super.onStartListening()
        updateTileState()
    }

    override fun onClick() {
        super.onClick()
        Log.i(TAG, "Quick Settings Jarvis Tile Clicked.")

        LiveVoiceForegroundService.wakeSessionIfNeeded(this)
        val mainIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        startActivityAndCollapse(mainIntent)

        updateTileState()
    }

    private fun updateTileState() {
        val tile = qsTile ?: return
        val isSessionActive = LiveVoiceSessionBridge.isSessionActive.value
        val isWakeActive = LiveVoiceSessionBridge.isWakeWordListening.value

        if (isSessionActive) {
            tile.state = Tile.STATE_ACTIVE
            tile.label = "Agentra (Live)"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.subtitle = LiveVoiceSessionBridge.liveStatusLabel.value
            }
        } else if (isWakeActive) {
            tile.state = Tile.STATE_ACTIVE
            tile.label = "Agentra (Online)"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.subtitle = "Wake Word Active"
            }
        } else {
            tile.state = Tile.STATE_INACTIVE
            tile.label = "Agentra"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.subtitle = "Tap to Summon"
            }
        }

        tile.updateTile()
    }
}
