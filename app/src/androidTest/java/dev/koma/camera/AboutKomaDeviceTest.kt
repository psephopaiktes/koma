package dev.koma.camera

import android.Manifest
import android.content.pm.PackageManager
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class AboutKomaDeviceTest {
    @Suppress("DEPRECATION")
    @Test fun installedPackageMatchesVersionAndOfflinePolicy() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        assertFalse(info.versionName.isNullOrBlank())
        assertEquals(info.versionName, installedVersion(context))
        // Check the merged APK, including any permissions introduced by dependencies.
        val permissions = info.requestedPermissions.orEmpty()
        assertTrue(Manifest.permission.CAMERA in permissions)
        assertFalse(Manifest.permission.INTERNET in permissions)
        assertFalse(Manifest.permission.ACCESS_FINE_LOCATION in permissions)
        assertFalse(Manifest.permission.ACCESS_COARSE_LOCATION in permissions)
    }
}
