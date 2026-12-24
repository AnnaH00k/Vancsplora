package tech.hookin.vancsplora.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreMotion.CMMotionManager
import platform.Foundation.NSOperationQueue

/** iOS stops this by itself while the app is in the background, and asks no question for it: that is only for steps and activities. */
@OptIn(ExperimentalForeignApi::class)
@Composable
internal actual fun rememberTilt(on: Boolean): State<Offset> {
    val tilt = remember { mutableStateOf(Offset.Zero) }
    // On its side the edges would be mixed up, and there is little to see.
    val upright = LocalWindowInfo.current.containerSize.let { it.width < it.height }
    DisposableEffect(on && upright) {
        val motion = CMMotionManager()
        if (!on || !upright || !motion.deviceMotionAvailable) {
            tilt.value = Offset.Zero
            return@DisposableEffect onDispose {}
        }
        val tilting = Tilting()
        var last = 0.0
        motion.deviceMotionUpdateInterval = 1.0 / 60
        motion.startDeviceMotionUpdatesToQueue(NSOperationQueue.mainQueue) { data, _ ->
            data?.let { felt ->
                val at = felt.timestamp
                felt.gravity.useContents { tilt.value = tilting.feel(x.toFloat(), y.toFloat(), if (last == 0.0) 0f else (at - last).toFloat()) }
                last = at
            }
        }
        onDispose { motion.stopDeviceMotionUpdates(); tilt.value = Offset.Zero }
    }
    return tilt
}
