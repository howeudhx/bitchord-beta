package com.music.bitchord.ui.perf

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Whether the player is standing over the page, as its root answers it.
 *
 * A lambda, not a boolean, for the same reason [com.music.bitchord.ui.screens.LocalArtworkScrolling]
 * is one: the answer changes when the sheet opens and closes, and a value read
 * in composition would recompose everything under the page for a frame on the
 * way up. A caller that wants it reads it inside its own `derivedStateOf`, so
 * only the surfaces that use it are woken.
 *
 * Defaults to "not covered" — a screen shown on its own in a preview, or in a
 * test, has no player over it.
 */
val LocalPlayerCovering = staticCompositionLocalOf<() -> Boolean> { { false } }

/**
 * Whether an ambient mesh belongs still on screen: because the feed is being
 * scrolled, or because the player is over it and nothing of the page shows
 * through.
 *
 * One decision for both, because the cost is the same and neither caller wants
 * to know about the other: a mesh drifting under an opaque player is a blur
 * re-rendered every frame for a picture nobody can see.
 */
fun meshPaused(scrolling: Boolean, coveredByPlayer: Boolean): Boolean =
    scrolling || coveredByPlayer
