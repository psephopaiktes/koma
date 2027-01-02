package dev.koma.camera

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One camera transaction at a time. Once CameraShot has atomically persisted
 * its inputs, only file names and a frozen recipe wait in the FIFO. The worker
 * belongs to the process so leaving the finder cannot cancel an accepted job.
 * A new process recovers from capture.properties and the committed input names.
 */
internal object CaptureQueue {
    const val LIMIT = 4
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "KomaDevelop").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    // Mutated only on the main thread. Camera acquisition and development are independent.
    var acquiring by mutableStateOf(false)
        private set
    var developing by mutableIntStateOf(0)
        private set
    var revision by mutableIntStateOf(0)
        private set
    private var recovering = false

    fun recover(app: Application, report: (String?, String?) -> Unit) {
        if (recovering) return
        recovering = true
        scope.launch {
            try {
                report(withContext(worker) { Library.recover(app) }, null)
            } catch (e: Exception) {
                report(null, e.message ?: "保存を再試行してください")
            } finally {
                recovering = false
                revision++
            }
        }
    }

    fun take(app: Application, camera: KomaCamera, recipe: Recipe, report: (String?, String?) -> Unit) {
        if (acquiring) return
        if (developing >= LIMIT) {
            report("現像中です。1枚仕上がると次の撮影ができます", null)
            return
        }
        acquiring = true
        scope.launch {
            val dir = try {
                withContext(Dispatchers.IO) { Library.prepare(app, recipe) }
            } catch (e: Exception) {
                acquiring = false
                report(e.message ?: "空き容量を確認してください", null)
                return@launch
            }
            fun completed(result: Result<Source>) {
                val source = result.getOrNull()
                if (source == null) {
                    scope.launch(Dispatchers.IO) { Library.cancel(dir) }
                    acquiring = false
                    report(result.exceptionOrNull()?.message ?: "撮影できませんでした", null)
                    return
                }
                developing++
                acquiring = false
                develop(app, dir, source, recipe, report)
            }
            try { camera.capture(dir, recipe.ev, ::completed) }
            catch (e: Exception) { completed(Result.failure(e)) }
        }
    }

    private fun develop(
        app: Application, dir: File, source: Source, recipe: Recipe, report: (String?, String?) -> Unit
    ) {
        scope.launch {
            try {
                val warning = withContext(worker) { Library.finish(app, dir, source, recipe) }
                report(warning, null)
            } catch (e: Exception) {
                report(null, e.message ?: "写真を保存できませんでした")
            } catch (_: OutOfMemoryError) {
                report(null, "メモリが不足しています。保存を再試行してください")
            } finally {
                developing--
                revision++
            }
        }
    }
}
