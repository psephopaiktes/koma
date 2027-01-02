package dev.koma.camera

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.*

private data class Inclination(val angle: Float? = null, val offset: Offset? = null)

@Composable
private fun sense(ui: FinderUi, active: Boolean): Inclination {
    val context = LocalContext.current
    val view = LocalView.current
    var tilt by remember { mutableStateOf(Inclination()) }
    DisposableEffect(active, ui.overhead, ui.level) {
        val manager = context.getSystemService(SensorManager::class.java)
        val sensor = manager.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener = object : SensorEventListener {
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            override fun onSensorChanged(event: SensorEvent) {
                val (a,b,z) = event.values
                val (x,y) = when (view.display?.rotation) {
                    android.view.Surface.ROTATION_90 -> -b to a
                    android.view.Surface.ROTATION_180 -> -a to -b
                    android.view.Surface.ROTATION_270 -> b to -a
                    else -> a to b
                }
                val angle = Math.toDegrees(atan2(x, y).toDouble()).toFloat()
                tilt = when {
                    z > 9f && ui.overhead -> Inclination(offset = Offset(x, -y))
                    abs(z) < 8.5f && ui.level && levelVisible(angle, tilt.angle != null) ->
                        Inclination(angle = (angle * 10).roundToInt() / 10f)
                    else -> Inclination()
                }
            }
        }
        tilt = Inclination()
        if (active && (ui.level || ui.overhead) && sensor != null)
            manager.registerListener(listener, sensor, 60_000)
        onDispose { manager.unregisterListener(listener) }
    }
    return tilt
}

private fun Modifier.metering(ui: FinderUi): Modifier = semantics {
    contentDescription = "ファインダー"
    customActions = listOf(
        CustomAccessibilityAction(if (ui.state.locked) "固定を解除" else "中央でAE/AFを固定") {
            ui.focus(Offset(.5f,.5f), true); true
        },
        CustomAccessibilityAction("明るく") { ui.changeEv(1/3f); true },
        CustomAccessibilityAction("暗く") { ui.changeEv(-1/3f); true }
    )
}.pointerInput(ui.ratio, ui.model.look, ui.state.lens) {
    var previousAt = -1_000L
    var previousPos = Offset.Zero
    val slop = viewConfiguration.touchSlop
    val radius = 48.dp.toPx()
    val timeout = viewConfiguration.doubleTapTimeoutMillis
    val evRange = 86.dp.toPx()
    awaitEachGesture {
        val first = awaitFirstDown()
        val frame = frameFor(size.width.toFloat(), size.height.toFloat(), ui.ratio)
        if (ui.quick) {
            ui.quick = false
            first.consume()
            return@awaitEachGesture
        }
        if (!frame.contains(first.position.x, first.position.y)) return@awaitEachGesture
        var pinch = false
        var span = 1f
        var drag = false
        var last = first.position
        while (true) {
            val event = awaitPointerEvent()
            if (event.changes.any { it.isConsumed }) break
            if (event.changes.size > 1) {
                pinch = true
                previousAt = -1_000
                // One deliberate pinch per lens. The pointer handler is keyed by
                // lens, so switching cannot turn the rest of a pinch into a focus tap.
                val factor = event.calculateZoom()
                if (factor.isFinite() && factor > 0f) span *= factor
                if (span >= 1.25f || span <= .8f) {
                    ui.stepLens(if (span > 1f) 1 else -1)
                    span = 1f
                }
                event.changes.forEach { it.consume() }
            }
            val point = event.changes.first()
            if (event.changes.none { it.pressed }) {
                if (!pinch && !drag && frame.contains(point.position.x, point.position.y)) {
                    val double = first.uptimeMillis - previousAt in 1..timeout &&
                        (first.position - previousPos).getDistance() < radius
                    val dest = Offset((point.position.x - frame.left) / frame.width,
                        (point.position.y - frame.top) / frame.height)
                    ui.focus(dest, double)
                    previousPos = first.position
                    previousAt = if (double) -1_000 else point.uptimeMillis
                    point.consume()
                }
                break
            }
            if (pinch) continue
            if (!drag && (point.position - first.position).getDistance() > slop) {
                drag = true
                previousAt = -1_000
                if (ui.target == null) ui.focus(Offset((first.position.x-frame.left)/frame.width,
                    (first.position.y-frame.top)/frame.height), false)
            }
            if (drag) {
                ui.changeEv((last.y - point.position.y) / evRange)
                point.consume()
            }
            last = point.position
        }
    }
}

private fun DrawScope.corners(origin: Offset, width: Float, height: Float, color: Color, side: Float) {
    for (x in listOf(0,1)) for (y in listOf(0,1)) {
        val p = origin + Offset(x * width, y * height)
        drawLine(color, p, p + Offset((1-2*x)*side,0f), 2.dp.toPx())
        drawLine(color, p, p + Offset(0f,(1-2*y)*side), 2.dp.toPx())
    }
}

@Composable
internal fun BoxScope.FinderOverlay(ui: FinderUi, active: Boolean) {
    val tilt = sense(ui, active)
    Canvas(Modifier.fillMaxSize().metering(ui)) {
        val (x,y,w,h) = frameFor(size.width, size.height, ui.ratio)
        val mask = Color.Black.copy(alpha = .46f)
        drawRect(mask, Offset.Zero, Size(size.width, y))
        drawRect(mask, Offset(0f,y+h), Size(size.width, y))
        drawRect(mask, Offset(0f,y), Size(x,h))
        drawRect(mask, Offset(x+w,y), Size(x,h))
        if (ui.grid) {
            for (i in 1..2) {
                val white = Color.White.copy(alpha = .55f)
                drawLine(white, Offset(x + w*i/3,y), Offset(x + w*i/3,y+h), 1.dp.toPx())
                drawLine(white, Offset(x,y + h*i/3), Offset(x+w,y + h*i/3), 1.dp.toPx())
            }
        }
        corners(Offset(x+3,y+3),w-6,h-6,Color.White,19.dp.toPx())
        tilt.angle?.let { angle ->
            val guide = if (abs(angle)<1f) Mint else Color.White
            val span = Offset(44.dp.toPx(),0f)
            drawLine(Color.Black.copy(.5f), center-span, center+span, 3.dp.toPx())
            drawLine(Color.White.copy(.5f), center-span, center+span, 1.dp.toPx())
            rotate(-angle) { drawLine(guide, center-span*.65f, center+span*.65f, 2.dp.toPx(), StrokeCap.Round) }
        }
        tilt.offset?.let { delta ->
            for (p in listOf(center, center+delta*20.dp.toPx())) {
                val color = if (p == center) Color.White else Mint
                val r = 11.dp.toPx()
                drawLine(color, p-Offset(r,0f),p+Offset(r,0f),2.dp.toPx())
                drawLine(color, p-Offset(0f,r),p+Offset(0f,r),2.dp.toPx())
            }
        }
        val faceX = ui.state.faceX
        val faceY = ui.state.faceY
        val focus = ui.target ?: if (faceX != null && faceY != null) Offset(faceX,faceY) else null
        if (focus != null) {
            val radius = 29.dp.toPx()
            val p = Offset(x + w*focus.x, y + h*focus.y)
            val color = if (ui.target == null) Color.White.copy(.8f) else Color(0xffffd073)
            corners(p-Offset(radius,radius),2*radius,2*radius,color,10.dp.toPx())
            if (ui.target != null) {
                val sun = p+Offset((if (focus.x < .78f) 1 else -1)*44.dp.toPx(),
                    -ui.exposure.coerceIn(-3f,3f) * 8.dp.toPx())
                drawCircle(color,4.dp.toPx(),sun)
                repeat(8) {
                    rotate(it*45f, sun) {
                        drawLine(color,sun+Offset(6.dp.toPx(),0f),sun+Offset(9.dp.toPx(),0f),1.5.dp.toPx())
                    }
                }
            }
        }
    }
    if (ui.state.locked) {
        Text("AE/AF 固定  ×", Modifier.align(Alignment.Center).offset(y = (-74).dp)
            .background(Color(0xffffd073),CircleShape).clickable { ui.engine?.unlock(); ui.target = null }
            .padding(vertical = 9.dp,horizontal = 16.dp),color = Color.Black,fontSize = 13.sp)
    }
}
