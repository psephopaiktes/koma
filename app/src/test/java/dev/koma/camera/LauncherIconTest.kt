package dev.koma.camera

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 34])
class LauncherIconTest {
    @Suppress("DEPRECATION")
    @Test fun onlyLauncherAliasesChangeAndTheDefaultCanBeRestored() {
        val context = RuntimeEnvironment.getApplication()
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName)
        fun checkIcon(selection: LauncherIcon) {
            assertEquals(selection, currentLauncher(context))
            val info = pm.queryIntentActivities(intent, 0).single().activityInfo
            assertEquals(selection.component(context).className, info.name)
            assertEquals(MainActivity::class.java.name, info.targetActivity)
            assertTrue(info.exported)
            assertEquals(if (selection == LauncherIcon.DEFAULT) R.mipmap.ic_launcher else R.mipmap.ic_launcher_white, info.icon)
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                pm.getComponentEnabledSetting(ComponentName(context, MainActivity::class.java)))
        }
        checkIcon(LauncherIcon.DEFAULT)
        for (selection in listOf(LauncherIcon.WHITE, LauncherIcon.DEFAULT)) {
            changeLauncher(context, selection)
            checkIcon(selection)
        }
    }
}
