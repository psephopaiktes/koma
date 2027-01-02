package dev.koma.camera

import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class GalleryUnlockTest {
    @Test fun alreadyUnlockedCameraTransfersOnceWithoutAnotherPrompt() {
        Robolectric.buildActivity(LockedCameraActivity::class.java).setup().use { controller ->
            val camera = controller.get()
            val unlock = GalleryUnlock(camera)
            unlock.request()
            unlock.request()
            assertTrue(camera.isFinishing)
            assertFalse(camera.model.gallery)
            assertEquals(OPEN_GALLERY, shadowOf(camera.application).nextStartedActivity?.action)
            assertNull(shadowOf(camera.application).nextStartedActivity)
        }
    }

    @Test fun cancelStaysInFinderAndRetryOpensOnlyTheNormalTaskAfterResume() {
        Robolectric.buildActivity(LockedCameraActivity::class.java).setup().use { controller ->
            val camera = controller.get()
            val lock = shadowOf(checkNotNull(camera.getSystemService(KeyguardManager::class.java)))
            val app = shadowOf(camera.application)
            val unlock = GalleryUnlock(camera)
            lock.setKeyguardLocked(true)
            lock.setIsDeviceLocked(true)
            unlock.request()
            unlock.request()
            assertNull(camera.model.notice)
            assertNull(app.nextStartedActivity)
            lock.setKeyguardLocked(true) // Robolectric delivers onDismissCancelled.
            assertFalse(camera.isFinishing)
            assertNull(app.nextStartedActivity)

            unlock.request()
            controller.pause()
            lock.setIsDeviceLocked(false)
            lock.setKeyguardLocked(false)
            assertNull(app.nextStartedActivity)
            controller.resume()
            shadowOf(Looper.getMainLooper()).idle()
            val intent = checkNotNull(app.nextStartedActivity)
            assertEquals(OPEN_GALLERY, intent.action)
            assertEquals(ComponentName(camera, MainActivity::class.java), intent.component)
            assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
            assertTrue(intent.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
            assertNull(intent.data)
            assertNull(intent.extras)
            assertFalse(camera.model.gallery)
            assertTrue(camera.isFinishing)
            assertNull(app.nextStartedActivity)
        }
    }

    @Test fun lockedProfileOrStoppedTaskCannotOpenPhotosEvenWithASuccessCallback() {
        Robolectric.buildActivity(LockedCameraActivity::class.java).setup().use { controller ->
            val camera = controller.get()
            val lock = shadowOf(checkNotNull(camera.getSystemService(KeyguardManager::class.java)))
            val unlock = GalleryUnlock(camera)
            lock.setKeyguardLocked(true)
            lock.setIsDeviceLocked(true)
            unlock.request()
            lock.setKeyguardLocked(false)
            assertNotNull(camera.model.notice)
            assertFalse(camera.isFinishing)
            assertNull(shadowOf(camera.application).nextStartedActivity)
            lock.setKeyguardLocked(true)
            unlock.request()
            controller.pause().stop()
            lock.setIsDeviceLocked(false)
            lock.setKeyguardLocked(false)
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(shadowOf(camera.application).nextStartedActivity)
        }
    }

    @Test fun normalTaskChecksTheLockAgainWhenHandlingGalleryRequests() {
        val launch = Intent(OPEN_GALLERY)
        Robolectric.buildActivity(MainActivity::class.java, launch).setup().use { controller ->
            val activity = controller.get()
            val model = ViewModelProvider(activity)[ShootModel::class.java]
            assertTrue(model.gallery)
            model.gallery = false
            val lock = shadowOf(checkNotNull(activity.getSystemService(KeyguardManager::class.java)))
            lock.setKeyguardLocked(true)
            controller.newIntent(launch)
            assertFalse(model.gallery)
            lock.setIsDeviceLocked(true)
            lock.setKeyguardLocked(false)
            controller.newIntent(launch)
            assertFalse(model.gallery)
            lock.setIsDeviceLocked(false)
            controller.newIntent(launch)
            assertTrue(model.gallery)
        }
    }
}
