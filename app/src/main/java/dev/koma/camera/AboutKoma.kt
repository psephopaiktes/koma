package dev.koma.camera

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Suppress("DEPRECATION")
internal fun installedVersion(context: Context): String {
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    return info.versionName?.takeIf { it.isNotBlank() } ?: info.longVersionCode.toString()
}

@Composable
internal fun AboutKomaEntry(model: ShootModel, compact: Boolean = false) {
    var open by remember { mutableStateOf(false) }
    if (compact) {
        TextButton(onClick = { open = true }) { Text("KOMAについて") }
    } else {
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { open = true }
            .padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Default.Info, null)
            Column(Modifier.weight(1f)) {
                Text("KOMAについて", style = MaterialTheme.typography.titleMedium)
                Text("バージョン・アイコン・ライセンス・プライバシー", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
        }
    }
    // Keep the parent sheet and its scroll position when returning via system Back.
    if (open) AboutKomaDialog(model) { open = false }
}

@Composable
private fun AboutKomaDialog(model: ShootModel, onBack: () -> Unit) {
    var licenses by remember { mutableStateOf(false) }
    val back = { if (licenses) licenses = false else onBack() }
    val aboutScroll = rememberScrollState()
    Dialog(onDismissRequest = back,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val context = LocalContext.current
        val colors = remember(context, LocalConfiguration.current) { dynamicDarkColorScheme(context) }
        val version = remember(context) { installedVersion(context) }
        MaterialTheme(colorScheme = colors) {
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 8.dp)
                        .heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "戻る") }
                        Text(if (licenses) LICENSES else "KOMAについて", style = MaterialTheme.typography.titleLarge)
                    }
                    val body = Modifier.widthIn(max = 640.dp).fillMaxWidth()
                    if (licenses) {
                        LicensePage(body)
                    } else Column(body.verticalScroll(aboutScroll).padding(24.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            Surface(shape = CircleShape, color = colors.primaryContainer) {
                                Icon(painterResource(R.drawable.mark_mono), null, Modifier.size(64.dp),
                                    tint = colors.onPrimaryContainer)
                            }
                            Column(Modifier.weight(1f)) {
                                Text("KOMA", style = MaterialTheme.typography.headlineSmall)
                                Text("バージョン $version", style = MaterialTheme.typography.bodyMedium,
                                    color = colors.onSurfaceVariant)
                            }
                        }
                        HorizontalDivider(Modifier.padding(vertical = 20.dp))
                        LauncherIconSetting()
                        DeveloperModeSetting(model.developerMode, model::updateDeveloperMode)
                        HorizontalDivider()
                        Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { licenses = true }
                            .padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(LICENSES, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
                        }
                        HorizontalDivider(Modifier.padding(bottom = 24.dp))
                        PrivacyPolicy()
                    }
                }
            }
        }
    }
}

@Composable
private fun DeveloperModeSetting(enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(enabled, role = Role.Switch, onValueChange = onChange)
        .padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1f)) {
            Text("開発者モード", style = MaterialTheme.typography.titleMedium)
            Text("リングの受信状況、確認用ZIPの書き出しを表示します。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = enabled, onCheckedChange = null)
    }
}

@Composable
private fun PrivacyPolicy() {
    Text("プライバシーポリシー", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
    Text("2027年1月2日", Modifier.padding(top = 4.dp, bottom = 16.dp),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text("KOMAは撮影や現像を端末内で行います。写真や利用状況を開発者に送信しません。")
    PolicySection("カメラとセンサー",
        "撮影にはカメラの許可が必要です。許可しなくても、選んだ写真を取り込めます。" +
            "対応端末では、顔の位置をピントや明るさの調整に使います。個人の識別は行いません。" +
            "端末の傾きやリングの動きは、水平器の表示やレンズの切り替えに使います。")
    PolicySection("写真と撮影設定",
        "完成したJPEGは端末の Pictures/KOMA に保存します。撮影設定と現像の記録はアプリ内に残ります。" +
            "対応レンズではRAWがオフでもDNGを現像に使い、JPEGの保存を確認してから作業用のDNGを削除します。オンにすると原本をアプリ内に保管します。")
    PolicySection("位置情報と共有",
        "KOMAは現在地を取得しません。取り込んだ写真に位置情報がある場合は保存後のJPEGにも残ることがあります。" +
            "KOMAからJPEGを共有するときは撮影情報（Exif）を除きます。書き出すDNGや確認用ZIP内のDNGは、位置情報を含む場合も原本のままです。")
    PolicySection("書き出しとクラウド同期",
        "確認用ZIPには原本のほか、端末にある完成JPEGの共有用コピーと撮影設定が入ります。" +
            "共有先や保存先のアプリ、Google フォトなどの設定によっては、写真やファイルがクラウドに同期されます。")
    PolicySection("データの削除",
        "KOMAのギャラリーから完成JPEGと保管中のRAWを個別に削除できます。" +
            "アプリの起動時に、作成から24時間を過ぎた共有用の一時コピーを削除します。" +
            "アプリを削除するとアプリ内のRAWや設定も消えます。端末に保存したJPEG、書き出したファイルやクラウドのコピーは各保存先で管理してください。")
}

@Composable
private fun PolicySection(title: String, body: String) {
    Text(title, Modifier.padding(top = 20.dp, bottom = 4.dp).semantics { heading() },
        style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    Text(body, style = MaterialTheme.typography.bodyMedium)
}
