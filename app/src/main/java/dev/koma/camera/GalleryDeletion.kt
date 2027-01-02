package dev.koma.camera

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.edit

internal data class DeleteTarget(val shot: Shot, val jpeg: Boolean, val raw: Boolean)

/** Snapshot the exact items before asking for confirmation. A retained source
 * never becomes a target through a pager change or a background save. */
internal class Deletion(private val items: List<Shot>, rawOnly: Boolean = false) {
    val raw = items.filter { it.raw != null }
    val jpegCount = if (rawOnly) 0 else items.count { it.hasJpeg }
    val rawOnly = jpegCount == 0

    fun targets(includeRaw: Boolean): List<DeleteTarget> = items.mapNotNull { shot ->
        val jpeg = !rawOnly && shot.hasJpeg
        val dng = (rawOnly || includeRaw) && shot.raw != null
        if (jpeg || dng) DeleteTarget(shot, jpeg, dng) else null
    }
}

/** Each confirmation gets its own draft. Dismissing it never changes the next default. */
internal class RawDeletionChoice(context: Context, request: Deletion) {
    private val prefs = if (!request.rawOnly && request.raw.isNotEmpty())
        context.getSharedPreferences("library", Context.MODE_PRIVATE) else null
    val available get() = prefs != null
    var checked by mutableStateOf(prefs?.getBoolean("deleteWithRaw", false) == true)

    fun confirm(): Boolean {
        if (prefs == null) return false
        prefs.edit { putBoolean("deleteWithRaw", checked) }
        return checked
    }
}

@Composable
internal fun DeleteDialog(request: Deletion, onDismiss: () -> Unit, onConfirm: (Boolean) -> Unit) {
    val context = LocalContext.current
    val choice = remember(request) { RawDeletionChoice(context, request) }
    val raw = request.raw
    val rawOnly = request.rawOnly
    val size = rawSize(context, raw)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (rawOnly) "RAWだけ削除しますか？" else "写真を削除しますか？") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (rawOnly) {
                    Text("RAW原本 ${raw.size}枚（$size）を完全に削除します。完成JPEGは削除しません。")
                } else {
                    Text("KOMAの完成JPEG ${request.jpegCount}枚を端末から完全に削除します。取り込み元の写真は残ります。")
                    if (choice.available) {
                        Row(Modifier.fillMaxWidth().padding(top = 8.dp)
                            .toggleable(choice.checked, role = Role.Checkbox) { choice.checked = it },
                            verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = choice.checked, onCheckedChange = null)
                            Text("RAW原本 ${raw.size}枚（$size）も削除")
                        }
                    }
                }
                Text("この操作は取り消せません。", Modifier.padding(top = 8.dp))
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(choice.confirm()) }) {
                Text(when {
                    rawOnly -> "RAWだけ削除"
                    choice.checked -> "JPEGとRAWを削除"
                    else -> "JPEGを削除"
                }, color = Peach)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("キャンセル") } }
    )
}
