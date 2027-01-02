package dev.koma.camera

import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.dp
import androidx.core.view.drawToBitmap
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private fun photo(id: Int, raw: Boolean = true): Shot {
    val dir = File("$id-test")
    val record = SaveRecord(Recipe(Look.CAMERA, Ratio.FILM, keepRaw = raw), null, null)
    return Shot(dir, record, if (raw) File(dir, "capture.dng") else null)
}

private fun saved(id: Int, hasRaw: Boolean = true, hasJpeg: Boolean = true): Shot {
    val item = photo(id, hasRaw)
    return item.copy(record = item.record.copy(phase = SavePhase.DONE,
        uri = if (hasJpeg) "content://media/$id" else null))
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RawDeletionChoiceTest {
    @Test fun onlyConfirmedCheckboxValuesCarryOverAcrossSingleAndBatchDeletes() {
        val context = RuntimeEnvironment.getApplication()
        val pair = saved(1)
        val jpeg = saved(2, hasRaw = false)
        val raw = saved(3, hasJpeg = false)
        fun choice(request: Deletion) = RawDeletionChoice(context, request)
        fun single() = choice(Deletion(listOf(pair)))
        fun batch() = choice(Deletion(listOf(pair, jpeg, raw)))

        val first = single()
        assertTrue(first.available)
        assertFalse(first.checked)
        first.checked = true
        assertTrue(first.confirm())
        val cancelled = batch()
        assertTrue(cancelled.checked)
        cancelled.checked = false
        assertTrue(single().checked)

        for (request in listOf(Deletion(listOf(jpeg)), Deletion(listOf(raw)), Deletion(listOf(pair), rawOnly = true))) {
            val hidden = choice(request)
            assertFalse(hidden.available)
            assertFalse(hidden.checked)
            assertFalse(hidden.confirm())
            assertTrue(single().checked)
        }
        val next = batch()
        next.checked = false
        assertFalse(next.confirm())
        assertFalse(single().checked)
    }
}

class GalleryTest {
    @Test fun deleteMovesToTheNextSurvivorAndHandlesEndAndEmptyPages() {
        val (newest, middle, oldest) = listOf(saved(3), saved(2), saved(1))
        val before = GalleryPhotos(listOf(newest, middle, oldest), false)
        val after = GalleryPhotos(listOf(saved(4), newest, oldest), false)
        assertEquals(oldest.id, before.afterRemoval(middle.id, after))
        assertEquals(newest.id, before.afterRemoval(oldest.id, GalleryPhotos(listOf(newest), false)))
        assertNull(before.afterRemoval(middle.id, GalleryPhotos(emptyList(), false)))
        assertNull(before.afterRemoval(null, after))
    }

    @Test fun deletingJpegsDefaultsToKeepingEveryOriginalAndRawOnlyPages() {
        val pair = saved(3)
        val jpeg = saved(2, hasRaw = false)
        val raw = saved(1, hasJpeg = false)
        val all = listOf(pair, jpeg, raw)
        val before = GalleryPhotos(all, true)
        val after = GalleryPhotos(listOf(saved(3, hasJpeg = false), raw), true)
        assertEquals(listOf(pair, jpeg), GalleryPhotos(all, false).items)
        assertEquals(listOf(pair, raw), before.items)
        assertEquals(pair.id, before.afterRemoval(pair.id, after))
        val request = Deletion(all)
        assertEquals(2, request.jpegCount)
        assertEquals(listOf(DeleteTarget(pair, true, false), DeleteTarget(jpeg, true, false)),
            request.targets(includeRaw = false))
        assertEquals(listOf(DeleteTarget(pair, true, true), DeleteTarget(jpeg, true, false),
            DeleteTarget(raw, false, true)), request.targets(includeRaw = true))
        assertEquals(listOf(DeleteTarget(pair, false, true)),
            Deletion(listOf(pair), rawOnly = true).targets(includeRaw = false))
        assertTrue(Deletion(listOf(raw)).rawOnly)
    }

    @Test fun missingJpegsCannotLeaveEmptyTilesOrBecomeShareAndDeleteTargets() {
        val jpeg = saved(3, hasRaw = false)
        val pair = saved(2)
        val other = saved(1)
        assertNull(jpeg.forGallery(false))
        assertNull(saved(4, hasRaw = false, hasJpeg = false).forGallery(false))
        val retained = requireNotNull(pair.forGallery(false))
        assertSame(pair.record, retained.record)
        assertTrue(retained.rawAlone)
        assertFalse(retained.hasJpeg)
        assertEquals(pair, retained.forGallery(true))
        val available = listOf(retained, other)
        val grid = GalleryPhotos(available, false)
        assertEquals(listOf(other), grid.items)
        assertEquals(setOf(other.id), grid.remainingSelection(setOf(jpeg.id, pair.id, other.id)))
        assertTrue(grid.remainingSelection(setOf(jpeg.id)).isEmpty())
        assertEquals(available, GalleryPhotos(available, true).items)
        val delete = Deletion(available)
        assertEquals(1, delete.jpegCount)
        assertEquals(listOf(DeleteTarget(other, true, false)), delete.targets(includeRaw = false))
        assertTrue(Deletion(listOf(retained)).rawOnly)
        val uncertain = jpeg.copy(record = jpeg.record.copy(phase = SavePhase.UNKNOWN))
        assertSame(uncertain, uncertain.forGallery(false))
    }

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
            var wide by mutableStateOf(false)
            activity.setContent {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Box(if (wide) Modifier.fillMaxWidth().requiredHeight(220.dp) else Modifier.fillMaxSize()) {
                        GalleryDetail(photos.items, checkNotNull(photos.pageOf("2-test")), 0,
                            onPage = { current = it }, onBack = {}, onEdit = {}, onShare = {}, onExport = {},
                            onDelete = {}, onDeleteRaw = {})
                    }
                }
            }
            main.idleFor(700, TimeUnit.MILLISECONDS)
            assertEquals("2-test", current?.id)
            val view = activity.window.decorView
            view.named("写真情報を隠す")
            fun swipe(from: Float, to: Float) {
                val start = SystemClock.uptimeMillis()
                for (step in 0..12) {
                    val action = when (step) {
                        0 -> MotionEvent.ACTION_DOWN
                        12 -> MotionEvent.ACTION_UP
                        else -> MotionEvent.ACTION_MOVE
                    }
                    val x = (from + (to - from) * step / 12f) * view.width
                    val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x, view.height * .5f, 0)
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

            // Robolectric doesn't draw another frame after a semantic click or resize.
            fun renderFrame() {
                Snapshot.sendApplyNotifications()
                main.idleFor(200, TimeUnit.MILLISECONDS)
                view.requestLayout()
                main.idleFor(200, TimeUnit.MILLISECONDS)
                view.drawToBitmap().recycle()
                main.idleFor(500, TimeUnit.MILLISECONDS)
            }

            // A shorter window, as after rotation, restores all photo space.
            wide = true
            renderFrame()
            view.named("写真情報を表示")
            view.assertMissing("RAWを書き出す")
            swipe(.85f, .15f)
            assertEquals("2-test", current?.id)
            assertTrue(view.named("写真情報を表示").config[SemanticsActions.OnClick].action?.invoke() == true)
            renderFrame()
            view.named("RAWを書き出す")
            swipe(.15f, .85f)
            assertEquals("4-test", current?.id)
            assertTrue(view.named("写真情報を隠す").config[SemanticsActions.OnClick].action?.invoke() == true)
            renderFrame()
            view.assertMissing("RAWを書き出す")
            wide = false
            renderFrame()
            view.named("RAWを書き出す")
        }
    }
}
