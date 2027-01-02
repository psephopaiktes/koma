package dev.koma.camera

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

internal enum class LauncherIcon(val title: String, val mark: Int, private val alias: String) {
    DEFAULT("標準", R.drawable.mark, "DefaultLauncher"),
    WHITE("ホワイト", R.drawable.mark_mono, "WhiteLauncher");

    // The namespace is fixed, but the debug and beta installations have application ID suffixes.
    fun component(context: Context) = ComponentName(context, "dev.koma.camera.$alias")
}

internal fun currentLauncher(context: Context): LauncherIcon {
    val white = context.packageManager.getComponentEnabledSetting(LauncherIcon.WHITE.component(context))
    return if (white == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) LauncherIcon.WHITE else LauncherIcon.DEFAULT
}

internal fun changeLauncher(context: Context, desired: LauncherIcon) {
    val pm = context.packageManager
    val enable = PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    val disable = PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    val flags = PackageManager.DONT_KILL_APP
    val next = desired.component(context)
    val previous = LauncherIcon.entries.single { it != desired }.component(context)
    if (Build.VERSION.SDK_INT >= 33) {
        pm.setComponentEnabledSettings(listOf(
            PackageManager.ComponentEnabledSetting(next, enable, flags),
            PackageManager.ComponentEnabledSetting(previous, disable, flags)
        ))
    } else {
        // Android 12 has no atomic API. Keep a working entry even if the operation fails.
        val oldState = pm.getComponentEnabledSetting(next)
        pm.setComponentEnabledSetting(next, enable, flags)
        try {
            pm.setComponentEnabledSetting(previous, disable, flags)
        } catch (e: RuntimeException) {
            pm.setComponentEnabledSetting(next, oldState, flags)
            throw e
        }
    }
}

@Composable
internal fun LauncherIconSetting() {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    var selected by remember(context) { mutableStateOf(currentLauncher(context)) }
    var failed by remember { mutableStateOf(false) }
    Text("アプリアイコン", style = MaterialTheme.typography.titleMedium)
    Row(Modifier.fillMaxWidth().selectableGroup().padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        for (choice in LauncherIcon.entries) {
            val active = choice == selected
            Row(Modifier.weight(1f).clip(MaterialTheme.shapes.large)
                .background(if (active) colors.secondaryContainer else colors.surfaceContainer)
                .selectable(active, role = Role.RadioButton) {
                    if (!active || failed) {
                        failed = runCatching { changeLauncher(context, choice) }.isFailure
                        selected = currentLauncher(context)
                    }
                }.padding(vertical = 12.dp, horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                Box(Modifier.size(40.dp).clip(CircleShape).background(colorResource(R.color.canvas)),
                    contentAlignment = Alignment.Center) {
                    Image(painterResource(choice.mark), null, Modifier.requiredSize(48.dp))
                }
                Text(choice.title, style = MaterialTheme.typography.labelLarge,
                    color = if (active) colors.onSecondaryContainer else colors.onSurface)
            }
        }
    }
    Text(if (failed) "アイコンを変更できませんでした" else
        "ホーム画面への反映に時間がかかる場合があります。テーマアイコンを使うと、端末の配色が優先されます。",
        style = MaterialTheme.typography.bodySmall, color = if (failed) colors.error else colors.onSurfaceVariant)
}
