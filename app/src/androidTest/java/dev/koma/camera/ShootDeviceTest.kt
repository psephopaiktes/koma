package dev.koma.camera

import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
import kotlin.math.abs
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Do not open a real camera in automated tests. Use an empty emulator only. */
class ShootDeviceTest {
    @Suppress("DEPRECATION")
    @Test fun secureCameraActionStartsAnIsolatedLiveFinder() {
        assumeTrue(Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish")
        val test = InstrumentationRegistry.getInstrumentation()
        val context = test.targetContext
        test.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)
        val intent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE)
            .setPackage(context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val info = context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .single().activityInfo
        assertTrue(info.exported)
        assertEquals(LockedCameraActivity::class.java.name, info.targetActivity)
        assertTrue(info.flags and ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS != 0)
        assertTrue(info.flags and ActivityInfo.FLAG_NO_HISTORY != 0)
        ActivityScenario.launch<LockedCameraActivity>(intent).use { scenario ->
            val end = SystemClock.elapsedRealtime() + 45000
            do {
                var ready = false
                scenario.onActivity { a ->
                    assertTrue(a.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
                    assertTrue(a.model.captureOnly)
                    assertFalse(a.model.gallery)
                    assertTrue(a.model.incoming.isEmpty())
                    ready = a.shutter != null && !a.model.busy
                }
                if (ready) {
                    Log.i("KOMA", "Secure camera action opened capture-only preview")
                    return
                }
                Thread.sleep(200)
            } while (SystemClock.elapsedRealtime() < end)
            fail("Secure camera preview not ready")
        }
    }

    @Test fun volumeKeyCanShootAgainBeforeTheFirstRenderFinishes() {
        assumeTrue(Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish")
        val test = InstrumentationRegistry.getInstrumentation()
        val context = test.targetContext
        assumeTrue(Library.shots(context).none() && Library.pending(context) == 0)
        test.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)
        val intent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
            .setPackage(context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            fun waitUntil(description: String, condition: (MainActivity, ShootModel) -> Boolean) {
                val end = SystemClock.elapsedRealtime() + 45000
                var ready = false
                do {
                    scenario.onActivity { a ->
                        val model = ViewModelProvider(a)[ShootModel::class.java]
                        assertNull(model.error)
                        ready = condition(a, model)
                    }
                    if (ready) return
                    Thread.sleep(200)
                } while (SystemClock.elapsedRealtime() < end)
                fail(description)
            }
            val mainLens = CameraLens.enumerate(context.getSystemService(CameraManager::class.java))
                .minByOrNull { abs(it.lens.mm - 23) }
            val offersRaw = mainLens?.raw != null
            Log.i("KOMA", "Emulated camera RAW size=${mainLens?.raw}")
            val desired = listOf(false, offersRaw)
            try {
                // Hold processing until two real camera transactions have completed.
                // A shared monitor in prepare(), or a shutter gated on publication,
                // would prevent the second transaction from ever reaching the queue.
                Library.withRenderer {
                    for ((index, retain) in desired.withIndex()) {
                        waitUntil("no live preview") { a, model -> a.shutter != null && !model.busy }
                        scenario.onActivity { a ->
                            val model = ViewModelProvider(a)[ShootModel::class.java]
                            if (retain) model.keepRaw = true else assertFalse(model.keepRaw)
                            val key = KeyEvent.KEYCODE_VOLUME_UP
                            assertTrue(a.onKeyDown(key, KeyEvent(KeyEvent.ACTION_DOWN, key)))
                            assertTrue(a.onKeyUp(key, KeyEvent(KeyEvent.ACTION_UP, key)))
                            assertTrue(model.busy)
                        }
                        waitUntil("camera did not unblock before rendering") { _, model ->
                            if (!model.busy) {
                                assertEquals(model.notice.orEmpty(), index + 1, model.developing)
                                assertEquals(retain, model.keepRaw)
                            }
                            !model.busy
                        }
                        assertEquals(0, Library.pending(context))
                        assertTrue(Library.shots(context).none())
                    }
                    Log.i("KOMA", "Two captures queued before first development")
                    scenario.onActivity { a ->
                        val model = ViewModelProvider(a)[ShootModel::class.java]
                        model.keepRaw = false
                        model.gallery = true
                    }
                }
                waitUntil("background development timed out") { _, model ->
                    model.gallery && !model.busy && model.developing == 0
                }
                val shots = Library.shots(context).sortedBy { it.time }.toList()
                assertEquals(2, shots.size)
                assertNotEquals(shots[0].uri, shots[1].uri)
                for ((index, shot) in shots.withIndex()) {
                    val retain = desired[index]
                    Log.i("KOMA", "Emulated capture retain=$retain usedRaw=${shot.record.usedRaw} warning=${shot.record.warning}")
                    assertTrue(Library.visible(context, shot))
                    assertEquals(offersRaw, shot.record.usedRaw)
                    assertNull(shot.record.warning)
                    assertEquals(retain, shot.record.recipe.keepRaw)
                    if (retain) Render.checkDng(checkNotNull(shot.raw))
                    else {
                        assertNull(shot.raw)
                        assertNull(shot.record.dng)
                        assertEquals(listOf(SaveRecord.RECORD), shot.dir.list()?.toList())
                    }
                }
                assertEquals(0, Library.pending(context))
            } finally {
                for (shot in Library.shots(context)) {
                    if (shot.record.phase == SavePhase.DONE) {
                        context.contentResolver.delete(checkNotNull(shot.uri), null, null)
                        shot.dir.deleteRecursively()
                    }
                }
            }
        }
    }
}
