package com.music.bitchord.ui.perf

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.FrameMetrics
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView

/** A frame that took longer than this is a frame the eye catches, whatever the panel's rate. */
private const val SLOW_FRAME_NANOS = 33_000_000L

/** Three slow frames inside one gesture's worth of drawing is a device out of its depth. */
private const val SLOW_FRAME_LIMIT = 3

/** How long the app keeps its answer lowered once it has seen frames go over. */
private const val RECOVERY_HOLD_MS = 5_000L

/**
 * The app's drawing level, decided once for the whole app:
 *
 * - [DetailLevel.Minimal] while Low Performance is on — the switch means exactly
 *   that, and no surface gets to argue with it;
 * - [DetailLevel.Reduced] while the system's battery saver is on, and for five
 *   seconds after the last time frames were seen going over budget. Measured on
 *   the window's own frame metrics rather than a Choreographer loop, so nothing
 *   is posted while the screen is still and the watch costs nothing at rest;
 * - [DetailLevel.Full] otherwise.
 */
@Composable
fun rememberDetailLevel(lowPerformance: Boolean): DetailLevel {
    if (lowPerformance) return DetailLevel.Minimal
    if (rememberBatterySaver()) return DetailLevel.Reduced
    if (rememberSlowFrames()) return DetailLevel.Reduced
    return DetailLevel.Full
}

@Composable
private fun rememberBatterySaver(): Boolean {
    val context = LocalContext.current
    val power = remember(context) { context.getSystemService(Context.POWER_SERVICE) as? PowerManager }
    var saving by remember(power) { mutableStateOf(power?.isPowerSaveMode == true) }
    DisposableEffect(power) {
        if (power == null) return@DisposableEffect onDispose {}
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                saving = power.isPowerSaveMode
            }
        }
        val filter = IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, filter)
        }
        onDispose {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }
    return saving
}

/**
 * Whether frames have recently taken longer than [SLOW_FRAME_NANOS], three times
 * over. Reported by the window, frame by frame, only while something is being
 * drawn — an idle app posts nothing and is told nothing.
 */
@Composable
private fun rememberSlowFrames(): Boolean {
    val window = rememberWindow()
    var slow by remember(window) { mutableStateOf(false) }
    DisposableEffect(window) {
        if (window == null) return@DisposableEffect onDispose {}
        val handler = Handler(Looper.getMainLooper())
        val reset = Runnable { slow = false }
        var misses = 0
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
            val total = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
            if (total <= SLOW_FRAME_NANOS) return@OnFrameMetricsAvailableListener
            misses++
            if (misses < SLOW_FRAME_LIMIT) return@OnFrameMetricsAvailableListener
            misses = 0
            handler.post {
                slow = true
                handler.removeCallbacks(reset)
                handler.postDelayed(reset, RECOVERY_HOLD_MS)
            }
        }
        window.addOnFrameMetricsAvailableListener(listener, handler)
        onDispose {
            window.removeOnFrameMetricsAvailableListener(listener)
            handler.removeCallbacksAndMessages(null)
        }
    }
    return slow
}

@Composable
private fun rememberWindow(): Window? {
    val view = LocalView.current
    return remember(view) {
        var context = view.context
        while (context is ContextWrapper) {
            if (context is Activity) return@remember context.window
            context = context.baseContext
        }
        null
    }
}
