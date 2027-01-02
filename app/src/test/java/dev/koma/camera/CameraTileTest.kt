package dev.koma.camera

import android.Manifest
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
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

// Hold the unlock callback until the test simulates success or cancellation.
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
    @Test fun systemTileTargetsTheFinderAndWaitsForUnlock() {
        val service = Robolectric.buildService(CameraTileService::class.java).create().get()
        val info = checkNotNull(service.packageManager.resolveService(
            Intent(TileService.ACTION_QS_TILE).setPackage(service.packageName), 0
        )).serviceInfo
        assertEquals(CameraTileService::class.java.name, info.name)
        assertTrue(info.exported)
        assertEquals(Manifest.permission.BIND_QUICK_SETTINGS_TILE, info.permission)
        assertNotEquals(0, info.icon)
        val host = Shadow.extract<TileHost>(service)
        fun checkLaunch() {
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
            assertEquals(ComponentName(service, MainActivity::class.java), intent.component)
            assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP, intent.flags)
        }
        host.locked = true
        service.onClick()
        assertNotNull(host.challenge)
        host.challenge = null // cancelled
        assertNull(host.pending)
        assertNull(host.direct)
        service.onClick()
        assertNull(host.pending)
        assertNull(host.direct)
        host.locked = false
        checkNotNull(host.challenge).run()
        checkLaunch()
        host.challenge = null
        host.pending = null
        host.direct = null
        service.onClick()
        assertNull(host.challenge)
        checkLaunch()
    }
}
