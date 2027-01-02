package dev.koma.camera

import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.compose.setContent
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private fun photo(id: Int, raw: Boolean = true): Shot {
    val dir = File("$id-test")
    val record = SaveRecord(Recipe(Look.CAMERA, Ratio.FILM, keepRaw = raw), null, null)
    return Shot(dir, record, if (raw) File(dir, "capture.dng") else null)
}

class GalleryTest {
    @Test fun rawFilterPreservesGridOrderAndTracksShotAcrossReloads() {
        val shots = listOf(photo(4), photo(3, false), photo(2), photo(1))
        val current = shots[2].id
        val all = GalleryPhotos(shots, rawOnly = false)
        assertEquals(shots, all.items)
        assertEquals(2, all.pageOf(current))
        val filtered = GalleryPhotos(shots, rawOnly = true)
        assertEquals(listOf(shots[0], shots[2], shots[3]), filtered.items)
        assertEquals(1, filtered.pageOf(current))
        assertNull(filtered.pageOf(shots[1].id))
        assertEquals(2, GalleryPhotos(listOf(photo(5)) + shots, true).pageOf(current))
        val deleted = shots.map { if (it.id == current) it.copy(raw = null) else it }
        assertNull(GalleryPhotos(deleted, true).pageOf(current))
        assertEquals(2, GalleryPhotos(deleted, false).pageOf(current))
        assertNull(GalleryPhotos(emptyList(), false).pageOf(current))
    }
}

// Use a separate Android runtime from the finder render test. Robolectric resets
// the Choreographer between activities but Compose can retain the previous frame clock.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ja-rJP-w360dp-h760dp-port-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GallerySwipeTest {
    @Test fun swipesFromOpenedPhotoInBothDirectionsEvenWhenJpegIsMissing() {
        val photos = GalleryPhotos(listOf(photo(4), photo(3, false), photo(2), photo(1)), rawOnly = true)
        val main = shadowOf(Looper.getMainLooper())
        Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_MAIN)).setup().use { controller ->
            val activity = controller.get()
            main.idleFor(500, TimeUnit.MILLISECONDS)
            var current: Shot? = null
            activity.setContent {
                GalleryDetail(photos.items, checkNotNull(photos.pageOf("2-test")), 0,
                    onPage = { current = it }, onBack = {}, onEdit = {}, onShare = {}, onExport = {}, onDelete = {})
            }
            main.idleFor(700, TimeUnit.MILLISECONDS)
            assertEquals("2-test", current?.id)
            val view = activity.window.decorView
            fun swipe(from: Float, to: Float) {
                val start = SystemClock.uptimeMillis()
                for (step in 0..12) {
                    val action = when (step) {
                        0 -> MotionEvent.ACTION_DOWN
                        12 -> MotionEvent.ACTION_UP
                        else -> MotionEvent.ACTION_MOVE
                    }
                    val x = (from + (to - from) * step / 12f) * view.width
                    val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x, view.height * .4f, 0)
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    activity.dispatchTouchEvent(event)
                    event.recycle()
                    main.idleFor(16, TimeUnit.MILLISECONDS)
                }
                main.idleFor(1, TimeUnit.SECONDS)
            }
            swipe(.85f, .15f)
            assertEquals("1-test", current?.id)
            swipe(.85f, .15f)
            assertEquals("1-test", current?.id)
            swipe(.15f, .85f)
            assertEquals("2-test", current?.id)
            swipe(.15f, .85f)
            assertEquals("4-test", current?.id)
        }
    }
}
