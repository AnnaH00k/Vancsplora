package tech.hookin.vancsplora.ui

import android.content.Context
import android.content.res.Configuration
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

@Composable
internal actual fun rememberTilt(on: Boolean): State<Offset> {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val tilt = remember { mutableStateOf(Offset.Zero) }
    // On its side the edges would be mixed up, and there is little to see.
    val listens = on && LocalConfiguration.current.orientation != Configuration.ORIENTATION_LANDSCAPE
    DisposableEffect(context, lifecycle, listens) {
        val sensors = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val sensor = sensors?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        if (!listens || sensor == null) {
            tilt.value = Offset.Zero
            return@DisposableEffect onDispose {}
        }
        val listener = object : SensorEventListener {
            private val tilting = Tilting()
            private val turned = FloatArray(9)
            private var last = 0L
            override fun onSensorChanged(event: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(turned, event.values)
                // The last row says where up is. Down is the other way.
                tilt.value = tilting.feel(-turned[6], -turned[7], if (last == 0L) 0f else (event.timestamp - last) / 1e9f)
                last = event.timestamp
            }
            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
        }
        val watcher = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) sensors.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
            if (event == Lifecycle.Event.ON_PAUSE) sensors.unregisterListener(listener)
        }
        lifecycle.addObserver(watcher)
        onDispose { lifecycle.removeObserver(watcher); sensors.unregisterListener(listener); tilt.value = Offset.Zero }
    }
    return tilt
}
