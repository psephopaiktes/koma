package dev.koma.camera

import android.Manifest
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import kotlin.math.abs
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Do not open a real camera in automated tests. Use an empty emulator only. */
class ShootDeviceTest {
    @Test fun volumeKeyPublishesOneEmulatedCameraImage() {
        assumeTrue(Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish")
        val test = InstrumentationRegistry.getInstrumentation()
        val context = test.targetContext
        assumeTrue(Library.shots(context).none() && Library.pending(context) == 0)
        test.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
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
            for (retain in if (offersRaw) listOf(false, true) else listOf(false)) {
                waitUntil("no live preview") { a, model -> a.shutter != null && !model.busy }
                var revision = -1
                scenario.onActivity { a ->
                    val model = ViewModelProvider(a)[ShootModel::class.java]
                    if (retain) model.keepRaw = true else assertFalse(model.keepRaw)
                    revision = model.revision
                    val key = KeyEvent.KEYCODE_VOLUME_UP
                    assertTrue(a.onKeyDown(key, KeyEvent(KeyEvent.ACTION_DOWN, key)))
                    assertTrue(a.onKeyUp(key, KeyEvent(KeyEvent.ACTION_UP, key)))
                    assertTrue(model.busy)
                }
                waitUntil("emulated capture timed out") { _, model ->
                    if (!model.busy) {
                        assertTrue(model.notice.orEmpty(), model.revision > revision)
                        assertEquals(retain, model.keepRaw)
                    }
                    !model.busy
                }
                val shot = Library.shots(context).single()
                try {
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
                    assertEquals(0, Library.pending(context))
                } finally {
                    if (shot.record.phase == SavePhase.DONE) {
                        context.contentResolver.delete(checkNotNull(shot.uri), null, null)
                        shot.dir.deleteRecursively()
                    }
                }
            }
        }
    }
}
