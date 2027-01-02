package dev.koma.camera

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import kotlinx.coroutines.launch

internal const val OPEN_GALLERY = "dev.koma.camera.action.OPEN_GALLERY"

// Check both the visible lock screen and this user's credential state, also at
// the destination. An intent or an earlier dismissal is not proof of unlock.
internal fun canOpenGallery(context: Context): Boolean =
    context.getSystemService(KeyguardManager::class.java)?.let {
        !it.isKeyguardLocked && !it.isDeviceLocked
    } == true

/** Keep all photo access in the ordinary task, even after a successful unlock. */
internal class GalleryUnlock(private val activity: LockedCameraActivity) {
    private var pending = false

    fun request() {
        if (pending || activity.isFinishing || activity.lifecycle.currentState != Lifecycle.State.RESUMED) return
        val manager = activity.getSystemService(KeyguardManager::class.java) ?: return failed()
        if (canOpenGallery(activity)) return open()
        pending = true
        try {
            manager.requestDismissKeyguard(activity, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissCancelled() { pending = false }
                override fun onDismissError() = failed()
                override fun onDismissSucceeded() {
                    // The system prompt can pause the finder until after this callback.
                    activity.lifecycleScope.launch { activity.lifecycle.withResumed { open() } }
                }
            })
        } catch (_: SecurityException) {
            failed()
        }
    }

    private fun failed() {
        pending = false
        activity.model.notice = "ロックを解除してから、もう一度お試しください"
    }

    private fun open() {
        if (activity.isFinishing || activity.isDestroyed) return
        if (!canOpenGallery(activity)) return failed()
        activity.startActivity(Intent(activity, MainActivity::class.java).setAction(OPEN_GALLERY)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        activity.finish()
    }
}
