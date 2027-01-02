package dev.koma.camera

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

internal const val OPEN_FINDER = "dev.koma.camera.action.OPEN_FINDER"

internal fun finderIntent(context: Context, locked: Boolean = false) =
    Intent(context, if (locked) LockedCameraActivity::class.java else MainActivity::class.java)
    .setAction(OPEN_FINDER)
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

/** A one-shot camera shortcut. System UI can bind without opening a camera session. */
class CameraTileService : TileService() {
    override fun onStartListening() {
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            contentDescription = "KOMAで撮影"
            updateTile()
        }
    }

    override fun onClick() {
        // Only the isolated capture activity can appear over the keyguard.
        val intent = finderIntent(this, locked = isLocked)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            openLegacy(intent)
        }
    }

    // Android 12 and 13 have only the Intent overload. Lint flags it even behind the API guard.
    @SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun openLegacy(intent: Intent) = startActivityAndCollapse(intent)
}
