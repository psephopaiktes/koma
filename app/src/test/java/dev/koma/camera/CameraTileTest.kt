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
import org.robolectric.RuntimeEnvironment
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
    @Test fun pendingTileChoosesTheFirstLensBeforeThePreviewStarts() {
        val model = ShootModel(RuntimeEnvironment.getApplication(), captureOnly = true)
        val ui = FinderUi(model).apply { preferred = "tele" }
        model.openFinder(Look.CAMERA, cold = true)
        assertEquals("tele", ui.startingLens)
        model.openFinder(Look.SNAP, cold = false)
        assertNull(ui.startingLens)
        ui.switch(Look.SNAP, rememberChoice = false)
        assertEquals(Ratio.FILM, ui.ratio)
        model.openFinder(Look.CAMERA, cold = false)
        assertEquals("tele", ui.startingLens)
        ui.switch(Look.CAMERA, rememberChoice = false)
        assertEquals(Ratio.SENSOR, ui.ratio)
        assertEquals("tele", ui.preferred)
    }

    @Suppress("DEPRECATION")
    @Test fun tileOnlyTargetsTheIsolatedCameraWhileLocked() {
        val camera = Robolectric.buildService(CameraTileService::class.java).create().get()
        val snap = Robolectric.buildService(SnapTileService::class.java).create().get()
        val pm = camera.packageManager
        val services = pm.queryIntentServices(Intent(TileService.ACTION_QS_TILE).setPackage(camera.packageName), 0)
            .map { it.serviceInfo }
        assertEquals(2, services.size)
        assertEquals(setOf(CameraTileService::class.java.name, SnapTileService::class.java.name),
            services.map { it.name }.toSet())
        assertEquals(setOf("KOMA 一眼", "KOMA スナップ"), services.map { it.loadLabel(pm).toString() }.toSet())
        assertEquals(2, services.map { it.icon }.distinct().size)
        for (info in services) {
            assertTrue(info.exported)
            assertEquals(Manifest.permission.BIND_QUICK_SETTINGS_TILE, info.permission)
            assertNotEquals(0, info.icon)
        }
        val normal = ComponentName(camera, MainActivity::class.java)
        val isolated = ComponentName(camera, LockedCameraActivity::class.java)
        val activity = pm.getActivityInfo(isolated, 0)
        assertFalse(activity.exported)
        assertTrue(activity.flags and ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS != 0)
        assertTrue(activity.flags and ActivityInfo.FLAG_NO_HISTORY != 0)
        assertNotEquals(pm.getActivityInfo(normal, 0).taskAffinity, activity.taskAffinity)
        fun checkLaunch(service: TileService, look: Look, locked: Boolean) {
            val host = Shadow.extract<TileHost>(service)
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
            assertEquals(look, tileLook(intent.action))
            assertEquals(if (locked) isolated else normal, intent.component)
            assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP, intent.flags)
        }
        for (locked in listOf(false, true, false)) {
            checkLaunch(camera, Look.CAMERA, locked)
            checkLaunch(snap, Look.SNAP, locked)
        }
    }
}
