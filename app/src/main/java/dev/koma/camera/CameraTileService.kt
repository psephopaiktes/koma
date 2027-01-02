package dev.koma.camera

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

// Use distinct actions, not extras. PendingIntent identity includes the action but ignores extras.
private const val OPEN_CAMERA = "dev.koma.camera.action.OPEN_CAMERA"
private const val OPEN_SNAP = "dev.koma.camera.action.OPEN_SNAP"

internal fun tileLook(action: String?): Look? = when (action) {
    OPEN_CAMERA -> Look.CAMERA
    OPEN_SNAP -> Look.SNAP
    else -> null
}

internal fun finderIntent(context: Context, look: Look, locked: Boolean = false) =
    Intent(context, if (locked) LockedCameraActivity::class.java else MainActivity::class.java)
        .setAction(if (look == Look.SNAP) OPEN_SNAP else OPEN_CAMERA)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

// Preserve the component already pinned to the control center on earlier installations.
class CameraTileService : FinderTile(Look.CAMERA, R.string.tile_camera)
class SnapTileService : FinderTile(Look.SNAP, R.string.tile_snap)

abstract class FinderTile(private val look: Look, private val title: Int) : TileService() {
    override fun onStartListening() {
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            label = getString(title)
            contentDescription = label
            updateTile()
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    override fun onClick() {
        val intent = finderIntent(this, look, locked = isLocked)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            startActivityAndCollapse(intent)
        }
    }
}
