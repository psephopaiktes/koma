package dev.koma.camera

import android.content.Intent
import android.content.pm.PackageManager
import android.provider.MediaStore
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CameraLaunchTest {
    @After fun clearProbe() = CameraLaunchProbe.clear()

    @Suppress("DEPRECATION")
    @Test fun separateHandlersForOpeningACameraAndNoResultContracts() {
        val context = RuntimeEnvironment.getApplication()
        fun handlers(action: String) = context.packageManager.queryIntentActivities(
            Intent(action).setPackage(context.packageName), PackageManager.MATCH_DEFAULT_ONLY
        ).map { it.activityInfo }
        val regular = handlers(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).single()
        val secure = handlers(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE).single()
        assertEquals(MainActivity::class.java.name, regular.name)
        assertTrue(regular.exported && secure.exported)
        assertEquals(LockedCameraActivity::class.java.name, secure.targetActivity)
        assertNotEquals(regular.taskAffinity, secure.taskAffinity)
        assertTrue(handlers(MediaStore.ACTION_IMAGE_CAPTURE).isEmpty())
        assertTrue(handlers(MediaStore.ACTION_IMAGE_CAPTURE_SECURE).isEmpty())
    }

    @Test fun optionalOriginHintNeverSubstitutesForTheActualAction() {
        val normal = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
        CameraLaunchProbe.record(normal, false)
        CameraLaunchProbe.record(Intent(OPEN_FINDER), true)
        CameraLaunchProbe.record(Intent(Intent.ACTION_MAIN), true)
        assertNull(CameraLaunchProbe.latest)
        CameraLaunchProbe.record(normal, true)
        val latest = checkNotNull(CameraLaunchProbe.latest)
        assertTrue(latest.endsWith("通常 · 起動元不明"))
        val secure = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE)
            .putExtra("com.android.systemui.camera_launch_source", 99)
        CameraLaunchProbe.record(Intent(secure).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY), true)
        assertEquals(latest, CameraLaunchProbe.latest)
        CameraLaunchProbe.record(secure, true)
        assertTrue(CameraLaunchProbe.latest.orEmpty().endsWith("撮影専用 · 起動元不明"))
    }
}
