package dev.koma.camera

import android.content.Context
import android.hardware.SensorManager
import android.os.Looper
import android.view.KeyEvent
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.ViewModelProvider
import java.time.Duration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.SensorEventBuilder
import org.robolectric.shadows.ShadowSensor
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CameraRingTest {
    @Test fun ringSelectsNativeLensesWhileMountedAndExcludesRotaryFallback() {
        Robolectric.buildActivity(MainActivity::class.java).setup().use {
            val activity = it.get()
            val model = ViewModelProvider(activity)[ShootModel::class.java]
            val main = shadowOf(Looper.getMainLooper())
            repeat(20) {
                if (model.busy) Thread.sleep(50)
                main.idleFor(Duration.ofMillis(100))
            }
            assertFalse(model.busy)
            model.look = Look.CAMERA
            val ui = FinderUi(model).apply {
                reverseRing = false
                val lenses = listOf(Lens("tele", 75), Lens("wide", 14), Lens("primary", 23))
                state = CameraState(lenses = lenses, lens = lenses.last(), ready = true, raw = true)
            }
            val sensors = shadowOf(activity.getSystemService(Context.SENSOR_SERVICE) as SensorManager)
            // Different numeric ID so only the vendor string can identify this sensor.
            val sensor = ShadowSensor.newInstance(65537)
            ReflectionHelpers.setField(sensor, "mStringType", "xiaomi.sensor.optical_tracking")
            sensors.addSensor(sensor)
            fun mount() = ComposeView(activity).apply {
                activity.setContentView(this)
                setContent { CameraRing(activity, ui, enabled = true) }
                main.idleFor(Duration.ofMillis(100))
            }
            val view = mount()
            assertEquals(RingStatus.WAITING, ui.ringStatus)
            assertNull(activity.rotaryZoom)
            val listener = sensors.listeners.single { sensors.hasListener(it, sensor) }
            fun sample(position: Float, time: Long) {
                val event = SensorEventBuilder.newBuilder().setSensor(sensor)
                    .setValues(floatArrayOf(0f, 0f, position)).setTimestamp(time).build()
                sensors.sendSensorEventToListeners(event, sensor)
            }
            sample(4000f, 1L)
            sample(3950f, 2L)
            assertEquals("primary", ui.state.lens?.id)
            assertEquals(RingStatus.RECEIVED, ui.ringStatus)
            sample(3900f, 3L)
            assertEquals("tele", ui.state.lens?.id)
            assertEquals("tele", ui.preferred)
            assertFalse(ui.state.ready)
            assertEquals(1f, ui.recipe().crop)
            main.idleFor(Duration.ofMillis(100))
            sample(4000f, 4L)
            assertEquals("primary", ui.state.lens?.id)
            sample(4100f, 5L)
            sample(4200f, 6L)
            assertEquals("wide", ui.state.lens?.id)
            ui.reverseRing = true
            sample(4300f, 7L)
            assertEquals("primary", ui.state.lens?.id)
            view.disposeComposition()
            assertFalse(sensors.hasListener(listener))
            sample(4400f, 8L)
            assertEquals("primary", ui.state.lens?.id)

            sensors.removeSensor(sensor)
            ui.state = ui.state.copy(ready = true)
            ui.reverseRing = false
            val fallback = mount()
            assertEquals(RingStatus.ABSENT, ui.ringStatus)
            checkNotNull(activity.rotaryZoom)(1f)
            assertEquals("tele", ui.state.lens?.id)
            assertEquals(1f, ui.recipe().crop)
            var shots = 0
            activity.shutter = { shots++ }
            val volume = KeyEvent.KEYCODE_VOLUME_UP
            assertTrue(activity.onKeyDown(volume, KeyEvent(KeyEvent.ACTION_DOWN, volume)))
            assertEquals(1, shots)
            fallback.disposeComposition()
            assertNull(activity.rotaryZoom)
        }
    }
}
