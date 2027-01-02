package dev.koma.camera

import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.ViewModelProvider
import java.time.Duration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
// Use the oldest supported Android version and a separate Compose frame clock.
@Config(sdk = [31], qualifiers = "ja-rJP-w760dp-h360dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AboutKomaTest {
    private fun root(view: View): SemanticsNode? {
        if (view is RootForTest) return view.semanticsOwner.rootSemanticsNode
        if (view !is ViewGroup) return null
        return (0 until view.childCount).firstNotNullOfOrNull { root(view.getChildAt(it)) }
    }

    private fun SemanticsNode.find(match: (SemanticsNode) -> Boolean): SemanticsNode? =
        if (match(this)) this else children.firstNotNullOfOrNull { it.find(match) }

    private fun View.named(label: String) = checkNotNull(root(this)?.find { node ->
        node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true ||
            node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
    }) { "Missing accessible item $label" }

    @Test fun policyOpensWithoutCameraAccessAndReturnsToTheOriginalSettingsSheet() {
        val main = shadowOf(Looper.getMainLooper())
        fun settle() = main.idleFor(Duration.ofMillis(800))
        fun View.activate(label: String) {
            assertTrue(named(label).config[SemanticsActions.OnClick].action?.invoke() == true)
            settle()
        }
        Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_MAIN)).setup().use {
            val activity = it.get()
            settle()
            assertFalse(activity.permitted)
            activity.window.decorView.activate("KOMAについて")
            val compact = checkNotNull(ShadowDialog.getLatestDialog())
            checkNotNull(compact.window).decorView.activate("戻る")
            assertFalse(compact.isShowing)

            val ui = FinderUi(ViewModelProvider(activity)[ShootModel::class.java])
            ui.settings = true
            val view = ComposeView(activity)
            activity.setContentView(view)
            view.setContent {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    if (ui.settings) SettingsSheet(ui)
                }
            }
            settle()
            val sheet = checkNotNull(ShadowDialog.getLatestDialog())
            val settings = checkNotNull(sheet.window).decorView
            settings.activate("KOMAについて")
            val dialog = ShadowDialog.getLatestDialog() as ComponentDialog
            assertNotSame(sheet, dialog)
            val about = checkNotNull(dialog.window).decorView
            about.named("バージョン ${installedVersion(activity)}")
            about.named("プライバシーポリシー")
            about.named("データの削除")
            assertNotNull(root(about)?.find { node ->
                (node.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.maxValue?.invoke() ?: 0f) > 0f
            })
            dialog.onBackPressedDispatcher.onBackPressed()
            settle()
            assertFalse(dialog.isShowing)
            assertTrue(ui.settings && sheet.isShowing)
            settings.named("セルフタイマー")
        }
    }
}
