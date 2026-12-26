package xyz.serenitty.big.platform

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** The Quick Settings tile that opens the editor, after the phone is unlocked. */
class SignTileService : TileService() {
    override fun onStartListening() {
        // It has nothing to switch, so it never looks turned on.
        qsTile?.apply { state = Tile.STATE_INACTIVE }?.updateTile()
    }

    override fun onClick() {
        if (isLocked) unlockAndRun { openEditor() } else openEditor()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated") // The PendingIntent overload starts at API 34.
    private fun openEditor() {
        val open = editorIntent(this, ACTION_OPEN_APP)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(open)
        }
    }
}
