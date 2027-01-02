package dev.koma.camera

import android.content.Intent
import android.graphics.Bitmap
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.drawToBitmap
import java.io.File
import java.time.Duration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ja-rJP-w360dp-h760dp-port-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GalleryViewTest {
    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Test fun importMenuAndEditorRouteTapsToTheCorrectActions() {
        Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_MAIN)).setup().use {
            val activity = it.get()
            val main = shadowOf(Looper.getMainLooper())
            fun settle() = main.idleFor(Duration.ofMillis(700))
            fun show(content: @Composable () -> Unit): ComposeView {
                val view = ComposeView(activity)
                activity.setContentView(view)
                view.setContent {
                    MaterialExpressiveTheme(colorScheme = darkColorScheme(primary = Mint, onPrimary = Color(0xff122520))) {
                        Surface(Modifier.fillMaxSize(), color = GalleryBlack, content = content)
                    }
                }
                settle()
                return view
            }
            fun ComposeView.snapshot(name: String) {
                val image = drawToBitmap()
                try {
                    val file = File("build/reports/finder/$name.png")
                    file.parentFile?.mkdirs()
                    file.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                } finally {
                    image.recycle()
                }
            }
            val density = activity.resources.displayMetrics.density
            fun ComposeView.tap(x: Float, fromBottomDp: Int) {
                val start = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, x,
                        height - fromBottomDp * density, 0)
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    dispatchTouchEvent(event)
                    event.recycle()
                    main.idleFor(Duration.ofMillis(16))
                }
                settle()
            }

            val imports = mutableListOf<String>()
            val grid = show {
                GalleryGrid(GalleryPhotos(emptyList(), false), rememberLazyGridState(), 0, 0, emptySet(),
                    onRawOnly = {}, onSelect = {}, onOpen = {}, onBack = {}, onShare = {}, onExport = {},
                    onDelete = {}, onPick = { imports.add("gallery") }, onFiles = { imports.add("files") },
                    onRetry = {})
            }
            val fab = grid.width - 44 * density
            grid.snapshot("gallery")
            grid.tap(fab, 44)
            grid.snapshot("gallery-open")
            activity.onBackPressedDispatcher.onBackPressed()
            settle()
            grid.tap(fab, 44)
            grid.tap(grid.width - 72 * density, 101)
            grid.tap(fab, 44)
            grid.tap(grid.width - 72 * density, 159)
            assertEquals(listOf("gallery", "files"), imports)

            // Only an in-memory record and the synthetic RAW fixture are needed.
            // No tap writes to MediaStore or modifies a real original.
            val raw = File.createTempFile("editor", ".dng", activity.cacheDir)
            try {
                raw.writeBytes(BayerFixture.bytes())
                val recipe = Recipe(Look.CAMERA, Ratio.SENSOR, imported = true)
                val record = SaveRecord(recipe, null, raw.name, SavePhase.DONE, "content://test/1", true)
                val original = Shot(File(activity.cacheDir, "1-test"), record, raw)
                val draft = Draft(activity.cacheDir, Source(null, raw), original, "DNG", recipe, generation = 1L)
                val saves = mutableListOf<Boolean>()
                val editor = show {
                    GalleryEditor(draft, 1, onCancel = {}, onSkip = {},
                        onSave = { _, overwrite -> saves.add(overwrite) })
                }
                // The preview is rendered on Dispatchers.Default, outside the virtual clock.
                for (attempt in 1..40) {
                    editor.tap(editor.width * .25f, 36)
                    if (saves.isNotEmpty()) break
                    Thread.sleep(25)
                }
                editor.snapshot("editor")
                editor.tap(editor.width * .75f, 36)
                assertEquals(listOf(true, false), saves)
            } finally {
                raw.delete()
            }
        }
    }
}
