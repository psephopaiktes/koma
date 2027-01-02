package dev.koma.camera

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.AdaptiveIconDrawable
import android.os.Looper
import androidx.compose.ui.platform.ComposeView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.core.view.drawToBitmap
import androidx.lifecycle.ViewModelProvider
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
@Config(sdk = [33], qualifiers = "ja-rJP-w360dp-h760dp-port-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeckTest {
    // Reset the actual ViewModel's preferences, not Robolectric's process context.
    // A second activity within a test must still see the settings from the first.
    private fun freshFinder(model: ShootModel): FinderUi {
        check(model.prefs.edit().clear().commit())
        model.look = Look.CAMERA
        return FinderUi(model)
    }

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Test fun canSwitchLooksWithoutReopeningPrimaryLensAndRemembersRatios() {
        Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_MAIN)).setup().use {
            val activity = it.get()
            val model = ViewModelProvider(activity)[ShootModel::class.java]
            val main = shadowOf(Looper.getMainLooper())
            repeat(10) {
                if (model.busy) Thread.sleep(50)
                main.idleFor(Duration.ofMillis(100))
            }
            assertFalse(model.busy)
            val ui = freshFinder(model)
            val primary = Lens("primary",23)
            ui.state = CameraState(lenses = listOf(Lens("wide",14),primary,Lens("tele",85)),
                lens = primary, ready = true, raw = true, flash = true)
            val previews = mutableSetOf<Int>()
            fun inspect(name: String) {
                // Use a new composition instead of reusing MainActivity's permission screen.
                val finder = ComposeView(activity)
                activity.setContentView(finder)
                finder.setContent {
                    MaterialExpressiveTheme(colorScheme = darkColorScheme(primary = if (ui.snap) Peach else Mint)) {
                        if (ui.settings) {
                            Surface(Modifier.fillMaxSize()) { SettingsContent(ui) }
                        } else Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                            listOf(Color(0xff497187),Color(0xffadc4c9),Color(0xff415964))))) {
                            FinderOverlay(ui, false)
                            Deck(ui, false, null)
                        }
                    }
                }
                main.idleFor(Duration.ofMillis(700))
                val root = activity.window.decorView
                assertTrue(root.width > 0 && root.height > root.width)
                val image = root.drawToBitmap()
                val output = File("build/reports/finder/$name.png")
                output.parentFile?.mkdirs()
                output.outputStream().use { stream ->
                    assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,stream))
                }
                image.recycle()
                assertTrue("Expected distinct finder frames: $name", previews.add(output.readBytes().contentHashCode()))
            }
            val icon = activity.getDrawable(R.mipmap.ic_launcher) as AdaptiveIconDrawable
            assertNotNull(icon.monochrome)
            assertTrue(ui.expanded)
            assertFalse(model.keepRaw)
            assertEquals(Flash.OFF, ui.flash)
            ui.flash = Flash.AUTO
            inspect("camera")
            ui.zoomBy(2f)
            assertEquals(2f, ui.recipe().crop)
            ui.zoomBy(10f)
            assertEquals(ui.state.maxZoom, ui.recipe().crop)
            ui.settings = true
            ui.ringStatus = RingStatus.WAITING
            inspect("settings")
            ui.zoomBy(.5f)
            assertEquals(ui.state.maxZoom, ui.recipe().crop)
            ui.settings = false
            ui.zoomBy(.01f)
            assertEquals(1f, ui.recipe().crop)
            val before = ui.recipe()
            assertFalse(before.keepRaw)
            ui.target = androidx.compose.ui.geometry.Offset(.35f, .6f)
            val focus = ui.target
            val session = ui.state
            ui.changeRaw(true)
            assertEquals(Flash.AUTO, ui.flash)
            assertEquals(focus, ui.target)
            assertSame(session, ui.state)
            assertEquals(before.copy(keepRaw = true), ui.recipe())
            assertTrue(ui.retainOriginal)
            ui.choose(Ratio.PRINT)
            ui.switch(Look.SNAP)
            assertEquals(Ratio.FILM,ui.ratio)
            assertEquals(Flash.ON, ui.flash)
            assertTrue(ui.retainOriginal)
            val fixed = ui.recipe().crop
            ui.zoomBy(2f)
            assertEquals(fixed, ui.recipe().crop)
            inspect("snap")
            ui.choose(Ratio.WIDE)
            val retained = ui.recipe()
            ui.changeRaw(false)
            assertTrue(retained.keepRaw)
            assertEquals(retained.copy(keepRaw = false), ui.recipe())
            assertTrue(ui.state.raw)
            ui.toggle()
            assertTrue(ui.showFlash)
            inspect("folded")
            ui.switch(Look.CAMERA)
            assertFalse(ui.showFlash)
            assertTrue(ui.state.ready)
            assertEquals(Flash.AUTO, ui.flash)
            assertEquals(Ratio.PRINT, ui.ratio)
            val restored = FinderUi(model)
            assertFalse(restored.expanded)
            restored.switch(Look.SNAP)
            assertEquals(Ratio.WIDE, restored.ratio)
        }
    }

    @Config(sdk = [33], qualifiers = "ja-rJP-w760dp-h360dp-land-xhdpi")
    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Test fun landscapeKeepsControlsAtTheShutterEdge() {
        Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_MAIN)).setup().use {
            val activity = it.get()
            val model = ViewModelProvider(activity)[ShootModel::class.java]
            val main = shadowOf(Looper.getMainLooper())
            repeat(20) {
                if (model.busy) Thread.sleep(50)
                main.idleFor(Duration.ofMillis(100))
            }
            assertFalse(model.busy)
            val ui = freshFinder(model)
            val primary = Lens("primary", 23)
            ui.updateCamera(CameraState(listOf(Lens("wide", 14), primary, Lens("tele", 75)),
                primary, ready = true, raw = true, flash = true))
            fun inspect(name: String) {
                val finder = ComposeView(activity)
                activity.setContentView(finder)
                finder.setContent {
                    MaterialExpressiveTheme(colorScheme = darkColorScheme(primary = if (ui.snap) Peach else Mint)) {
                        Box(Modifier.fillMaxSize().background(Color(0xff718698))) {
                            Deck(ui, true, null)
                        }
                    }
                }
                main.idleFor(Duration.ofMillis(700))
                val image = finder.drawToBitmap()
                try {
                    val output = File("build/reports/finder/$name.png")
                    output.parentFile?.mkdirs()
                    output.outputStream().use { stream ->
                        assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, stream))
                    }
                    assertTrue(image.width > image.height)
                    // No buttons or bars cross the central half of the composition.
                    for (x in 3..5) for (y in 1..7) {
                        assertEquals(0xff718698.toInt(), image.getPixel(image.width * x / 8, image.height * y / 8))
                    }
                } finally {
                    image.recycle()
                }
            }
            inspect("landscape")
            ui.choose(Ratio.PRINT)
            ui.switch(Look.SNAP)
            assertTrue(ui.snap)
            assertEquals(Flash.ON, ui.flash)
            inspect("landscape-snap")
            ui.toggle()
            ui.quick = true
            ui.choose(Ratio.WIDE)
            assertFalse(ui.quick)
            assertEquals(Ratio.WIDE, FinderUi(model).ratio)
            inspect("landscape-folded")
            ui.switch(Look.CAMERA)
            assertEquals(Ratio.PRINT, ui.ratio)
        }
    }

    @Test fun flashIsIndependentPerLookForOneSessionAndSurvivesTemporaryUnavailableLenses() {
        val main = Lens("primary", 23)
        val ready = CameraState(listOf(main), main, ready = true, raw = true, flash = true)
        Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_MAIN)).setup().use {
            val model = ViewModelProvider(it.get())[ShootModel::class.java]
            repeat(20) {
                if (model.busy) Thread.sleep(50)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            }
            assertFalse(model.busy)
            val ui = freshFinder(model).apply { updateCamera(ready) }
            ui.flash = Flash.AUTO
            ui.switch(Look.SNAP)
            assertEquals(Flash.ON, ui.flash)
            ui.changeRaw(true)
            assertEquals(Flash.ON, ui.flash)
            ui.toggle()
            assertTrue(ui.showFlash)
            ui.updateCamera(ready.copy(flash = false))
            assertFalse(ui.showFlash)
            assertEquals(Flash.OFF, ui.flash)
            assertFalse(ui.canChangeFlash)
            ui.flash = Flash.AUTO
            ui.updateCamera(ready)
            assertEquals(Flash.ON, ui.flash)
            ui.flash = Flash.OFF
            assertTrue(ui.showFlash)
            assertTrue(ui.canChangeFlash)
            ui.switch(Look.CAMERA)
            assertEquals(Flash.AUTO, ui.flash)
            ui.switch(Look.SNAP)
            assertEquals(Flash.OFF, ui.flash)
            val restored = FinderUi(model).apply { updateCamera(ready) }
            assertEquals(Flash.OFF, restored.flash)
            restored.switch(Look.CAMERA)
            assertEquals(Flash.AUTO, restored.flash)
            restored.switch(Look.SNAP)
            assertTrue(restored.retainOriginal)
        }
        // The last look is persisted, unlike the user's flash overrides.
        Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_MAIN)).setup().use {
            val model = ViewModelProvider(it.get())[ShootModel::class.java]
            val ui = FinderUi(model).apply { updateCamera(ready) }
            assertTrue(ui.snap)
            assertFalse(ui.expanded)
            assertTrue(ui.showFlash)
            assertEquals(Flash.ON, ui.flash)
            ui.switch(Look.CAMERA)
            assertEquals(Flash.OFF, ui.flash)
        }
    }

    @Test fun rawBelongsToThisSessionAndReturnsOnASupportedLens() {
        Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_MAIN)).setup().use {
            val model = ViewModelProvider(it.get())[ShootModel::class.java]
            val main = shadowOf(Looper.getMainLooper())
            repeat(20) {
                if (model.busy) Thread.sleep(50)
                main.idleFor(Duration.ofMillis(100))
            }
            assertFalse(model.busy)
            val ui = freshFinder(model)
            val one = Lens("1", 23)
            val other = Lens("2", 85)
            val ready = CameraState(listOf(one, other), one, ready = true, raw = true)
            ui.updateCamera(ready)
            ui.changeRaw(true)
            ui.switch(Look.CAMERA, other.id)
            assertEquals(other.id, ui.preferred)
            ui.switch(Look.CAMERA, one.id)
            assertEquals(one, ui.state.lens)
            assertFalse(ui.state.ready)
            ui.switch(Look.CAMERA, other.id)
            ui.updateCamera(ready.copy(lens = other, raw = false))
            assertFalse(ui.retainOriginal)
            assertTrue(model.keepRaw)
            assertTrue(model.notice.orEmpty().contains("JPEG"))
            ui.switch(Look.CAMERA, one.id)
            ui.updateCamera(ready)
            assertTrue(ui.retainOriginal)
            model.gallery = true
            main.idleFor(Duration.ofMillis(300))
            model.gallery = false
            main.idleFor(Duration.ofMillis(300))
            assertTrue(FinderUi(model).apply { updateCamera(ready) }.retainOriginal)
            assertEquals(Render.JPEG_FALLBACK, model.captureNotice("${Render.JPEG_FALLBACK}（DNG読込・34）"))
            assertNull(model.captureNotice("${Render.JPEG_FALLBACK}（色変換・56）"))
            assertNotNull(model.captureNotice("RAWを取得できません"))
        }
        Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_MAIN)).setup().use {
            assertFalse(ViewModelProvider(it.get())[ShootModel::class.java].keepRaw)
        }
    }
}
