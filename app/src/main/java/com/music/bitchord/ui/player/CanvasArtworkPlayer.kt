package com.music.bitchord.ui.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.PixelCopy
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.annotation.RequiresApi
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import com.music.bitchord.ui.graphics.FADE_CURVE_STOPS
import com.music.bitchord.ui.graphics.smootherStep
import com.music.bitchord.ui.perf.CeilingWatchers
import com.music.bitchord.ui.rememberIsForeground
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.music.bitchord.data.Http
import com.music.bitchord.data.canvas.CanvasArtwork
import com.music.bitchord.data.canvas.CanvasCache
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.roundToInt
import java.util.Locale
import java.util.concurrent.Executors

private const val TAG = "CanvasArtworkPlayer"

/**
 * How long a clip gets to paint itself onto a surface it was just handed back
 * before the still art is brought in behind it instead. Long enough to cover a
 * decoder being re-created from cold, short enough that a clip which is never
 * coming back does not sit there as a hole for the length of a glance.
 */
private const val REPAINT_TIMEOUT_MS = 700L

/** How long after a clip leaves the screen its player is released — see its onDispose. */
private const val DEFERRED_RELEASE_MS = 1_000L

private val mainHandler = Handler(Looper.getMainLooper())

/** Whether and when a clip plays on — see the playback gate and [onResumed]. */
private class ResumeGate {
    /** Whether the last pause was for a transition; starts true for the player opening. */
    var heldForTransition = true

    /** Whether the frame on screen is one a caller holds a still of. */
    var holdingStill = false
}

/** What a clip's player needs to leave the screen without blocking it. */
private class Teardown {
    var disposed = false

    /**
     * A surface taken away while the player was closing or collapsing, kept
     * alive rather than handed back to ExoPlayer. Told the surface is gone,
     * ExoPlayer blocks the main thread until the decoder has stopped writing
     * to it, which is the decoder being torn down. Left holding a surface
     * that still exists, it can be stopped and released at leisure, or move
     * onto the next surface it is given; this one is released after either.
     */
    var orphan: SurfaceTexture? = null

    fun releaseOrphan() {
        orphan?.release()
        orphan = null
    }
}

/**
 * The looping video that plays over a track's cover art, sized to fill and
 * clipped by whatever laid it out.
 *
 * A second, deliberately unassuming ExoPlayer: silent, with its audio track
 * switched off entirely so a clip's soundtrack is never even fetched, and no
 * audio attributes — taking focus here would duck the music this is decorating.
 * It follows the transport, so pausing the track stops the sleeve moving too.
 *
 * Nothing is drawn until the first frame arrives, and the fade in from there
 * means a failed or slow clip simply leaves the still art showing rather than
 * flashing a black square over it. [CanvasArtwork.fallbackUrl] gets one try if
 * the first rendition won't decode.
 */
@OptIn(UnstableApi::class)
@Composable
internal fun AndroidCanvasArtworkPlayer(
    canvas: CanvasArtwork,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    contentMode: CanvasContentMode = CanvasContentMode.CROP,
    /** Align a contained portrait clip to the top; other callers retain centered FIT. */
    alignPortraitTop: Boolean = false,
    /** The decoded video's display aspect, or zero until Media3 knows it. */
    onAspectRatioChanged: (Float) -> Unit = {},
    /** The full player bounds required before a portrait hero may reveal its first frame. */
    portraitRevealBounds: IntSize = IntSize.Zero,
    /** Fades a full-player portrait clip away as the existing sleeve collapses. */
    presentationAlpha: () -> Float = { 1f },
    organicReveal: CanvasOrganicReveal? = null,
    /** Fires once the clip has an actual frame on screen, and again if it drops back to none. */
    onRenderedChanged: (Boolean) -> Unit = {},
    /** A single frame off the playing clip, for callers that want to re-tint around it. */
    onFrameCaptured: (ImageBitmap) -> Unit = {},
    /**
     * Keep calling [onFrameCaptured] every so many milliseconds instead of
     * only once — for a caller re-tinting its backdrop off a playing clip,
     * which is worth following as it plays rather than settling on whatever
     * colours its opening frame happened to have. That holds for every
     * source, not just
     * [CanvasSource.SPOTIFY][com.music.bitchord.data.canvas.CanvasSource.SPOTIFY]:
     * a clip is a clip, and one that pans or cuts changes colour under its own
     * still sleeve exactly the same way regardless of who published it. Null
     * when a caller has nothing worth re-tinting off a moving colour at all —
     * re-reading a texture off the GPU costs a frame stall, so this stays
     * opt-in rather than always-on.
     */
    refreshFrameEveryMs: Long? = null,
    /**
     * The longest edge of the bitmap [onFrameCaptured] is handed.
     *
     * This is the whole cost of following a clip. `getBitmap()` with no
     * arguments hands back a copy at the view's own size — full-bleed, so most
     * of a phone screen, five or six megabytes read back off the GPU and
     * allocated afresh on every call. Nobody wants that resolution: the one
     * caller there is averages the frame down to a handful of colours. Asking
     * for a small copy instead makes the readback scale during the blit, which
     * is what turns a refresh from something worth doing every few seconds into
     * something affordable several times a second.
     *
     * 0 for no frames at all: even a small one is read back on the main
     * thread, and a caller with no use for it should not pay that on every
     * fade-in.
     */
    frameCapturePx: Int = FRAME_CAPTURE_PX,
    /**
     * How much of whatever is behind the clip it is currently hiding: 0 while
     * nothing is drawn, ramping to 1 as the first frame fades in, and back down
     * if it drops out again.
     *
     * A caller that stacks a still image under the clip needs this to take that
     * image back out from under it, and cannot get there from
     * [onRenderedChanged] alone — that fires when the fade *starts*. It matters
     * most with [bottomFade]: one gradient over each of two stacked layers
     * leaves the lower one showing through the upper one instead of the backdrop
     * showing through both, so the still art stays half-visible over the clip
     * for as long as it is left lit underneath.
     */
    onCoverChanged: (Float) -> Unit = {},
    /**
     * Share of the clip's height, measured up from its bottom edge, over which
     * it dissolves to nothing — 0 for a hard edge. See [createBottomFade] for why
     * this is a parameter here rather than a mask the caller could draw.
     */
    bottomFade: Float = 0f,
    /** Optional end of the fade in view pixels; defaults to the view's bottom edge. */
    bottomFadeEndPx: Float? = null,
    /**
     * Halts decoding for the length of a caller-driven transition — the sleeve
     * collapsing into the queue or lyrics panel and back — rather than only at
     * the two ends of it. That collapse is driven by the same clock as this
     * clip's own fade, and a decoder left running through it competes with the
     * slide for the same frame budget; the stutter that produced this flag was
     * the decode, not the animation. The clip keeps its last frame on screen
     * while paused, so there is nothing to fade back in once it lifts.
     *
     * Asked rather than passed as a value: a drag of the sheet and a list scroll
     * both flip it, and reading it where it lands (see [pausedNow]) pauses on
     * the frame the gesture starts without recomposing this player — or any
     * screen above it — to carry a boolean.
     */
    pausedForTransition: () -> Boolean = { false },
    /** See [CanvasArtworkPlayer]'s parameter of the same name. */
    resumeDelayMs: Long = 0L,
    startPositionMs: Long = 0L,
    revealInstantly: Boolean = false,
    captureStill: Boolean = false,
    onStillCaptured: (ImageBitmap?, Long) -> Unit = { _, _ -> },
    onResumed: () -> Unit = {},
    nowPlaying: Boolean = false,
) {
    val context = LocalContext.current

    var url by remember(canvas) { mutableStateOf(canvas.url) }
    var rendered by remember(canvas) { mutableStateOf(false) }
    // Aspect of the clip itself. Zero until the decoder reports it, which is
    // also the signal that there is nothing sensible to crop to yet.
    var clipAspect by remember(canvas) { mutableFloatStateOf(0f) }
    var textureView by remember(canvas) { mutableStateOf<TextureView?>(null) }
    // A redraw on the same TextureView can still refer to the failed rendition.
    var lastMediaTimestamp by remember { mutableLongStateOf(0L) }
    var pendingTextureFrame by remember { mutableStateOf<SurfaceTexture?>(null) }
    // Frames are counted rather than flagged, because [rendered] cannot answer
    // the question the repaint below has to ask: "did a frame land on *this*
    // surface", not "has one ever landed".
    var frameTick by remember(canvas) { mutableIntStateOf(0) }
    // Bumped each time the view is handed a surface to replace one that was
    // taken away — which, in practice, means each time the app comes back from
    // off screen. Not bumped for the first surface of all, which arrives with
    // nothing needing doing to it. See the repaint effect below.
    var surfaceGeneration by remember(canvas) { mutableIntStateOf(0) }
    val currentContentMode by rememberUpdatedState(contentMode)
    val currentAlignPortraitTop by rememberUpdatedState(alignPortraitTop)
    val currentPortraitRevealBounds by rememberUpdatedState(portraitRevealBounds)
    val currentPresentationAlpha by rememberUpdatedState(presentationAlpha)
    // Where the pause lands: read on demand (here and in the effects below), so
    // flipping it costs a snapshot read, not a recomposition of the screen. The
    // lambda itself is kept current, so a caller that rebuilds it on every
    // recomposition (they all capture state) still pauses on the latest.
    val pausedSource by rememberUpdatedState(pausedForTransition)
    val pausedNow = remember { derivedStateOf { pausedSource() } }
    val reportAspect by rememberUpdatedState(onAspectRatioChanged)
    val currentStartPositionMs by rememberUpdatedState(startPositionMs)
    val currentResumeDelayMs by rememberUpdatedState(resumeDelayMs)
    val reportResumed by rememberUpdatedState(onResumed)
    val teardown = remember { Teardown() }
    val gate = remember { ResumeGate() }
    // Reused across moves and captures: see [CanvasFrameBuffers].
    val stillBuffers = remember { CanvasFrameBuffers() }
    val frameBuffers = remember { CanvasFrameBuffers() }

    val owned = if (nowPlaying) rememberNowPlayingDecoder(context, teardown, url) else null
    val player = if (nowPlaying) owned?.player else remember { newCanvasDecoder(context) }
    if (player == null) {
        // Only a layout switch gets here, for the one apply pass in which both
        // slots are still leased by the clips on their way out. Nothing is
        // drawn: the still art carries those frames, and the lease arrives as
        // the slot frees — see [rememberNowPlayingDecoder]. Prewarming the
        // player from the bar that opens the sheet is what keeps the opening
        // move out of this branch.
        Box(modifier)
        return
    }

    fun confirmTextureFrame(surface: SurfaceTexture): Boolean {
        if (owned?.closed == true) return false
        val view = textureView ?: return false
        if (nowPlaying && (surface !== view.surfaceTexture || surface.timestamp == lastMediaTimestamp ||
                player.playerError != null || clipAspect <= 0f)
        ) return false
        if (gate.holdingStill && player.playWhenReady) {
            gate.holdingStill = false
            reportResumed()
        }
        if (rendered) return true
        val transformed = view.applyContentTransform(clipAspect, currentContentMode, currentAlignPortraitTop)
        val portrait = currentContentMode == CanvasContentMode.FIT_PORTRAIT && clipAspect > 0f && clipAspect < 1f
        val expected = currentPortraitRevealBounds
        val layoutReady = !portrait ||
            (expected != IntSize.Zero && view.width == expected.width && view.height == expected.height)
        if (!layoutReady || (currentContentMode != CanvasContentMode.CROP && !transformed)) return false
        rendered = true
        frameTick++
        return true
    }

    LaunchedEffect(pendingTextureFrame, url) {
        val surface = pendingTextureFrame ?: return@LaunchedEffect
        // The render thread may latch the buffer after TextureView notifies.
        // Paused clips might not send a second notification.
        withTimeoutOrNull(REPAINT_TIMEOUT_MS) {
            do {
                withFrameMillis { }
            } while (textureView?.surfaceTexture === surface && !confirmTextureFrame(surface))
        }
        pendingTextureFrame = null
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                val width = videoSize.width * videoSize.pixelWidthHeightRatio
                val aspect = if (width.isFinite() && width > 0f && videoSize.height > 0) {
                    width / videoSize.height
                } else 0f
                if (aspect != clipAspect) rendered = false
                clipAspect = aspect
                reportAspect(aspect)
                textureView?.applyContentTransform(clipAspect, currentContentMode, currentAlignPortraitTop)
            }

            override fun onPlayerError(error: PlaybackException) {
                // One retry, at the other rendition. If that is the one that
                // just failed there is nowhere left to go: leave the still
                // art up rather than looping through a broken URL.
                val alternate = canvas.fallbackUrl
                if (nowPlaying) {
                    pendingTextureFrame = null
                    lastMediaTimestamp = textureView?.surfaceTexture?.timestamp ?: 0L
                }
                rendered = false
                if (alternate != null && alternate != url) {
                    url = alternate
                }
            }
        }
        player.addListener(listener)
        onDispose {
            if (owned?.closed != true) player.removeListener(listener)
            teardown.disposed = true
            if (!nowPlaying) {
                // Unmanaged callers retain the deferred teardown. Now Playing
                // holds its decoder lease until release() finishes.
                player.stop()
                mainHandler.postDelayed(
                    {
                        releaseCanvasDecoder(player)
                        teardown.releaseOrphan()
                    },
                    DEFERRED_RELEASE_MS,
                )
            }
        }
    }

    LaunchedEffect(url) {
        if (nowPlaying) lastMediaTimestamp = textureView?.surfaceTexture?.timestamp ?: 0L
        rendered = false
        clipAspect = 0f
        reportAspect(0f)
        val item = MediaItem.Builder().setUri(url)
        mimeTypeOf(url)?.let { item.setMimeType(it) }
        // From where a still of this clip was taken, if there is one, so the
        // first frame painted is that still and takes over from it unseen.
        val startAt = currentStartPositionMs
        gate.holdingStill = startAt > 0L
        if (nowPlaying) {
            runCatching {
                player.setMediaItem(item.build(), startAt)
                player.prepare()
            }.onFailure { rendered = false }
        } else {
            player.setMediaItem(item.build(), startAt)
            player.prepare()
        }
    }

    // Gated on the app being on screen as well as on the caller's own state.
    //
    // This is a video decoder. Left to [isPlaying] alone it goes on decoding
    // frames into a surface nobody can see for as long as the composition is
    // alive — which, with the phone in a pocket and music playing, is the whole
    // album. Worse on a detail page, whose caller passes a constant `true`
    // because "the page is only up while it's being read": true of a page being
    // looked at, not of one left open behind a locked screen.
    //
    // Held inside this component rather than asked of each caller, so no call
    // site can forget it. The player now runs continuously in the foreground
    // regardless of playback state, so coming back from background always has
    // a surface ready and `onRenderedFirstFrame()` fires naturally.
    val foreground = rememberIsForeground()
    // Collected, not keyed: a drag of the sheet flips this twice, and each flip
    // must reach the decoder on the frame it happens rather than after a
    // recomposition of the player and the screen around it.
    LaunchedEffect(foreground) {
        snapshotFlow { pausedNow.value }.collectLatest { paused ->
            val afterTransition = gate.heldForTransition
            gate.heldForTransition = paused
            // Held a moment longer on the way out of a transition, if asked: the
            // player has only just settled, and the clip starting with it reads
            // as part of the movement rather than as the clip.
            val play = foreground && !paused
            if (play && afterTransition && currentResumeDelayMs > 0L) delay(currentResumeDelayMs)
            player.playWhenReady = play
        }
    }

    // The frame on screen, kept for the caller to stand in for the clip while
    // it moves — see [captureStill]. Read off the decoder's own output, not the
    // view: the copy runs on the render thread and leaves this one free.
    val reportStill by rememberUpdatedState(onStillCaptured)
    LaunchedEffect(captureStill) {
        if (!captureStill) return@LaunchedEffect
        // Already holding this frame: the move it was taken for is over or
        // started again, and the clip is still paused, so a second copy is the
        // same picture bought with a full-frame readback and a texture upload
        // in the middle of a drag.
        if (gate.holdingStill) return@LaunchedEffect
        // The pause was asked for this frame and the surface still holds the
        // frame the decoder painted last, so one vsync is enough for it to be
        // the frame copied; a second only kept the still out of the caller's
        // hands for another frame of the drag.
        withFrameMillis { }
        // Nothing on screen to keep — a clip that has only just mounted, its
        // caller still holding the last still. Leave that one standing.
        val view = textureView
        if (!rendered || view == null) return@LaunchedEffect
        val surface = view.surfaceTexture ?: return@LaunchedEffect
        val report = reportStill
        val position = player.currentPosition
        val capturedUrl = url
        val still = view.copyStill(stillBuffers, player.videoSize)
        // Do not assign a copy to a new rendition or a replacement surface.
        if (!isActive || !rendered || url != capturedUrl || view.surfaceTexture !== surface) {
            still?.let(stillBuffers::release)
            return@LaunchedEffect
        }
        if (still != null) {
            stillBuffers.release(still)
            gate.holdingStill = true
        }
        report(still?.asImageBitmap(), position)
    }

    // Repaint onto a surface that has just been handed back. A TextureView's
    // SurfaceTexture does not survive every background/layout transition, and
    // ExoPlayer's old "first frame rendered" callback says nothing about the
    // replacement surface. Keep the still artwork visible while waiting, ask
    // the decoder to paint at its current position, and only hand back to the
    // clip when onSurfaceTextureUpdated confirms real pixels below.
    LaunchedEffect(surfaceGeneration) {
        if (surfaceGeneration == 0) return@LaunchedEffect
        if (!nowPlaying) rendered = false
        val before = frameTick
        if (player.playbackState != Player.STATE_IDLE) {
            player.seekTo(player.currentPosition)
        }
        delay(REPAINT_TIMEOUT_MS)
        if (frameTick == before) {
            rendered = false
        }
    }

    val reportRendered by rememberUpdatedState(onRenderedChanged)
    LaunchedEffect(rendered) {
        reportRendered(rendered)
    }
    val reportFrame by rememberUpdatedState(onFrameCaptured)
    LaunchedEffect(rendered, frameCapturePx) {
        if (!rendered) return@LaunchedEffect
        // Let the surface actually paint the frame that just triggered this
        // before reading it back — grabbing it the instant the callback fires
        // can still catch the previous, empty buffer.
        if (frameCapturePx <= 0) return@LaunchedEffect
        withFrameMillis { }
        val view = textureView ?: return@LaunchedEffect
        view.captureAt(frameBuffers, frameCapturePx, clipAspect)
            ?.let {
                frameBuffers.release(it)
                reportFrame(it.asImageBitmap())
            }
    }

    // The opt-in follow-up to the capture above, for a caller that asked for
    // one — see [refreshFrameEveryMs]. A separate effect rather than a loop
    // folded into the one above: that one is keyed on [rendered] so it fires
    // again on every fade-in, and this one only needs to start once a fade-in
    // has actually happened and then keep going for as long as it holds. Not
    // while the clip holds still, whose next frame would be this one again.
    LaunchedEffect(
        rendered, refreshFrameEveryMs, frameCapturePx, clipAspect, contentMode, alignPortraitTop,
        isPlaying,
    ) {
        val interval = refreshFrameEveryMs ?: return@LaunchedEffect
        if (frameCapturePx <= 0) return@LaunchedEffect
        if (!rendered || !isPlaying) return@LaunchedEffect
        // A clip that has not changed colour has nothing to report. Sixteen
        // pixels of each frame are compared with the last one handed on, and
        // the readback backs off (to four times the interval) while they match,
        // so a still stretch of a clip costs one GPU readback in twelve seconds
        // instead of four. Straight back to the asked-for interval the moment
        // the picture moves.
        var wait = interval
        var lastSignature = 0L
        while (isActive) {
            delay(wait)
            // A clip held for a transition paints no new frame, so its next
            // frame would be this one again. Asked here rather than keyed on,
            // so a move neither restarts this loop nor recomposes for it.
            if (pausedNow.value) continue
            val view = textureView ?: continue
            val frame = view.captureAt(frameBuffers, frameCapturePx, clipAspect)
                ?: continue
            val signature = frame.colourSignature()
            wait = if (signature == lastSignature) (wait * 2).coerceAtMost(interval * 4) else interval
            if (signature != lastSignature) {
                lastSignature = signature
                reportFrame(frame.asImageBitmap())
            }
            frameBuffers.release(frame)
        }
    }

    val alpha by animateFloatAsState(
        targetValue = if (rendered) 1f else 0f,
        animationSpec = if (revealInstantly) snap() else tween(durationMillis = 320),
        label = "canvasAlpha",
    )

    // Published rather than left for the caller to mirror with a second
    // animation off [onRenderedChanged]: one fade, one account of how far along
    // it is. Zeroed on the way out, or a caller would be left holding something
    // hidden behind a clip that is no longer mounted.
    val reportCover by rememberUpdatedState(onCoverChanged)
    // Standby reports readiness, not coverage. Its callers ignore coverage until
    // promotion; do not create a second observer of every reveal sample.
    val reportsCover = organicReveal == null
    LaunchedEffect(reportsCover) {
        if (reportsCover) snapshotFlow { alpha * currentPresentationAlpha() }.collect { reportCover(it) }
    }
    DisposableEffect(Unit) {
        onDispose {
            // The parent owns the still/canvas handoff. Never leave it holding
            // a Success from a player or TextureView that no longer exists.
            reportRendered(false)
            reportCover(0f)
            reportAspect(0f)
        }
    }

    val reducedMotion = if (organicReveal?.allowSpatialMask == true) AppSettings.reduceAnimation.collectAsState() else null
    val systemMotion = if (organicReveal?.allowSpatialMask == true) rememberCoroutineScope().coroutineContext[MotionDurationScale] else null
    AndroidView(
        factory = { viewContext ->
            val texture = TextureView(viewContext).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                // Blend rather than punch a hole: the still sleeve stays
                // visible underneath for the length of the fade.
                isOpaque = false
                if (nowPlaying) setLayerPaint(Paint().apply { this.alpha = 0 }) else this.alpha = 0f
                player.setVideoTextureView(this)
                // setVideoTextureView installs ExoPlayer's own listener, and
                // the player has to keep it — it is how the surface reaches
                // the video renderer at all. So wrap it rather than replace
                // it: everything is passed straight through, and the one
                // callback that matters here is noted on the way past.
                //
                // Asking the lifecycle instead would be simpler and wrong. The
                // surface comes back on the first traversal after the activity
                // is visible, which is *after* ON_RESUME — a repaint fired
                // there lands on the placeholder surface and the real one
                // arrives blank a moment later.
                val delegate = surfaceTextureListener
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    /** Whether the next surface is a replacement for one taken away. */
                    private var replacing = false

                    override fun onSurfaceTextureAvailable(
                        surface: SurfaceTexture,
                        width: Int,
                        height: Int,
                    ) {
                        if (nowPlaying) lastMediaTimestamp = 0L
                        delegate?.onSurfaceTextureAvailable(surface, width, height)
                        // The player has moved onto the new surface, so the
                        // one it was left holding can go.
                        teardown.releaseOrphan()
                        // The first surface needs nothing: prepare() paints it.
                        if (!replacing) return
                        replacing = false
                        surfaceGeneration++
                    }

                    override fun onSurfaceTextureSizeChanged(
                        surface: SurfaceTexture,
                        width: Int,
                        height: Int,
                    ) {
                        delegate?.onSurfaceTextureSizeChanged(surface, width, height)
                        if (currentContentMode == CanvasContentMode.FIT_PORTRAIT && clipAspect in 0f..1f) {
                            rendered = false
                        }
                    }

                    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                        replacing = true
                        // The old buffer is gone now, not when/if ExoPlayer
                        // later reports another first frame. Restore the still
                        // artwork immediately so an empty replacement surface
                        // can never become the only visible artwork layer.
                        rendered = false
                        pendingTextureFrame = null
                        if (owned?.released == true) return true
                        // Going with the player — see [Teardown.orphan].
                        if (pausedNow.value || teardown.disposed) {
                            teardown.orphan = surface
                            return false
                        }
                        return delegate?.onSurfaceTextureDestroyed(surface) ?: true
                    }

                    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
                        delegate?.onSurfaceTextureUpdated(surface)
                        if (!confirmTextureFrame(surface) && nowPlaying && !rendered && owned?.closed != true) {
                            pendingTextureFrame = surface
                        }
                    }
                }
            }
            textureView = texture
            // Wrapped on every API level so there is one view tree to reason
            // about: below API 31 the frame is what draws [bottomFade], and
            // above it the frame is just a box around the texture.
            FadingBottomFrame(viewContext).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                addView(texture)
            }
        },
        update = { frame ->
            val view = frame.getChildAt(0) as TextureView
            val applied = frame.applied
            // Set on the view itself. A Compose alpha layer over a TextureView
            // is not reliably composited, and this is the same fade either way.
            val visibility = if ((nowPlaying && !rendered) ||
                (contentMode == CanvasContentMode.FIT_PORTRAIT && clipAspect <= 0f)
            ) {
                0f
            } else {
                // Called here, in the view's update, so a fade driven by the
                // player's collapse re-runs this block rather than
                // recomposing the player around it.
                alpha * presentationAlpha()
            }
            val progress = organicReveal?.progress?.invoke() ?: 1f
            val outgoingStill = organicReveal?.outgoingStill
            // Only when something they are made of has changed. The fade above
            // re-runs this block on every frame of a collapse or of the player
            // closing into the mini player, and each pass built a fresh matrix,
            // gradient and three RenderEffects for a picture that hadn't
            // moved — and re-setting the effect makes the node rebuild it.
            if (applied.transformDiffers(clipAspect, contentMode, alignPortraitTop, view.width, view.height)) {
                view.applyContentTransform(clipAspect, contentMode, alignPortraitTop)
            }
            // The fade is drawn in the texture's own pixel space, which is not
            // the slot's while [FadingBottomFrame] is holding a surface at its
            // full size and scaling it down. Reading the view size keeps the
            // gradient on the picture instead of on the shrinking box.
            val viewBounds = IntSize(view.width, view.height)
            val masked = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val fadeChanged = applied.fadeDiffers(bottomFade, viewBounds, bottomFadeEndPx)
                if (fadeChanged) frame.updateBottomFade(bottomFade, viewBounds, bottomFadeEndPx)
                val generation = organicReveal?.generation?.takeIf {
                    organicReveal.allowSpatialMask && nowPlaying && visibility > 0f &&
                        reducedMotion?.value != true && systemMotion?.scaleFactor != 0f
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    frame.applyOrganicReveal(view, generation, progress, fadeChanged, outgoingStill)
                } else {
                    if (fadeChanged) view.setRenderEffect(frame.bottomEffect)
                    false
                }
            } else {
                frame.fadeFraction = bottomFade
                frame.fadeEndPx = bottomFadeEndPx
                false
            }
            // Texture paint keeps hidden standby traversable so it can latch a frame.
            // Only readiness/presentation goes here when the shader supplies coverage.
            val opacity = when {
                outgoingStill != null -> if (masked) alpha * outgoingStill.presentationAlpha() else visibility
                masked -> visibility
                else -> visibility * progress
            }
            if (nowPlaying) frame.setTextureOpacity(view, opacity) else view.alpha = opacity
        },
        modifier = modifier,
    )
}

/**
 * Three bitmaps of one size, taken in turn.
 *
 * A picture a copy hands to a caller is theirs to keep drawing — the sleeve
 * draws the still of the frame it was given, and the backdrop mesh keeps the
 * frame it was built from — so a copy never writes into a bitmap it handed out
 * recently. It takes the slot that has been resting the longest: three slots
 * mean a picture stays intact through two whole captures after the one that
 * produced it, which is longer than any holder in this player keeps one.
 * After the first three copies of a size nothing is allocated, where a still
 * per move and a frame every few seconds were each a fresh 8 MB bitmap and a
 * fresh collector run.
 *
 * A size that differs (one pixel between two renditions is enough) is replaced
 * rather than reused, and a slot of the wrong size is simply dropped: the
 * allocation is the thing being avoided, not the buffer count.
 */
private class CanvasFrameBuffers(private val slots: BufferSlots = BufferSlots()) {

    fun take(width: Int, height: Int): Bitmap {
        val slot = slots.take()
        val held = if (slot >= 0) slotBitmaps[slot].also { slotBitmaps[slot] = null } else null
        val bitmap = if (held != null && held.width == width && held.height == height && !held.isRecycled) {
            held
        } else {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        }
        if (slot >= 0) taken[slot] = bitmap
        return bitmap
    }

    /** Done with [bitmap]: its slot is free again for a later copy. */
    fun release(bitmap: Bitmap) {
        val slot = taken.indexOfFirst { it === bitmap }
        if (slot < 0) return
        taken[slot] = null
        slotBitmaps[slot] = if (bitmap.isRecycled) null else bitmap
        slots.giveBack(slot)
    }

    private val slotBitmaps = arrayOfNulls<Bitmap>(slots.size)
    private val taken = arrayOfNulls<Bitmap>(slots.size)
}

/**
 * Which slot a copy writes into next: round robin over [size] slots, never one
 * handed out within the last `size - 1` picks. Kept apart from the bitmaps so
 * the rule can be tested without one.
 */
internal class BufferSlots(val size: Int = 3) {
    private val free = ArrayDeque((0 until size).toList())

    /** The next slot to write into, or -1 when every slot is out. */
    fun take(): Int = if (free.isEmpty()) -1 else free.removeFirst()

    fun giveBack(slot: Int) {
        if (slot < 0 || slot >= size || free.contains(slot)) return
        free.addLast(slot)
    }
}

/**
 * A frame off the clip, no bigger than [maxPx] on its longest edge — see
 * [CanvasArtworkPlayer]'s `frameCapturePx`.
 *
 * Copied off the decoder's own buffer with [PixelCopy], which does the work on
 * the render thread: `getBitmap` waits at the GPU from the main thread for one
 * frame, every few seconds, for a picture nobody is shown. Reading the buffer
 * rather than the drawn view also means there is nothing to correct for: the
 * view's transform, its letterbox margins and its display-only fade never reach
 * this, so the clip's own shape comes back with no crop to take afterwards.
 * Nothing downstream draws this, but everything downstream *averages* it, and
 * squashing one axis would quietly reweight which part of the frame each
 * average is mostly made of.
 *
 * Null whenever the view has no frame to give — its surface has gone, or the
 * copy failed. A caller that gets null should keep what it already had; the next
 * tick will have one.
 */
private suspend fun TextureView.captureAt(
    buffers: CanvasFrameBuffers,
    maxPx: Int,
    clipAspect: Float,
): Bitmap? {
    val texture = surfaceTexture ?: return null
    val aspect = clipAspect.takeIf { it.isFinite() && it > 0f }
        ?: (width.toFloat() / height)
    if (!aspect.isFinite() || aspect <= 0f) return null
    val longEdge = maxPx.coerceAtLeast(1)
    val frameWidth = if (aspect >= 1f) longEdge else (longEdge * aspect).roundToInt().coerceAtLeast(1)
    val frameHeight = if (aspect >= 1f) (longEdge / aspect).roundToInt().coerceAtLeast(1) else longEdge
    val frame = buffers.take(frameWidth, frameHeight)
    val result = suspendCancellableCoroutine<Int> { continuation ->
        val surface = Surface(texture)
        try {
            PixelCopy.request(
                surface,
                frame,
                { code ->
                    // The request may still be using both objects after cancellation.
                    surface.release()
                    if (continuation.isActive) continuation.resume(code) else buffers.release(frame)
                },
                mainHandler,
            )
        } catch (_: IllegalArgumentException) {
            surface.release()
            continuation.resume(PixelCopy.ERROR_SOURCE_INVALID)
        }
    }
    if (result == PixelCopy.SUCCESS) return frame
    buffers.release(frame)
    return null
}

/**
 * The clip's current frame at the size it is shown, for a caller to draw in
 * its place — see [AndroidCanvasArtworkPlayer]'s `captureStill`.
 *
 * Copied asynchronously off the decoder's last buffer with [PixelCopy]. It comes back
 * as the picture itself: no view transform, no transparent margins, the
 * clip's own shape, for the caller to crop exactly as the view does.
 */
private suspend fun TextureView.copyStill(buffers: CanvasFrameBuffers, video: VideoSize): Bitmap? {
    val texture = surfaceTexture ?: return null
    val videoWidth = (video.width * video.pixelWidthHeightRatio).roundToInt()
    val videoHeight = video.height
    if (videoWidth <= 0 || videoHeight <= 0 || width <= 0 || height <= 0) return null
    // No bigger than the screen shows it. The still stands in for the sleeve,
    // which draws the whole picture inside the view's own bounds, so fitting
    // both axes is the size actually asked for; covering the view instead kept
    // a fifth more pixels on a 1440p clip than any of them ever fill.
    val scale = minOf(
        1f,
        width.toFloat() / videoWidth,
        height.toFloat() / videoHeight,
    )
    val bitmap = buffers.take(
        (videoWidth * scale).roundToInt().coerceAtLeast(1),
        (videoHeight * scale).roundToInt().coerceAtLeast(1),
    )
    val result = suspendCancellableCoroutine<Int> { continuation ->
        val surface = Surface(texture)
        try {
            PixelCopy.request(
                surface,
                bitmap,
                { result ->
                    // The request may still be using both objects after cancellation.
                    surface.release()
                    if (continuation.isActive) continuation.resume(result) else buffers.release(bitmap)
                },
                mainHandler,
            )
        } catch (_: IllegalArgumentException) {
            surface.release()
            continuation.resume(PixelCopy.ERROR_SOURCE_INVALID)
        }
    }
    if (result == PixelCopy.SUCCESS) return bitmap
    // Nothing to read back with. The paused clip's own last frame is still on
    // screen underneath, so a failed copy costs the caller only the chance to
    // stop drawing for the length of the move — never a reason to run a
    // full-size GPU readback on the main thread at the exact moment a drag
    // begins, which is what falling back to [captureAt] here did.
    Log.w(TAG, "still copy failed ($result), keeping the paused frame")
    buffers.release(bitmap)
    return null
}

/**
 * Big enough that averaging it is stable, small enough that reading it back off
 * the GPU is not an event. Every consumer reduces this to a handful of colours.
 */
private const val FRAME_CAPTURE_PX = 128

/**
 * What a captured frame looks like, cheaply: sixteen pixels on a grid, no
 * allocation — enough to tell "the same picture" from "the clip moved" without
 * hashing the whole bitmap.
 */
private fun Bitmap.colourSignature(): Long {
    if (width <= 0 || height <= 0) return 0L
    var hash = 17L
    for (row in 0 until 4) {
        for (column in 0 until 4) {
            hash = hash * 31 + getPixel(width * (2 * column + 1) / 8, height * (2 * row + 1) / 8)
        }
    }
    return hash
}

/**
 * A TextureView stretches its content to its own bounds. Compensate with a
 * transform: cover by default, or contain for a portrait clip when the hero
 * explicitly requests it. An unknown size clears the old transform.
 */
private fun TextureView.applyContentTransform(
    clipAspect: Float,
    contentMode: CanvasContentMode,
    alignPortraitTop: Boolean,
): Boolean {
    val bounds = IntSize(width, height)
    if (bounds.width <= 0 || bounds.height <= 0 || !clipAspect.isFinite() || clipAspect <= 0f) {
        setTransform(Matrix())
        return false
    }
    val viewAspect = bounds.width.toFloat() / bounds.height
    val pivotX = bounds.width / 2f
    val pivotY = if (alignPortraitTop && contentMode == CanvasContentMode.FIT_PORTRAIT && clipAspect < 1f) {
        0f
    } else bounds.height / 2f
    val matrix = Matrix().apply {
        val fit = contentMode == CanvasContentMode.FIT_PORTRAIT && clipAspect < 1f
        if (fit && clipAspect > viewAspect) {
            setScale(1f, viewAspect / clipAspect, pivotX, pivotY)
        } else if (fit) {
            setScale(clipAspect / viewAspect, 1f, pivotX, pivotY)
        } else if (clipAspect > viewAspect) {
            setScale(clipAspect / viewAspect, 1f, pivotX, pivotY)
        } else {
            setScale(1f, viewAspect / clipAspect, pivotX, pivotY)
        }
    }
    setTransform(matrix)
    return true
}

/**
 * Dissolves the clip's bottom edge into whatever is behind it.
 *
 * Done here, on the view's own RenderNode, rather than with a DstIn mask in the
 * caller's draw scope: a TextureView's frames are composited from its surface
 * and a Compose blend drawn over the node simply doesn't reach them — the mask
 * lands on the layer around the video and leaves the video's own hard edge
 * exactly where it was.
 *
 * [RenderEffect] is API 31+; below that [FadingBottomFrame] does the same job
 * the older way, with a saveLayer and a Porter-Duff mask.
 */
@RequiresApi(Build.VERSION_CODES.S)
private fun createBottomFade(fraction: Float, bounds: IntSize, endPx: Float?): LinearGradient? {
    val endY = endPx?.coerceIn(0f, bounds.height.toFloat()) ?: bounds.height.toFloat()
    if (fraction <= 0.001f || endY <= 0f) return null
    // Along smootherstep, as the still sleeve's banner dissolves, so the clip
    // and a still of it standing in for it end the same way.
    return LinearGradient(
        0f,
        endY * (1f - fraction.coerceAtMost(1f)),
        0f,
        endY,
        IntArray(FADE_CURVE_STOPS + 1) { i ->
            android.graphics.Color.argb(1f - smootherStep(i / FADE_CURVE_STOPS.toFloat()), 0f, 0f, 0f)
        },
        FloatArray(FADE_CURVE_STOPS + 1) { i -> i / FADE_CURVE_STOPS.toFloat() },
        Shader.TileMode.CLAMP,
    )
}

/**
 * The same dissolve [createBottomFade] gets from a gradient, in one render pass.
 *
 * The gradient path composites a clip through three effects — an offset of its
 * own content, the shader, then a DST_IN blend — so every frame of a clip with
 * a fade over it paid three full-size passes on the GPU. A runtime shader
 * multiplies the frame by the same alpha ramp inside one. Null when the device
 * cannot run it (runtime shaders are API 33+) or the shader does not compile,
 * and the caller keeps the three-effect chain.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun mergedFadeEffect(
    shader: RuntimeShader,
    fraction: Float,
    bounds: IntSize,
    endPx: Float?,
    alpha: Float,
): RenderEffect? = runCatching {
    val endY = endPx?.coerceIn(0f, bounds.height.toFloat()) ?: bounds.height.toFloat()
    if (fraction <= 0.001f || endY <= 0f) return null
    val startY = endY * (1f - fraction.coerceAtMost(1f))
    shader.setFloatUniform("fadeStart", startY)
    shader.setFloatUniform("fadeEnd", maxOf(endY, startY + 1f))
    shader.setFloatUniform("contentAlpha", alpha.coerceIn(0f, 1f))
    RenderEffect.createRuntimeShaderEffect(shader, "content")
}.getOrNull()

/** Smootherstep on alpha, premultiplied — the ramp [createBottomFade] builds stop by stop. */
private const val BOTTOM_FADE_AGSL = """
    uniform shader content;
    uniform float fadeStart;
    uniform float fadeEnd;
    uniform float contentAlpha;
    half4 main(float2 p) {
        half4 frame = content.eval(p);
        float t = clamp((p.y - fadeStart) / (fadeEnd - fadeStart), 0.0, 1.0);
        float smooth = t * t * t * (t * (t * 6.0 - 15.0) + 10.0);
        return frame * (1.0 - smooth) * contentAlpha;
    }
"""

/**
 * The pre-[Build.VERSION_CODES.S] bottom fade: the same dissolve
 * [createBottomFade] gets from a [RenderEffect], done the way it was done before
 * there was one.
 *
 * Draw the child into an offscreen layer, paint a gradient over that layer with
 * [PorterDuff.Mode.DST_IN], then compose the result down. Because the layer is
 * this group's — not the TextureView's own node — the video frames are inside it
 * by the time the mask lands, which is exactly what a Compose blend over the
 * texture cannot achieve.
 *
 * It costs a full-screen offscreen buffer per frame, so it stays off entirely
 * while [fadeFraction] is zero: with no fade asked for this is a plain
 * FrameLayout and `dispatchDraw` takes the ordinary path.
 */
/**
 * What the update block last applied to the clip's view, so it re-applies a
 * transform or a fade only when one of its inputs has actually changed.
 */
private class AppliedLook {
    private var aspect = Float.NaN
    private var mode: CanvasContentMode? = null
    private var alignTop = false
    private var width = -1
    private var height = -1

    private var fade = Float.NaN
    private var fadeBounds = IntSize(-1, -1)
    private var fadeEnd: Float? = Float.NaN

    fun transformDiffers(
        clipAspect: Float,
        contentMode: CanvasContentMode,
        alignPortraitTop: Boolean,
        viewWidth: Int,
        viewHeight: Int,
    ): Boolean {
        if (clipAspect == aspect && contentMode == mode && alignPortraitTop == alignTop &&
            viewWidth == width && viewHeight == height
        ) return false
        aspect = clipAspect
        mode = contentMode
        alignTop = alignPortraitTop
        width = viewWidth
        height = viewHeight
        return true
    }

    fun fadeDiffers(fraction: Float, bounds: IntSize, endPx: Float?): Boolean {
        if (fraction == fade && bounds == fadeBounds && endPx == fadeEnd) return false
        fade = fraction
        fadeBounds = bounds
        fadeEnd = endPx
        return true
    }
}

private class FadingBottomFrame(context: Context) : FrameLayout(context) {
    /** See [AppliedLook]. */
    val applied = AppliedLook()
    private var bottomShader: LinearGradient? = null
    var bottomEffect: RenderEffect? = null
        private set
    /**
     * The one-pass shader the fade and the clip's own alpha are drawn with
     * (API 33+), kept for the life of this frame: its first draw is where Skia
     * compiles it, and a fresh one per fade update meant compiling it again in
     * the middle of the move that asked for it.
     */
    private var fadeShader: RuntimeShader? = null
    /** The alpha last folded into [fadeShader], as 0..255. */
    private var fadeShaderAlpha = -1
    private var textureOpacity = 0
    // One paint for every fade: a fresh one per moving frame is garbage on the
    // exact frames the eye is on.
    private val texturePaint = Paint()
    private var reveal: LiveAutoMixMask? = null
    private var revealFailed = false
    private var revealProgress = 0f
    private var revealBounds = IntSize.Zero
    private var revealGeneration: Long? = null
    private var outgoingMask: OutgoingStillRevealMask? = null
    private var outgoingMaskFailed = false
    private var stillBounds = IntSize.Zero
    private var stillFraction = 0f
    private var stillShader: LinearGradient? = null
    private var outgoingEffectApplied = false

    /**
     * The size the texture is actually laid out at, which is the slot's own size
     * except while the slot shrinks at the same shape — see [onMeasure].
     *
     * A TextureView re-allocates its layer whenever it is laid out at a new size.
     * The sleeve shrinks for the whole of the collapse into the queue or the
     * lyrics, so a clip was doing that on every frame of the move — the one thing
     * it does that its still cover does not, and the reason a video sleeve
     * stutters where a picture slides. Held at the size the move started from,
     * the surface is allocated once and the move costs a scale on the view.
     */
    private var surfaceWidth = 0
    private var surfaceHeight = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val slotWidth = measuredWidth
        val slotHeight = measuredHeight
        if (slotWidth <= 0 || slotHeight <= 0) return
        // Only while the slot keeps its shape: the sleeve is a square and stays
        // one as it shrinks, so scaling the held surface down is the same
        // picture. The full-bleed banner grows a different rectangle every frame
        // of its reveal, and holding a surface across a change of shape would
        // stretch the video, so there it is re-laid out as before.
        val surfaceAspect = if (surfaceHeight > 0) surfaceWidth.toFloat() / surfaceHeight else 0f
        val sameShape = surfaceAspect > 0f &&
            abs(slotWidth.toFloat() / slotHeight - surfaceAspect) <= 0.01f
        if (!sameShape || slotWidth >= surfaceWidth || slotHeight >= surfaceHeight) {
            surfaceWidth = slotWidth
            surfaceHeight = slotHeight
        }
        val child = getChildAt(0) ?: return
        if (child.measuredWidth != surfaceWidth || child.measuredHeight != surfaceHeight) {
            child.measure(
                MeasureSpec.makeMeasureSpec(surfaceWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(surfaceHeight, MeasureSpec.EXACTLY),
            )
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val child = getChildAt(0) ?: return
        val childWidth = maxOf(child.measuredWidth, width)
        val childHeight = maxOf(child.measuredHeight, height)
        child.layout(0, 0, childWidth, childHeight)
        // Positioned and scaled from the top left, so the picture that is on
        // screen when the move starts is the picture in the small sleeve.
        child.pivotX = 0f
        child.pivotY = 0f
        child.scaleX = if (childWidth > 0) width.toFloat() / childWidth else 1f
        child.scaleY = if (childHeight > 0) height.toFloat() / childHeight else 1f
    }

    @RequiresApi(Build.VERSION_CODES.S)
    fun updateBottomFade(fraction: Float, bounds: IntSize, endPx: Float?) {
        bottomShader = createBottomFade(fraction, bounds, endPx)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val shader = fadeShader ?: runCatching { RuntimeShader(BOTTOM_FADE_AGSL) }.getOrNull()
            if (shader != null) {
                fadeShader = shader
                val merged = mergedFadeEffect(shader, fraction, bounds, endPx, textureOpacity / 255f)
                if (merged != null) {
                    bottomEffect = merged
                    fadeShaderAlpha = textureOpacity
                    return
                }
            }
        }
        fadeShader = null
        bottomEffect = bottomShader?.let { shader ->
            RenderEffect.createBlendModeEffect(
                RenderEffect.createOffsetEffect(0f, 0f), // This node's own content.
                RenderEffect.createShaderEffect(shader),
                BlendMode.DST_IN,
            )
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun applyOrganicReveal(
        view: TextureView,
        generation: Long?,
        progress: Float,
        fadeChanged: Boolean,
        outgoingStill: CanvasStillRevealTarget?,
    ): Boolean {
        val bounds = IntSize(view.width, view.height)
        if (generation == null || !view.isHardwareAccelerated || !(progress > 0f && progress < 1f) ||
            bounds.width <= 0 || bounds.height <= 0
        ) {
            restoreBottomEffect(view, fadeChanged)
            return false
        }
        if (outgoingStill != null) {
            if (outgoingMaskFailed || !stillRevealMaskAvailable() || outgoingStill.bounds.width != bounds.width ||
                outgoingStill.bounds.height !in 1..bounds.height
            ) {
                restoreBottomEffect(view, fadeChanged)
                return false
            }
            val stillChanged = stillBounds != outgoingStill.bounds || stillFraction != outgoingStill.bottomFade
            if (stillChanged) {
                stillBounds = outgoingStill.bounds
                stillFraction = outgoingStill.bottomFade
                stillShader = createBottomFade(stillFraction, stillBounds, null)
            }
            val feather = stillShader
            if (feather == null) {
                restoreBottomEffect(view, fadeChanged)
                return false
            }
            if (!fadeChanged && !stillChanged && outgoingEffectApplied &&
                progress == revealProgress && bounds == revealBounds && generation == revealGeneration
            ) return true
            return runCatching {
                val mask = outgoingMask ?: OutgoingStillRevealMask().also { outgoingMask = it }
                view.setRenderEffect(
                    mask.effect(stillBounds.width.toFloat(), stillBounds.height.toFloat(), progress, generation, bottomShader, feather),
                )
                outgoingEffectApplied = true
                revealProgress = progress
                revealBounds = bounds
                revealGeneration = generation
                true
            }.getOrElse {
                outgoingMaskFailed = true
                restoreBottomEffect(view, fadeChanged)
                false
            }
        }
        if (revealFailed) {
            restoreBottomEffect(view, fadeChanged)
            return false
        }
        if (!fadeChanged && !outgoingEffectApplied && progress == revealProgress &&
            bounds == revealBounds && generation == revealGeneration
        ) return true
        return runCatching {
            val mask = reveal ?: LiveAutoMixMask().also { reveal = it }
            // Bind to the RenderNode that records drawTextureLayer, preserving its
            // existing bottom gradient without an intermediate image filter.
            view.setRenderEffect(mask.effect(bounds.width.toFloat(), bounds.height.toFloat(), progress, generation, bottomShader))
            outgoingEffectApplied = false
            revealProgress = progress
            revealBounds = bounds
            revealGeneration = generation
            true
        }.getOrElse {
            revealFailed = true
            restoreBottomEffect(view, fadeChanged)
            false
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun restoreBottomEffect(view: TextureView, fadeChanged: Boolean) {
        if (revealProgress == 0f && !fadeChanged) return
        view.setRenderEffect(bottomEffect)
        revealProgress = 0f
        outgoingEffectApplied = false
    }

    fun setTextureOpacity(view: TextureView, opacity: Float) {
        val alpha = (opacity.coerceIn(0f, 1f) * 255).roundToInt()
        if (alpha == textureOpacity) return
        textureOpacity = alpha
        // At zero there is nothing to see, and a clip still in the view's draw
        // is still composited on every frame the sheet moves — the whole of a
        // swipe-down, a dock trip, a close — for a picture nobody can look at.
        // The sleeve draws the held frame in its place, so the clip stands down:
        // INVISIBLE, not GONE, which keeps the SurfaceTexture attached and its
        // last frame there for the moment it is asked to show again.
        val want = if (alpha == 0) View.INVISIBLE else View.VISIBLE
        if (view.visibility != want) view.visibility = want
        // Where this frame already draws its fade with its own shader, the
        // alpha rides in that same pass. A layer paint would put the whole
        // full-size texture through an offscreen layer on every frame of the
        // move, on top of an effect chain that is already one draw.
        val shader = fadeShader
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shader != null &&
            revealProgress == 0f && view.isHardwareAccelerated && foldAlphaIntoFade(view, shader, alpha)
        ) {
            view.setLayerPaint(null)
            return
        }
        texturePaint.alpha = alpha
        view.setLayerPaint(if (alpha == 0 || alpha == 255) null else texturePaint)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun foldAlphaIntoFade(view: TextureView, shader: RuntimeShader, alpha: Int): Boolean {
        if (fadeShaderAlpha != alpha) {
            fadeShaderAlpha = alpha
            shader.setFloatUniform("contentAlpha", alpha / 255f)
            // A new effect rather than the same object, so the node draws again
            // with the uniform it now carries instead of the one it was built
            // with.
            bottomEffect = RenderEffect.createRuntimeShaderEffect(shader, "content")
        }
        // Put back whenever it is asked for: a reveal mask may have taken the
        // node in the meantime, and a stale alpha is a clip at the wrong
        // opacity until it moves again.
        view.setRenderEffect(bottomEffect ?: return false)
        return true
    }

    /** Share of the height, from the bottom, over which the child dissolves. */
    var fadeFraction: Float = 0f
        set(value) {
            val clamped = value.coerceIn(0f, 1f)
            if (clamped == field) return
            field = clamped
            // A software layer would defeat the point — the texture has to stay
            // hardware-composited — so this is only ever the invalidate.
            gradient = null
            invalidate()
        }
    /** Optional video bottom in this frame's pixels; null retains the historical view bottom. */
    var fadeEndPx: Float? = null
        set(value) {
            if (value == field) return
            field = value
            gradient = null
            invalidate()
        }

    private val maskPaint = Paint().apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
    private var gradient: LinearGradient? = null
    private var gradientHeight = 0

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        gradient = null
    }

    override fun dispatchDraw(canvas: Canvas) {
        val fade = fadeFraction
        val endY = fadeEndPx?.coerceIn(0f, height.toFloat()) ?: height.toFloat()
        if (fade <= 0.001f || endY <= 0f) {
            super.dispatchDraw(canvas)
            return
        }
        // Along smootherstep, the same dissolve the still artwork's banner uses,
        // so neither end of it shows as a line across the video.
        val shader = gradient?.takeIf { gradientHeight == height } ?: LinearGradient(
            0f,
            endY * (1f - fade),
            0f,
            endY,
            IntArray(FADE_CURVE_STOPS + 1) { i ->
                android.graphics.Color.argb(1f - smootherStep(i / FADE_CURVE_STOPS.toFloat()), 0f, 0f, 0f)
            },
            FloatArray(FADE_CURVE_STOPS + 1) { i -> i / FADE_CURVE_STOPS.toFloat() },
            Shader.TileMode.CLAMP,
        ).also {
            gradient = it
            gradientHeight = height
        }
        maskPaint.shader = shader
        val layer = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
        super.dispatchDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), maskPaint)
        canvas.restoreToCount(layer)
    }
}

/**
 * Apple serves HLS, Tidal and the community index serve MP4. Naming the type
 * saves ExoPlayer a sniff, and an unrecognised URL is left for it to work out.
 */
internal fun mimeTypeOf(url: String): String? {
    val path = url.substringBefore('?').lowercase(Locale.ROOT)
    return when {
        path.endsWith(".m3u8") -> MimeTypes.APPLICATION_M3U8
        path.endsWith(".mp4") -> MimeTypes.VIDEO_MP4
        else -> null
    }
}

/**
 * The frame rates a manifest actually offers, for the one log line that explains
 * why a ceiling was dropped instead of leaving the sleeve blank.
 */
private fun videoFrameRates(tracks: Tracks): String = tracks.groups
    .filter { it.type == C.TRACK_TYPE_VIDEO }
    .flatMap { group -> (0 until group.length).map { group.getTrackFormat(it).frameRate } }
    .filter { it > 0f }
    .distinct()
    .sorted()
    .joinToString(", ") { it.roundToInt().toString() }

/**
 * Tear a stopped decoder down away from the UI thread.
 *
 * `release()` joins the decoder's playback thread, which costs the caller 40–50 ms
 * — three dropped frames at 60 Hz. It went off a one-second timer after a clip left
 * the screen, which is exactly when the page underneath is being scrolled, so the
 * stall landed on a moving list. By then the player is stopped, its listeners are
 * gone and nothing reads it again: the teardown is native cleanup, and a worker can
 * take it. release() only warns when it is called off its application thread; if it
 * ever refuses, the release is retried on main so no decoder is leaked.
 */
private val decoderTeardown = Executors.newSingleThreadExecutor { task ->
    Thread(task, "canvas-decoder-teardown").apply { isDaemon = true }
}

internal fun releaseCanvasDecoder(player: ExoPlayer) {
    // Dropped before the teardown, so a ceiling that moves afterwards does not
    // reach a player that is already gone.
    CanvasPlaybackLimits.unwatch(player)
    decoderTeardown.execute {
        if (runCatching { player.release() }.isFailure) {
            Handler(Looper.getMainLooper()).post { runCatching { player.release() } }
        }
    }
}

/** Shared by the displayed clip and the AutoMix standby; silent and no audio focus. */
internal fun newCanvasDecoder(context: Context): ExoPlayer {
    // A square sleeve cannot show more pixels than the screen's shorter side, so
    // a 1440p or 4K cover is decoded whole and then squeezed into 300dp. The
    // quarter again is slack: it leaves an ordinary 1080p clip alone and still
    // cuts the renditions that cost the most. A single-rendition source above
    // the ceiling keeps its picture — see the listener below.
    val shorterScreenSide = context.resources.displayMetrics.let { minOf(it.widthPixels, it.heightPixels) }
    val sleeveCeilingPx = (shorterScreenSide * 5 / 4).coerceAtLeast(720)
    val player = ExoPlayer.Builder(context)
        .setMediaSourceFactory(
            DefaultMediaSourceFactory(CanvasCache.dataSourceFactory(OkHttpDataSource.Factory(Http.client))),
        )
        .build()
    try {
        player.volume = 0f
        player.repeatMode = Player.REPEAT_MODE_ONE
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
            .setMaxVideoSize(sleeveCeilingPx, sleeveCeilingPx)
            .apply { CanvasPlaybackLimits.effectiveMaxFrameRate?.let(::setMaxVideoFrameRate) }
            .build()
        val ceilingListener = CanvasCeilingListener(player)
        player.addListener(ceilingListener)
        CanvasPlaybackLimits.watch(player, ceilingListener::ceilingChanged)
        return player
    } catch (e: Exception) {
        runCatching { player.release() }
        throw e
    }
}

@Composable
private fun rememberNowPlayingDecoder(
    context: Context,
    teardown: Teardown,
    url: String?,
): NowPlayingCanvasDecoders.Lease? {
    // Leased while composing, not from an effect: an effect runs only after the
    // frame is composed, so the surface this player paints into was being built
    // a frame or two into the open, in the middle of the move. A player left
    // warm by the bar that opened the sheet (see NowPlayingCanvasDecoders
    // .prewarm) or by a clip that just closed makes this a lookup.
    var lease by remember(context) { mutableStateOf(NowPlayingCanvasDecoders.open(context, url)) }
    // Read, not keyed on: the clip can change without the decoder being rebuilt.
    val currentUrl by rememberUpdatedState(url)
    LaunchedEffect(context) {
        // Only the hard cap leaves this to the effect: both slots still leased
        // while this one mounts, which is the apply pass of a layout switch.
        if (lease != null) return@LaunchedEffect
        NowPlayingCanvasDecoders.awaitCapacity()
        lease = NowPlayingCanvasDecoders.open(context, currentUrl) ?: return@LaunchedEffect
    }
    DisposableEffect(lease) {
        val held = lease
        onDispose {
            if (held == null) return@onDispose
            teardown.disposed = true
            // The surface stays orphaned until the deferred release has let go of it.
            held.close { teardown.releaseOrphan() }
        }
    }
    return lease
}

/** The phone's decoder behind [CanvasArtworkPlayer] — see [PlayerHost.CanvasVideo]. */
@Composable
internal fun AndroidCanvasVideo(spec: CanvasVideoSpec, modifier: Modifier) {
    key(spec.canvas.url.takeIf { spec.nowPlaying }) {
        AndroidCanvasVideoContents(spec, modifier)
    }
}

@Composable
private fun AndroidCanvasVideoContents(spec: CanvasVideoSpec, modifier: Modifier) {
    AndroidCanvasArtworkPlayer(
        canvas = spec.canvas,
        isPlaying = spec.isPlaying,
        modifier = modifier,
        contentMode = spec.contentMode,
        alignPortraitTop = spec.alignPortraitTop,
        onAspectRatioChanged = spec.onAspectRatioChanged,
        portraitRevealBounds = spec.portraitRevealBounds,
        presentationAlpha = spec.presentationAlpha,
        organicReveal = spec.organicReveal,
        onRenderedChanged = spec.onRenderedChanged,
        onFrameCaptured = spec.onFrameCaptured,
        refreshFrameEveryMs = spec.refreshFrameEveryMs,
        frameCapturePx = spec.frameCapturePx,
        onCoverChanged = spec.onCoverChanged,
        bottomFade = spec.bottomFade,
        bottomFadeEndPx = spec.bottomFadeEndPx,
        pausedForTransition = spec.pausedForTransition,
        resumeDelayMs = spec.resumeDelayMs,
        startPositionMs = spec.startPositionMs,
        revealInstantly = spec.revealInstantly,
        captureStill = spec.captureStill,
        onStillCaptured = spec.onStillCaptured,
        onResumed = spec.onResumed,
        nowPlaying = spec.nowPlaying,
    )
}

/**
 * Keeps one decoder's frame-rate ceiling in step with the phone.
 *
 * Both ceilings filter renditions out rather than scaling them down, so a cover
 * whose only rendition is above one of them would leave the sleeve blank. At READY
 * the formats are known — measured from the manifest, not assumed — and the ceiling
 * that got in the way is the one that goes, for that clip only.
 *
 * A decoder also outlives the level it was built at, and the phone changes under it
 * while a clip plays: battery saver comes on, or the case warms up. So the ceiling
 * follows [CanvasPlaybackLimits] as it moves instead of the value in force when the
 * decoder was built.
 */
private class CanvasCeilingListener(private val player: ExoPlayer) : Player.Listener {
    /** This source has already been measured above the frame ceiling. */
    private var aboveCeiling = false

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        aboveCeiling = false
    }

    override fun onTracksChanged(tracks: Tracks) {
        if (player.playbackState != Player.STATE_READY) return
        if (tracks.groups.none { it.type == C.TRACK_TYPE_VIDEO }) return
        val parameters = player.trackSelectionParameters
        if (tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) {
            followCeiling(parameters)
            return
        }
        val builder = parameters.buildUpon()
        if (parameters.maxVideoFrameRate != Int.MAX_VALUE) {
            aboveCeiling = true
            Log.i(TAG, "clip has no ${parameters.maxVideoFrameRate} fps rendition: ${videoFrameRates(tracks)}")
            player.trackSelectionParameters = builder.setMaxVideoFrameRate(Int.MAX_VALUE).build()
            return
        }
        if (parameters.maxVideoWidth != Int.MAX_VALUE) {
            player.trackSelectionParameters = builder.setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE).build()
        }
    }

    /**
     * Either ceiling moved while a clip was on screen. Track selection is the
     * decoder's own business, so the answer is given on its application thread;
     * nothing is done to one that is stopped, which takes the current ceiling when
     * it is prepared again.
     */
    fun ceilingChanged() {
        // A decoder can be released between the warning and the answer; a move that
        // lands on one is dropped rather than taking the main thread down with it.
        val apply = Runnable { runCatching { followCeiling(player.trackSelectionParameters) } }
        if (Looper.myLooper() == player.applicationLooper) {
            apply.run()
        } else {
            Handler(player.applicationLooper).post(apply)
        }
    }

    private fun followCeiling(parameters: TrackSelectionParameters) {
        if (aboveCeiling || player.playbackState == Player.STATE_IDLE) return
        // No ceiling at all is a ceiling of "anything", so a decoder that was built
        // while the phone was saving power goes back to the source's own rate once
        // it stops.
        val ceiling = CanvasPlaybackLimits.effectiveMaxFrameRate ?: Int.MAX_VALUE
        if (parameters.maxVideoFrameRate == ceiling) return
        player.trackSelectionParameters = parameters.buildUpon()
            .setMaxVideoFrameRate(ceiling)
            .build()
    }
}

/**
 * A ceiling on the frame rate canvas videos are decoded at, or null for none.
 * Left unset on the phone; the Android TV app sets it, where a looping 60 fps
 * clip behind the player costs GPU the television does not have to spare.
 *
 * Resolution is not set here: the phone gets its own ceiling from the sleeve's
 * size in `newCanvasDecoder`, which is where the track selection is built.
 */
object CanvasPlaybackLimits {
    @Volatile
    var maxFrameRate: Int? = null
        set(value) {
            field = value
            publish()
        }

    /**
     * The ceiling a hot or saving phone asks for, kept in step by
     * [com.music.bitchord.ui.perf.rememberCanvasFrameRatePressure]. Every decoded
     * frame of a clip goes through the sleeve's blend and, while it fades, an
     * offscreen pass as well, so half the frames at 30 fps is half that work.
     */
    @Volatile
    var pressureFrameRate: Int? = null
        set(value) {
            field = value
            publish()
        }

    /** The lowest ceiling anyone asked for — the television's 24 wins over the phone's 30. */
    val effectiveMaxFrameRate: Int?
        get() = listOfNotNull(maxFrameRate, pressureFrameRate).minOrNull()

    /**
     * The decoders alive right now, so a ceiling that moves reaches the clip on
     * screen and not only the next one. Keyed by decoder so a released one is
     * dropped rather than kept here for the life of the app.
     */
    private val live = CeilingWatchers<ExoPlayer>()

    internal fun watch(player: ExoPlayer, onCeilingChanged: () -> Unit) {
        live.watch(player, onCeilingChanged)
    }

    internal fun unwatch(player: ExoPlayer) {
        live.unwatch(player)
    }

    /** Moves every live decoder to the new ceiling, unless nothing changed. */
    private fun publish() {
        val current = effectiveMaxFrameRate
        if (current == published) return
        published = current
        live.publish()
    }

    /** The ceiling last handed to the live decoders. */
    @Volatile
    private var published: Int? = null
}
