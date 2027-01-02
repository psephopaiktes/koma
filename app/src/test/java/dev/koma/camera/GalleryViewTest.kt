package dev.koma.camera

import android.content.Intent
import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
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
// Use a distinct Robolectric runtime from GallerySwipeTest. Compose keeps its
// frame clock across test activities but Robolectric resets the Choreographer.
@Config(sdk = [35], qualifiers = "ja-rJP-w360dp-h760dp-port-xhdpi")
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
                        Surface(Modifier.fillMaxSize(), color = GalleryBlack, contentColor = Color.White, content = content)
                    }
                }
                settle()
                return view
            }
            fun ComposeView.snapshot(name: String, expectedFills: List<Color> = emptyList()) {
                val image = drawToBitmap()
                try {
                    if (expectedFills.isNotEmpty()) {
                        // Check the actual fills, away from the photo grid and top bar.
                        val w = image.width / 2
                        val h = image.height / 3
                        val menu = IntArray(w * h)
                        image.getPixels(menu, 0, w, image.width - w, image.height - h, w, h)
                        for (fill in expectedFills) {
                            val argb = fill.toArgb()
                            assertTrue("Missing system color $fill in $name", menu.count { it == argb } > 500)
                        }
                    }
                    val file = File("build/reports/finder/$name.png")
                    file.parentFile?.mkdirs()
                    file.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                } finally {
                    image.recycle()
                }
            }
            // Resolve the merged button by its accessible name. Raw MotionEvent
            // coordinates in an unhosted Robolectric view are not window positions.
            fun ComposeView.activate(label: String): Boolean {
                val root = (getChildAt(0) as RootForTest).semanticsOwner.rootSemanticsNode
                fun find(node: SemanticsNode): SemanticsNode? {
                    val config = node.config
                    if (config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true ||
                        config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true) return node
                    return node.children.firstNotNullOfOrNull { find(it) }
                }
                val button = find(root) ?: error("Missing button: $label")
                if (button.config.contains(SemanticsProperties.Disabled)) return false
                val handled = button.config[SemanticsActions.OnClick].action?.invoke() == true
                settle()
                return handled
            }

            val imports = mutableListOf<String>()
            val grid = show {
                GalleryGrid(GalleryPhotos(emptyList(), false), rememberLazyGridState(), 0, 0, emptySet(),
                    onRawOnly = {}, onSelect = {}, onOpen = {}, onBack = {}, onShare = {}, onExport = {},
                    onDelete = {}, onPick = { imports.add("gallery") }, onFiles = { imports.add("files") },
                    onRetry = {})
            }
            val system = dynamicDarkColorScheme(activity)
            grid.snapshot("gallery", listOf(system.primary))
            assertTrue(grid.activate("写真を取り込む"))
            grid.snapshot("gallery-open", listOf(system.primary, system.primaryContainer))
            activity.onBackPressedDispatcher.onBackPressed()
            settle()
            assertTrue(grid.activate("写真を取り込む"))
            assertTrue(grid.activate("ギャラリー"))
            assertTrue(grid.activate("写真を取り込む"))
            assertTrue(grid.activate("ファイル"))
            assertEquals(listOf("gallery", "files"), imports)

            // Only an in-memory record and the synthetic RAW fixture are needed.
            // No tap writes to MediaStore or modifies a real original.
            val raw = File.createTempFile("editor", ".dng", activity.cacheDir)
            try {
                raw.writeBytes(BayerFixture.bytes())
                val recipe = Recipe(Look.CAMERA, Ratio.SENSOR, imported = true)
                val record = SaveRecord(recipe, null, raw.name, SavePhase.DONE, "content://test/1", true)
                val original = Shot(File(activity.cacheDir, "1-test"), record, raw)
                val draft = Draft(activity.cacheDir, Source(null, raw), original, "DNG", recipe, jpegDigest = ByteArray(32))
                val saves = mutableListOf<Boolean>()
                val editor = show {
                    GalleryEditor(draft, 1, onCancel = {}, onSkip = {},
                        onSave = { _, overwrite -> saves.add(overwrite) })
                }
                // The preview is rendered on Dispatchers.Default, outside the virtual clock.
                for (attempt in 1..120) {
                    settle()
                    editor.activate("上書き保存")
                    if (saves.isNotEmpty()) break
                    Thread.sleep(25)
                }
                editor.snapshot("editor")
                assertTrue(editor.activate("別で保存"))
                assertEquals(listOf(true, false), saves)
            } finally {
                raw.delete()
            }
        }
    }
}
