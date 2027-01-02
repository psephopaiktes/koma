package dev.koma.camera

import android.Manifest
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import android.service.quicksettings.TileService
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow

// Capture both platform launch APIs without starting a real system keyguard.
@Implements(TileService::class)
class TileHost {
    var locked = false
    var challenge: Runnable? = null
    var direct: Intent? = null
    var pending: PendingIntent? = null

    @Implementation fun isLocked() = locked
    @Implementation fun unlockAndRun(action: Runnable) { challenge = action }
    @Implementation fun startActivityAndCollapse(intent: Intent) { direct = intent }
    @Implementation(minSdk = 34) fun startActivityAndCollapse(intent: PendingIntent) { pending = intent }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33, 34], shadows = [TileHost::class])
class CameraTileTest {
    @Suppress("DEPRECATION")
    @Test fun tileOnlyTargetsTheIsolatedCameraWhileLocked() {
        val service = Robolectric.buildService(CameraTileService::class.java).create().get()
        val info = checkNotNull(service.packageManager.resolveService(
            Intent(TileService.ACTION_QS_TILE).setPackage(service.packageName), 0
        )).serviceInfo
        assertEquals(CameraTileService::class.java.name, info.name)
        assertTrue(info.exported)
        assertEquals(Manifest.permission.BIND_QUICK_SETTINGS_TILE, info.permission)
        assertNotEquals(0, info.icon)
        val host = Shadow.extract<TileHost>(service)
        val normal = ComponentName(service, MainActivity::class.java)
        val isolated = ComponentName(service, LockedCameraActivity::class.java)
        val activity = service.packageManager.getActivityInfo(isolated, 0)
        assertFalse(activity.exported)
        assertTrue(activity.flags and ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS != 0)
        assertTrue(activity.flags and ActivityInfo.FLAG_NO_HISTORY != 0)
        assertNotEquals(service.packageManager.getActivityInfo(normal, 0).taskAffinity, activity.taskAffinity)
        fun checkLaunch(locked: Boolean) {
            host.locked = locked
            host.direct = null
            host.pending = null
            service.onClick()
            assertNull(host.challenge)
            val intent = if (Build.VERSION.SDK_INT >= 34) {
                assertNull(host.direct)
                val pending = checkNotNull(host.pending)
                assertTrue(pending.isImmutable)
                assertTrue(shadowOf(pending).isActivity)
                shadowOf(pending).savedIntent
            } else {
                assertNull(host.pending)
                checkNotNull(host.direct)
            }
            assertEquals(OPEN_FINDER, intent.action)
            assertEquals(if (locked) isolated else normal, intent.component)
            assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP, intent.flags)
        }
        checkLaunch(locked = false)
        checkLaunch(locked = true)
        checkLaunch(locked = false)
    }
}
