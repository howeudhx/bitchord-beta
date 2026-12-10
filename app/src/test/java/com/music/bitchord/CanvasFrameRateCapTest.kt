package com.music.bitchord

import com.music.bitchord.ui.perf.PRESSURE_FRAME_RATE
import com.music.bitchord.ui.perf.pressureFrameRateCeiling
import com.music.bitchord.ui.player.CanvasPlaybackLimits
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
