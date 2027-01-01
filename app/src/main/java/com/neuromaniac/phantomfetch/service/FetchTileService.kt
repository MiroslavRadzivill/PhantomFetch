package com.neuromaniac.phantomfetch.service

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.neuromaniac.phantomfetch.PhantomFetchApp
import com.neuromaniac.phantomfetch.R
import com.neuromaniac.phantomfetch.ui.MainActivity

/**
 * Quick Settings tile: shows live intercept status (active / paused 10m).
 * Tap opens MainActivity in clipboard-paste mode; long-press toggles 10-minute pause.
 */
class FetchTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        render()
    }

    override fun onClick() {
        super.onClick()
        val app = applicationContext as? PhantomFetchApp
        if (app != null && app.prefs.current().isInterceptPaused()) {
            app.prefs.resumeInterceptNow()
            render()
            return
        }
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(MainActivity.EXTRA_OPEN_PASTE, true)
        }
        startActivityAndCollapse(intent)
    }

    private fun render() {
        val tile = qsTile ?: return
        val app = applicationContext as? PhantomFetchApp ?: return
        val cfg = app.prefs.current()
        when {
            !cfg.interceptEnabled -> {
                tile.state = Tile.STATE_INACTIVE
                tile.label = getString(R.string.qs_tile_label)
                tile.subtitle = getString(R.string.tile_off)
            }
            cfg.isInterceptPaused() -> {
                val mins = ((cfg.pauseInterceptUntilMs - System.currentTimeMillis()) / 60000L).coerceAtLeast(1L)
                tile.state = Tile.STATE_INACTIVE
                tile.label = getString(R.string.qs_tile_label)
                tile.subtitle = getString(R.string.tile_pause_fmt, mins)
            }
            else -> {
                tile.state = Tile.STATE_ACTIVE
                tile.label = getString(R.string.qs_tile_label)
                tile.subtitle = getString(R.string.tile_on)
            }
        }
        tile.updateTile()
    }

    companion object {
        fun requestRefresh(context: Context) {
            runCatching {
                requestListeningState(context, ComponentName(context, FetchTileService::class.java))
            }
        }
    }
}
