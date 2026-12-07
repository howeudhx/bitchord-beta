package com.music.bitchord.ui.components

import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing

/**
 * The app's motion ladder, named.
 *
 * These are the durations and curves that were already in use; the point of
 * collecting them is that the numbers are now visible next to each other, so a
 * new animation picks its rung instead of typing 220 for the twelfth time. The
 * rungs are what the screens settled on:
 *
 * - [PRESS_MS] — a finger down, and the return from it. The shortest thing here.
 * - [EXIT_MS] — something leaving. Exits run on [EXIT], an accelerating curve:
 *   a surface that decelerates on its way out reads as reluctant.
 * - [QUICK_MS] — a small state change inside one surface (a chip, a hint).
 * - [STANDARD_MS] — content and chrome: the fade between pages, a row opening.
 * - [LARGE_MS] — a whole sheet or pane folding away.
 * - [SETTLE_MS] — the lyric panel's handover, which is choreographed, not a
 *   transition: it is the one duration allowed to be this long.
 *
 * Two rules go with them. Nothing started by a tap may still be moving after
 * [SETTLE_MS] (a gesture may run to about 0.6 s). And a child that arrives with
 * its container arrives *after* it, by 40–60 ms, never by more.
 */
object Motion {
    const val PRESS_MS = 120
    const val EXIT_MS = 140
    const val QUICK_MS = 180
    const val STANDARD_MS = 220
    const val LARGE_MS = 300
    const val SETTLE_MS = 400

    /** Arrives and settles: the curve every enter-side animation in the app uses. */
    val ENTER: Easing = FastOutSlowInEasing

    /** Leaves: starts slowly and keeps accelerating, so the tail is the quick part. */
    val EXIT: Easing = FastOutLinearInEasing
}
