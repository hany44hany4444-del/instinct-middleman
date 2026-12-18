package com.instinct.middleman.overlay

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.instinct.middleman.R

/**
 * The quick-settings tile. Tapping it opens the same panel the floating circle
 * opens, so the assistant is two taps away from any screen.
 */
class AssistTileService : TileService() {

    override fun onStartListening() {
        val tile = qsTile ?: return
        tile.label = getString(R.string.tile_label)
        tile.state = Tile.STATE_INACTIVE
        tile.updateTile()
    }

    override fun onClick() {
        OverlayService.start(this, showPanel = true)
        val tile = qsTile
        if (tile != null) {
            tile.state = Tile.STATE_ACTIVE
            tile.updateTile()
        }
    }
}
