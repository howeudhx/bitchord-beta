package com.music.bitchord.ui.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.exoplayer.ExoPlayer
import com.music.bitchord.playback.AutoMixVisualFeed
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/** The attached Now Playing slots share these two leases. Main only. */
internal object NowPlayingCanvasDecoders {
    private const val MAX_DECODERS = 2
    /** See CanvasArtworkPlayer's DEFERRED_RELEASE_MS: release() blocks main for 40-50ms. */
    private const val DEFERRED_RELEASE_MS = 1_000L
    /** How long a player built ahead of the sheet waits for it to arrive. */
    private const val PREWARM_HOLD_MS = 8_000L
    private val inUse = MutableStateFlow(0)
    private val mainHandler = Handler(Looper.getMainLooper())

    /** The one stopped decoder still being held for the clip it was showing. */
    private var warm: Warm? = null

    private class Warm(val player: ExoPlayer, val url: String?, val task: Runnable)

    suspend fun awaitCapacity() {
        inUse.first { it < MAX_DECODERS }
    }

    /**
     * Builds the player [url] will need before a slot asks for it, parked
     * exactly where [open] looks first: opening the sheet then costs a lookup
     * instead of 40-50ms of ExoPlayer setup on its first frames. Nothing is
     * leased — both slots stay free for the clips on screen — and a clip that
     * never turns up releases it after [PREWARM_HOLD_MS].
     */
    fun prewarm(context: Context, url: String?) {
        if (url == null || inUse.value >= MAX_DECODERS) return
        val previous = warm
        if (previous != null && previous.url == url) {
            // Still the clip that is coming: keep the player, and its seat.
            mainHandler.removeCallbacks(previous.task)
            mainHandler.postDelayed(previous.task, PREWARM_HOLD_MS)
            return
        }
        if (previous != null) {
            mainHandler.removeCallbacks(previous.task)
            mainHandler.post(previous.task)
            warm = null
        }
        val player = runCatching { newCanvasDecoder(context) }.getOrNull() ?: return
        val task = Runnable {
            if (warm?.player === player) warm = null
            releaseCanvasDecoder(player)
        }
        warm = Warm(player, url, task)
        mainHandler.postDelayed(task, PREWARM_HOLD_MS)
    }

    fun open(context: Context, url: String?): Lease? {
        if (inUse.value >= MAX_DECODERS) return null
        // The clip that was closed a moment ago comes back with its own player:
        // a drag of the sheet let go halfway and carried on, or the player shut
        // and opened again. Building one costs the first frame of the move
        // (40-50ms of ExoPlayer setup on main), taking this one back costs a
        // prepare on a player whose surface is already configured.
        val previous = warm
        warm = null
        val reused = previous?.takeIf { url != null && it.url == url }?.player
        if (previous != null) {
            mainHandler.removeCallbacks(previous.task)
            if (reused == null) mainHandler.post(previous.task)
        }
        if (reused != null) {
            inUse.value++
            return Lease(reused, url) { inUse.value-- }
        }
        val player = runCatching { newCanvasDecoder(context) }.getOrNull() ?: return null
        inUse.value++
        return Lease(player, url) { inUse.value-- }
    }

    class Lease(
        val player: ExoPlayer,
        /** The clip it was taken for; a prewarmed player has not been prepared with it yet. */
        private val clipUrl: String?,
        private val returnSlot: () -> Unit,
    ) {
        var closed = false
            private set

        /** Set once the deferred release has run; a surface destroyed after that is not ours to hold. */
        var released = false
            private set

        /**
         * stop() hands the codec back on the player's own thread, so the slot is free
         * straight away. release() joins that thread, which blocked the main thread for
         * 40–50 ms on the reveal's final frames (outgoing promotion) or mid-reveal (a
         * sealed-out standby) and, a second later, under the scroll of the page the
         * player had just left. It now runs later, on the teardown worker.
         */
        fun close(afterRelease: () -> Unit = {}) {
            if (closed) return
            closed = true
            try {
                runCatching { player.stop() }
            } finally {
                returnSlot()
            }
            val task = Runnable {
                if (warm?.player === player) warm = null
                releaseCanvasDecoder(player)
                released = true
                afterRelease()
            }
            // One player is kept past its lease, and only one: any earlier one
            // retires on the spot (the same work its own timer would have done a
            // second later), so a run of opens can no longer leave more than one
            // stopped decoder behind per slot.
            warm?.let { stale ->
                mainHandler.removeCallbacks(stale.task)
                mainHandler.post(stale.task)
            }
            warm = Warm(
                player,
                player.currentMediaItem?.localConfiguration?.uri?.toString() ?: clipUrl,
                task,
            )
            // Deferred so a clip that is coming straight back keeps its decoder warm;
            // the teardown itself runs on the worker, so it no longer has to wait for
            // the mix to stop animating before it can run.
            mainHandler.postDelayed(task, DEFERRED_RELEASE_MS)
        }
    }
}
