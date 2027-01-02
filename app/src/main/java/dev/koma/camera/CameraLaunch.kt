package dev.koma.camera

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.MediaStore
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Only the latest standard camera request, in memory. Never use caller extras to authorize access. */
internal object CameraLaunchProbe {
    var latest by mutableStateOf<String?>(null)
        private set

    fun clear() { latest = null }

    fun record(intent: Intent, enabled: Boolean) {
        if (!enabled || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val mode = when (intent.action) {
            MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA -> "通常"
            MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE -> "撮影専用"
            else -> return
        }
        // Optional AOSP SystemUI hint, not a verified caller identity. HyperOS may omit it.
        val hint = runCatching { intent.getIntExtra("com.android.systemui.camera_launch_source", -1) }.getOrNull()
        val source = when (hint) {
            1 -> "電源ボタン2回"
            3 -> "ロック画面ショートカット"
            else -> "起動元不明"
        }
        val time = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT))
        latest = "$time　$mode · $source"
    }
}

@Composable
internal fun CameraLaunchTestPanel() {
    val context = LocalContext.current
    var failure by remember { mutableStateOf<String?>(null) }
    fun launch(action: String) {
        failure = null
        if (action != Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS) CameraLaunchProbe.clear()
        try {
            // Leave resolution to Android, including any existing default or "Always" choice.
            context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            failure = "この端末に対応するアプリがありません"
        } catch (_: SecurityException) {
            failure = "端末の設定により起動できません"
        }
    }
    Column(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("カメラ起動テスト", style = MaterialTheme.typography.titleMedium)
        Text("Androidの標準操作で開くカメラを確認します。選択画面が出たらKOMAを選んでください。電源ボタンの動作は端末によって異なります。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ launch(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA) }, Modifier.weight(1f)) {
                Text("通常")
            }
            OutlinedButton({ launch(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE) }, Modifier.weight(1f)) {
                Text("撮影専用")
            }
        }
        TextButton({ launch(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS) }) { Text("既定のアプリ設定を開く") }
        failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Text("前回の受信　${CameraLaunchProbe.latest ?: "記録なし"}", style = MaterialTheme.typography.bodyMedium)
        Text("起動元は端末からの情報です。アプリの終了または開発者モードのオフで記録が消えます。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
