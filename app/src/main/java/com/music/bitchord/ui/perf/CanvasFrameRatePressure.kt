package com.music.bitchord.ui.perf

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.music.bitchord.ui.player.CanvasPlaybackLimits

/** Half the frames of a 60 fps cover: what a hot or saving phone can spare. */
internal const val PRESSURE_FRAME_RATE = 30

/**
 * The frame-rate ceiling a clip is decoded under, or null when the phone asks for
 * nothing in particular.
 *
 * Every decoded frame of a canvas cover goes through the sleeve's own blend, and
 * for as long as the bottom fade lasts, through an offscreen pass as well — so a
 * 60 fps clip costs about twice what a 30 fps one does, on a panel that is often
 * showing it at 60 anyway. Battery saver means the phone has already decided the
 * power is worth spending elsewhere, and a warming device is the same answer from
 * the other direction; both cut the clip to [PRESSURE_FRAME_RATE].
 */
internal fun pressureFrameRateCeiling(powerSave: Boolean, thermalStatus: Int): Int? =
    if (powerSave || thermalStatus >= PowerManager.THERMAL_STATUS_MODERATE) PRESSURE_FRAME_RATE else null

/**
 * Keeps [CanvasPlaybackLimits.pressureFrameRate] in step with the phone for as
 * long as this composition is on screen.
 */
@Composable
internal fun rememberCanvasFrameRatePressure() {
    val context = LocalContext.current
    val power = remember(context) { context.getSystemService(Context.POWER_SERVICE) as? PowerManager }
    DisposableEffect(power, context) {
        if (power == null) return@DisposableEffect onDispose {}
        fun refresh() {
            CanvasPlaybackLimits.pressureFrameRate =
                pressureFrameRateCeiling(power.isPowerSaveMode, thermalStatusOf(power))
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) = refresh()
        }
        val filter = IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, filter)
        }
        val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            PowerManager.OnThermalStatusChangedListener { refresh() }.also {
                power.addThermalStatusListener(context.mainExecutor, it)
            }
        } else {
            null
        }
        refresh()
        onDispose {
            runCatching { context.unregisterReceiver(receiver) }
            if (thermal != null) runCatching { power.removeThermalStatusListener(thermal) }
            CanvasPlaybackLimits.pressureFrameRate = null
        }
    }
}

/** The system's thermal status; platforms that do not report one are never hot. */
internal fun thermalStatusOf(power: PowerManager): Int =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        power.currentThermalStatus
    } else {
        PowerManager.THERMAL_STATUS_NONE
    }
