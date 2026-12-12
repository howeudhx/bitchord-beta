package com.music.bitchord.ui.performance

import android.view.Display
import kotlin.math.abs
import kotlin.math.roundToInt

private const val MIN_PERFORMANCE_REFRESH_RATE = 50
private const val MAX_REASONABLE_REFRESH_RATE = 240

/** Refresh rates the current display can actually select, normalized for UI labels. */
fun Display?.supportedPerformanceRefreshRates(): List<Int> {
    val fallback = this?.refreshRate?.roundToInt()?.coerceAtLeast(MIN_PERFORMANCE_REFRESH_RATE) ?: 60
    return this?.supportedModes
        ?.asSequence()
        ?.map { it.refreshRate.roundToInt() }
        ?.filter { it in MIN_PERFORMANCE_REFRESH_RATE..MAX_REASONABLE_REFRESH_RATE }
        ?.distinct()
        ?.sorted()
        ?.toList()
        ?.ifEmpty { listOf(fallback) }
        ?: listOf(fallback)
}

/** Maps a saved preference to a real mode, including preferences restored on another device. */
fun Display?.resolvePerformanceRefreshRate(preferred: Int): Int =
    supportedPerformanceRefreshRates().nearestRefreshRate(preferred)

/**
 * The fastest mode at or under [cap] — 90 Hz on a 120 Hz panel is 90, and on a
 * 60 Hz panel is 60, not something the display cannot select. Only a display
 * with no mode under the cap keeps its slowest one.
 */
fun Display?.resolveCappedRefreshRate(cap: Int): Int =
    supportedPerformanceRefreshRates().cappedRefreshRate(cap)

/** [nearestRefreshRate] over a list of modes, for callers that already have them. */
fun List<Int>.nearestRefreshRate(preferred: Int): Int = minBy { abs(it - preferred) }

/** [cappedRefreshRate] over a list of modes, for callers that already have them. */
fun List<Int>.cappedRefreshRate(cap: Int): Int {
    if (isEmpty()) return MIN_PERFORMANCE_REFRESH_RATE
    return lastOrNull { it <= cap } ?: first()
}
