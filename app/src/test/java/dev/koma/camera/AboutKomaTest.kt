package dev.koma.camera

import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.provider.MediaStore
import android.view.WindowManager
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.Box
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

private fun root(view: View): SemanticsNode? {
    if (view is RootForTest) return view.semanticsOwner.rootSemanticsNode
    if (view !is ViewGroup) return null
    return (0 until view.childCount).firstNotNullOfOrNull { root(view.getChildAt(it)) }
}

private fun SemanticsNode.find(match: (SemanticsNode) -> Boolean): SemanticsNode? =
    if (match(this)) this else children.firstNotNullOfOrNull { it.find(match) }

internal fun View.named(label: String) = checkNotNull(root(this)?.find { node ->
    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true ||
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true
}) { "Missing accessible item $label" }

internal fun View.assertMissing(text: String) {
    assertNull(root(this)?.find { node ->
        node.config.getOrNull(SemanticsProperties.Text)?.any { it.text.contains(text) } == true
    })
}

@RunWith(RobolectricTestRunner::class)
// Use the oldest supported Android version and a separate Compose frame clock.
@Config(sdk = [31], qualifiers = "ja-rJP-w760dp-h360dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AboutKomaTest {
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
            it.newIntent(finderIntent(activity, Look.SNAP))
            settle()
            assertFalse(ui.model.gallery)
            assertNull(ui.model.requestedLook)
            assertEquals(Look.SNAP, ui.model.look)
            activity.window.decorView.named("カメラを許可する")
            activity.window.decorView.activate("写真を選ぶ")
            it.newIntent(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
                .putExtra(Intent.EXTRA_STREAM, Uri.parse("content://media/test/1")))
            settle()
            assertFalse(ui.model.gallery)
            assertTrue(ui.model.incoming.isEmpty())
            ui.model.look = Look.CAMERA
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
            about.named("アプリアイコン")
            about.named("ホワイト")
            about.activate(LICENSES)
            about.named("© 2026 Akira HIRATA")
            about.named("This product includes DNG technology under license by Adobe.")
            for ((title, expected) in listOf(
                "MIT License" to "Permission is hereby granted",
                "Apache License 2.0" to "END OF TERMS AND CONDITIONS",
                "The Unlicense" to "free and unencumbered software",
                "使用ライブラリとバージョン" to "androidx.exifinterface:exifinterface"
            )) {
                about.activate(title)
                assertNotNull(root(about)?.find { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text.contains(expected) } == true
                })
                about.activate("$title を閉じる")
            }
            dialog.onBackPressedDispatcher.onBackPressed()
            settle()
            assertTrue(dialog.isShowing)
            about.named("プライバシーポリシー")
            about.assertMissing("既定のアプリ設定を開く")
            about.activate(toggle)
            assertEquals(ToggleableState.On, about.named(toggle).config[SemanticsProperties.ToggleableState])
            about.assertMissing("カメラ起動テスト")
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

@RunWith(RobolectricTestRunner::class)
// Use a distinct Robolectric sandbox so the frame clock cannot outlive the gallery test.
@Config(sdk = [34], instrumentedPackages = ["dev.koma.camera.LockedCameraActivity"],
    qualifiers = "ja-rJP-w360dp-h760dp-port-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LockedCameraTest {
    @Test fun isolatedCameraCannotOpenPhotosOrChangeNormalPreferences() {
        val share = Intent(Intent.ACTION_SEND).setType("image/jpeg")
            .putExtra(Intent.EXTRA_STREAM, Uri.parse("content://media/test/1"))
        Robolectric.buildActivity(LockedCameraActivity::class.java, share).setup().use { controller ->
            val activity = controller.get()
            val model = activity.model
            val main = shadowOf(Looper.getMainLooper())
            fun settle() = main.idleFor(Duration.ofMillis(800))
            settle()
            assertTrue(model.captureOnly)
            assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            assertFalse(model.asked)
            assertFalse(model.gallery)
            assertTrue(model.incoming.isEmpty())
            controller.newIntent(share)
            assertTrue(model.incoming.isEmpty())
            assertFalse(model.gallery)
            val saved = model.prefs.all.toMap()
            for (target in listOf(Look.SNAP, Look.CAMERA)) {
                controller.newIntent(finderIntent(activity, target, locked = true))
                settle()
                assertEquals("Pending mode ${model.requestedLook}, acquiring ${model.busy}", target, model.look)
                assertNull(model.requestedLook)
                assertEquals(saved, model.prefs.all)
                assertFalse(model.gallery)
            }
            controller.newIntent(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE)
                .putExtra(MediaStore.EXTRA_OUTPUT, Uri.parse("content://media/test/output")))
            assertTrue(model.captureOnly)
            assertFalse(model.gallery)
            assertTrue(model.incoming.isEmpty())
            val denied = activity.window.decorView
            denied.named("閉じる")
            for (text in listOf("写真を選ぶ", "KOMAについて", "カメラを許可する", "保存を再試行")) {
                denied.assertMissing(text)
            }
            val before = model.prefs.all.toMap()
            val ui = FinderUi(model)
            ui.toggle()
            ui.choose(Ratio.SQUARE)
            val original = model.look
            ui.switch(if (ui.snap) Look.CAMERA else Look.SNAP)
            ui.switch(original)
            assertEquals(Ratio.SQUARE, ui.ratio)
            assertEquals(before, model.prefs.all)
            ui.expanded = true
            ui.state = CameraState(ready = true, raw = true, flash = true)
            ui.changeRaw(true)
            assertTrue(ui.recipe().keepRaw)
            val view = ComposeView(activity)
            activity.setContentView(view)
            view.setContent {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    Box { Deck(ui, horizontal = false, thumb = null) }
                }
            }
            settle()
            view.named("撮影")
            view.named("撮影専用")
            view.named("ロックを解除してギャラリーを開く")
            for (name in listOf("最近の撮影と写真の取り込み", "撮影設定")) {
                assertNull(root(view)?.find { node ->
                    node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(name) == true
                })
            }
            controller.pause().stop()
            assertTrue(activity.isFinishing)
        }
    }
}
