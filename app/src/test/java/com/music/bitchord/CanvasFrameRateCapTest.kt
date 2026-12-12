package com.music.bitchord

import com.music.bitchord.ui.perf.DetailLevel
import com.music.bitchord.ui.perf.PRESSURE_FRAME_RATE
import com.music.bitchord.ui.perf.detailLevelFor
import com.music.bitchord.ui.perf.drawnLevel
import com.music.bitchord.ui.perf.meshPaused
import com.music.bitchord.ui.perf.pressureFrameRateCeiling
import com.music.bitchord.ui.perf.refreshRequestFor
import com.music.bitchord.ui.player.CanvasPlaybackLimits
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The frame-rate ceiling a canvas clip is decoded under while the phone is
 * saving power or warming up, and the one a decoder actually reads when both
 * the phone and the television have an opinion.
 */
class CanvasFrameRateCapTest {

    @After
    fun clearCeilings() {
        CanvasPlaybackLimits.maxFrameRate = null
        CanvasPlaybackLimits.pressureFrameRate = null
    }

    @Test
    fun `neither saving nor hot asks for nothing`() {
        assertNull(pressureFrameRateCeiling(powerSave = false, thermalStatus = THERMAL_NONE))
    }

    @Test
    fun `battery saver halves the ceiling`() {
        assertEquals(PRESSURE_FRAME_RATE, pressureFrameRateCeiling(powerSave = true, thermalStatus = THERMAL_NONE))
    }

    @Test
    fun `a light thermal warning leaves the clip alone`() {
        assertNull(pressureFrameRateCeiling(powerSave = false, thermalStatus = THERMAL_LIGHT))
    }

    @Test
    fun `a warm phone halves the ceiling`() {
        assertEquals(PRESSURE_FRAME_RATE, pressureFrameRateCeiling(powerSave = false, thermalStatus = THERMAL_MODERATE))
        assertEquals(PRESSURE_FRAME_RATE, pressureFrameRateCeiling(powerSave = false, thermalStatus = THERMAL_SEVERE))
        assertEquals(PRESSURE_FRAME_RATE, pressureFrameRateCeiling(powerSave = false, thermalStatus = THERMAL_CRITICAL))
    }

    @Test
    fun `nothing set reads as no ceiling`() {
        assertNull(CanvasPlaybackLimits.effectiveMaxFrameRate)
    }

    @Test
    fun `the phone ceiling applies on its own`() {
        CanvasPlaybackLimits.pressureFrameRate = PRESSURE_FRAME_RATE
        assertEquals(PRESSURE_FRAME_RATE, CanvasPlaybackLimits.effectiveMaxFrameRate)
    }

    @Test
    fun `the lower ceiling wins when the television has already set one`() {
        CanvasPlaybackLimits.maxFrameRate = 24
        CanvasPlaybackLimits.pressureFrameRate = PRESSURE_FRAME_RATE
        assertEquals(24, CanvasPlaybackLimits.effectiveMaxFrameRate)
    }

    @Test
    fun `a ceiling already lower than the pressure one is left alone`() {
        CanvasPlaybackLimits.maxFrameRate = 12
        assertNull(CanvasPlaybackLimits.pressureFrameRate)
        assertEquals(12, CanvasPlaybackLimits.effectiveMaxFrameRate)
    }

    private companion object {
        // PowerManager's codes, as integers: the class itself is a stub on the JVM.
        const val THERMAL_NONE = 0
        const val THERMAL_LIGHT = 1
        const val THERMAL_MODERATE = 2
        const val THERMAL_SEVERE = 3
        const val THERMAL_CRITICAL = 4
    }
}

/**
 * What the app may spend, and what it asks the window for, on each combination
 * of the two switches and the system's battery saver. The window's request has
 * to be recomputed on every power-state change: a request left over from before
 * the saver came on is the reason the panel stays at the saver's rate after it
 * is switched off.
 */
class PowerPostureTest {

    private val panel = listOf(60, 90, 120)

    @Test
    fun `nothing on asks for nothing and leaves the rate to the platform`() {
        val request = refreshRequestFor(
            highPerformance = false,
            preferredRate = 120,
            lowPerformance = false,
            batterySaver = false,
            supportedRates = panel,
        )
        assertEquals(0, request.hertz)
        assertTrue(request.powerSavingsBalanced)
    }

    @Test
    fun `high performance asks for the saved rate on this panel`() {
        val request = refreshRequestFor(
            highPerformance = true,
            preferredRate = 120,
            lowPerformance = false,
            batterySaver = false,
            supportedRates = panel,
        )
        assertEquals(120, request.hertz)
        assertFalse(request.powerSavingsBalanced)
    }

    @Test
    fun `a rate this panel cannot do snaps to the nearest one it can`() {
        val request = refreshRequestFor(
            highPerformance = true,
            preferredRate = 144,
            lowPerformance = false,
            batterySaver = false,
            supportedRates = panel,
        )
        assertEquals(120, request.hertz)
    }

    @Test
    fun `low performance asks for the fastest mode at or under ninety`() {
        val request = refreshRequestFor(
            highPerformance = false,
            preferredRate = 120,
            lowPerformance = true,
            batterySaver = false,
            supportedRates = listOf(60, 120),
        )
        assertEquals(60, request.hertz)
        assertFalse(request.powerSavingsBalanced)
    }

    @Test
    fun `battery saver drops the request so the platform owns the rate`() {
        val request = refreshRequestFor(
            highPerformance = true,
            preferredRate = 120,
            lowPerformance = false,
            batterySaver = true,
            supportedRates = panel,
        )
        assertEquals(0, request.hertz)
        assertTrue(request.powerSavingsBalanced)
    }

    @Test
    fun `saver off asks for the user's own rate again`() {
        val saverOn = refreshRequestFor(true, 120, false, batterySaver = true, supportedRates = panel)
        val saverOff = refreshRequestFor(true, 120, false, batterySaver = false, supportedRates = panel)
        assertEquals(0, saverOn.hertz)
        assertEquals(120, saverOff.hertz)
    }

    @Test
    fun `low performance on a detached view asks for nothing rather than fifty`() {
        val request = refreshRequestFor(
            highPerformance = false,
            preferredRate = 120,
            lowPerformance = true,
            batterySaver = false,
            supportedRates = emptyList(),
        )
        assertEquals(0, request.hertz)
    }

    @Test
    fun `battery saver lowers the drawing level to reduced`() {
        assertEquals(DetailLevel.Full, detailLevelFor(lowPerformance = false, batterySaver = false))
        assertEquals(DetailLevel.Reduced, detailLevelFor(lowPerformance = false, batterySaver = true))
    }

    @Test
    fun `low performance outranks the saver and means minimal`() {
        assertEquals(DetailLevel.Minimal, detailLevelFor(lowPerformance = true, batterySaver = true))
    }

    /** The shelf's rule: only Full draws a backdrop, and a moving feed is not Full. */
    @Test
    fun `a moving feed drops to reduced but never lifts minimal`() {
        assertEquals(DetailLevel.Reduced, drawnLevel(DetailLevel.Full, feedMoving = true))
        assertEquals(DetailLevel.Full, drawnLevel(DetailLevel.Full, feedMoving = false))
        assertEquals(DetailLevel.Reduced, drawnLevel(DetailLevel.Reduced, feedMoving = false))
        assertEquals(DetailLevel.Reduced, drawnLevel(DetailLevel.Reduced, feedMoving = true))
        assertEquals(DetailLevel.Minimal, drawnLevel(DetailLevel.Minimal, feedMoving = true))
        assertEquals(DetailLevel.Minimal, drawnLevel(DetailLevel.Minimal, feedMoving = false))
    }

    /**
     * The home service cards' rule: a mesh stands still for a scroll, and for
     * the player standing over the page. Either one on its own is enough, and
     * only both off lets it drift.
     */
    @Test
    fun `a mesh is still while scrolling or under the player`() {
        assertFalse(meshPaused(scrolling = false, coveredByPlayer = false))
        assertTrue(meshPaused(scrolling = true, coveredByPlayer = false))
        assertTrue(meshPaused(scrolling = false, coveredByPlayer = true))
        assertTrue(meshPaused(scrolling = true, coveredByPlayer = true))
    }
}
