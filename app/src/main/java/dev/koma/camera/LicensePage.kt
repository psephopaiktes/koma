package dev.koma.camera

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal const val LICENSES = "ライセンスと著作権"

@Composable
internal fun LicensePage(modifier: Modifier) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        LicenseHeading("KOMA")
        Text("© 2026 Akira HIRATA")
        Text("製品名や商標は各権利者に帰属します。")
        Text("KOMAの独自部分にはMITライセンスが適用されます。")
        Text("This product includes DNG technology under license by Adobe.",
            style = MaterialTheme.typography.bodyMedium)
        Notice("MIT License", "koma-MIT.txt")
        HorizontalDivider()
        LicenseHeading("ライブラリとアイコン")
        Text("AndroidX・Jetpack Compose・Material 3（Android Open Source Project）、" +
            "Kotlin・kotlinx・Annotations（JetBrains）、Guava ListenableFuture（Google）、" +
            "JSpecifyを使用しています。")
        Text("Google Material Iconsのフラッシュ、グリッド、水平器、タイマーのSVGをAndroid用に変換しています。")
        Notice("使用ライブラリとバージョン", "android-libraries.txt")
        Notice("Apache License 2.0", "material-icons-LICENSE.txt")
        HorizontalDivider()
        LicenseHeading("粒子の生成")
        Text("lowbias32 · Chris Wellons / hash-prospector")
        Notice("The Unlicense", "lowbias32-UNLICENSE.txt")
    }
}

@Composable
private fun LicenseHeading(title: String) {
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
}

@Composable
private fun Notice(label: String, file: String) {
    var expanded by remember { mutableStateOf(false) }
    val assets = LocalContext.current.assets
    OutlinedButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
        Text(if (expanded) "$label を閉じる" else label)
    }
    if (expanded) {
        val notice = remember(file) { assets.open(file).bufferedReader().use { it.readText() } }
        SelectionContainer {
            Text(notice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
