package dev.koma.camera

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import kotlin.math.pow

internal enum class RingStatus(val label: String) {
    UNKNOWN("未確認"), ABSENT("未検出"), FAILED("接続できません"),
    WAITING("検出済み・回転待ち"), RECEIVED("回転を受信しました")
}

private fun SensorManager.ring(): Sensor? {
    val all = getSensorList(Sensor.TYPE_ALL)
    val exact = all.filter { it.stringType == "xiaomi.sensor.optical_tracking" }
    val candidates = exact.ifEmpty {
        all.filter { it.type == 33171136 || it.name.contains("OPTICALTRACKING", ignoreCase = true) }
    }
    return candidates.firstOrNull { !it.isWakeUpSensor } ?: candidates.firstOrNull()
}

@Composable
internal fun CameraRing(activity: MainActivity, ui: FinderUi, enabled: Boolean) {
    DisposableEffect(activity, enabled, ui.state.lens?.id) {
        if (!enabled) return@DisposableEffect onDispose { }
        val manager = activity.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val motion = RingMotion()
        var live = true
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (!live) return
                val factor = motion.turn(event.values, event.timestamp)
                if (factor != 1f) {
                    ui.ringStatus = RingStatus.RECEIVED
                    ui.zoomBy(if (ui.reverseRing) 1f / factor else factor)
                }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        val status = try {
            val sensor = manager?.ring()
            when {
                sensor == null -> RingStatus.ABSENT
                manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME) -> RingStatus.WAITING
                else -> RingStatus.FAILED
            }
        } catch (_: RuntimeException) {
            RingStatus.FAILED
        }
        if (status != RingStatus.WAITING || ui.ringStatus != RingStatus.RECEIVED) ui.ringStatus = status
        // Some devices forward the wheel as Android input. Never apply both streams.
        if (status != RingStatus.WAITING) activity.rotaryZoom = { steps ->
            if (live && steps.isFinite() && steps != 0f) {
                ui.ringStatus = RingStatus.RECEIVED
                val exponent = steps.coerceIn(-6f, 6f) / 12f
                ui.zoomBy(2f.pow(if (ui.reverseRing) -exponent else exponent))
            }
        }
        onDispose {
            live = false
            activity.rotaryZoom = null
            if (status == RingStatus.WAITING) manager?.unregisterListener(listener)
        }
    }
}
