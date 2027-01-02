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
import androidx.compose.ui.state.ToggleableState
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

    private fun View.assertMissing(text: String) {
        assertNull(root(this)?.find { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text.contains(text) } == true
        })
    }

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
            val compactView = checkNotNull(compact.window).decorView
            val toggle = "開発者モード"
            assertEquals(ToggleableState.Off, compactView.named(toggle).config[SemanticsProperties.ToggleableState])
            compactView.activate("戻る")
            assertFalse(compact.isShowing)

            val ui = FinderUi(ViewModelProvider(activity)[ShootModel::class.java])
            activity.window.decorView.activate("写真を選ぶ")
            assertTrue(ui.model.gallery)
            it.newIntent(finderIntent(activity))
            settle()
            assertFalse(ui.model.gallery)
            assertFalse(ui.model.finderRequested)
            activity.window.decorView.named("カメラを許可する")
            ui.ringStatus = RingStatus.RECEIVED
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
            settings.assertMissing("タップでピント")
            settings.assertMissing("最近の撮影・写真の取り込み")
            settings.assertMissing("ズームリング")
            settings.named("リングの回転方向を反転")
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
            about.activate(toggle)
            assertEquals(ToggleableState.On, about.named(toggle).config[SemanticsProperties.ToggleableState])
            assertTrue(ShootModel(activity.application).developerMode)
            assertFalse(ui.model.keepRaw)
            dialog.onBackPressedDispatcher.onBackPressed()
            settle()
            assertFalse(dialog.isShowing)
            assertTrue(ui.settings && sheet.isShowing)
            settings.named("セルフタイマー")
            settings.named("ズームリング　回転を受信しました")
            settings.activate("KOMAについて")
            val reopened = checkNotNull(ShadowDialog.getLatestDialog()?.window).decorView
            reopened.activate(toggle)
            reopened.activate("戻る")
            assertFalse(ShootModel(activity.application).developerMode)
            settings.assertMissing("ズームリング")
            settings.named("リングの回転方向を反転")
            // Reuse this Activity's Compose frame clock for the export sheet.
            val model = ui.model
            val folder = activity.cacheDir
            val shot = Shot(folder, SaveRecord(Recipe(Look.CAMERA, Ratio.FILM, keepRaw = true), null, null),
                folder.resolve("capture.dng"))
            view.setContent {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    RawExportSheet(listOf(shot), model.developerMode, {}, {}, {}, {})
                }
            }
            for (enabled in listOf(false, true, false)) {
                model.updateDeveloperMode(enabled)
                settle()
                val export = checkNotNull(ShadowDialog.getLatestDialog()?.window).decorView
                export.named("アプリに共有")
                export.named("ファイルに保存")
                if (enabled) export.named("確認用ZIPを保存") else {
                    export.assertMissing("撮影テスト用")
                    export.assertMissing("確認用ZIP")
                }
            }
        }
    }
}
