package dev.koma.camera

import android.content.Intent
import android.graphics.Bitmap
import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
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
            val ui = FinderUi(model)
            val primary = Lens("primary",23)
            ui.state = CameraState(lenses = listOf(Lens("wide",14),primary,Lens("tele",85)),
                lens = primary, ready = true, raw = true, flash = true)
            activity.setContent {
                MaterialExpressiveTheme(colorScheme = darkColorScheme(primary = if (ui.snap) Peach else Mint)) {
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                        listOf(Color(0xff497187),Color(0xffadc4c9),Color(0xff415964))))) {
                        FinderOverlay(ui, false)
                        Deck(ui, false, null)
                    }
                }
            }
            fun inspect(name: String) {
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
            }
            inspect("camera")
            ui.choose(Ratio.PRINT)
            ui.switch(Look.SNAP)
            assertEquals(Ratio.FILM,ui.ratio)
            inspect("snap")
            ui.choose(Ratio.WIDE)
            ui.toggle()
            inspect("folded")
            ui.switch(Look.CAMERA)
            assertTrue(ui.state.ready)
            assertEquals(Ratio.PRINT, ui.ratio)
            val restored = FinderUi(model)
            assertFalse(restored.expanded)
            restored.switch(Look.SNAP)
            assertEquals(Ratio.WIDE, restored.ratio)
        }
    }
}
