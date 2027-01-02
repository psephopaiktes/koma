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
    @Test fun opticalRingZoomsOnlyWhileMountedAndExcludesRotaryFallback() {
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
                state = CameraState(lens = Lens("primary", 23), ready = true)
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
            assertEquals(1f, ui.crop)
            sample(3625f, 2L)
            assertEquals(RingStatus.RECEIVED, ui.ringStatus)
            assertEquals(2f, ui.recipe().crop)
            view.disposeComposition()
            assertFalse(sensors.hasListener(listener))
            sample(3250f, 3L)
            assertEquals(2f, ui.crop)

            sensors.removeSensor(sensor)
            val fallback = mount()
            assertEquals(RingStatus.ABSENT, ui.ringStatus)
            checkNotNull(activity.rotaryZoom)(1f)
            assertTrue(ui.crop > 2f)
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
