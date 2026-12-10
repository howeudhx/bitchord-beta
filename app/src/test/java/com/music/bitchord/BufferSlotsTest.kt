package com.music.bitchord

import com.music.bitchord.ui.player.BufferSlots
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The order copies write their bitmaps in, behind `CanvasFrameBuffers` and the
 * `copyStill`/`captureAt` calls in `CanvasArtworkPlayer.kt`. A slot comes round
 * again only after the others have, which is what keeps a picture a caller is
 * still drawing from being painted over.
 */
class BufferSlotsTest {

    @Test
    fun `every slot is handed out once before any is handed out again`() {
        val slots = BufferSlots(size = 3)
        assertEquals(listOf(0, 1, 2), List(3) { slots.take() })
    }

    @Test
    fun `nothing is handed out while every slot is out`() {
        val slots = BufferSlots(size = 3)
        repeat(3) { slots.take() }
        assertEquals(-1, slots.take())
    }

    @Test
    fun `slots come round in the order they were given back`() {
        val slots = BufferSlots(size = 3)
        val out = List(3) { slots.take() }
        out.forEach(slots::giveBack)
        assertEquals(out, List(3) { slots.take() })
    }

    @Test
    fun `giving a slot back twice does not make a second copy of it`() {
        val slots = BufferSlots(size = 3)
        val first = slots.take()
        slots.take()
        slots.giveBack(first)
        slots.giveBack(first)
        // Only the one real slot returns, so the queue ends rather than looping.
        assertEquals(listOf(2, first, -1), listOf(slots.take(), slots.take(), slots.take()))
    }

    @Test
    fun `a slot never handed out is ignored when given back`() {
        val slots = BufferSlots(size = 3)
        slots.giveBack(7)
        slots.giveBack(-1)
        assertEquals(listOf(0, 1, 2), List(3) { slots.take() })
    }
}
