package com.music.bitchord

import com.music.bitchord.ui.perf.CeilingWatchers
import org.junit.Assert.assertEquals
import org.junit.Test

class CeilingWatchersTest {
    @Test
    fun `every registered decoder hears about a move`() {
        val watchers = CeilingWatchers<String>()
        val heard = mutableListOf<String>()
        watchers.watch("first") { heard += "first" }
        watchers.watch("second") { heard += "second" }

        watchers.publish()

        assertEquals(listOf("first", "second").sorted(), heard.sorted())
    }

    @Test
    fun `a released decoder is not told again`() {
        val watchers = CeilingWatchers<String>()
        var told = 0
        watchers.watch("first") { told++ }
        watchers.watch("second") { told++ }

        watchers.unwatch("first")
        watchers.publish()

        assertEquals(1, told)
        assertEquals(1, watchers.size)
    }

    @Test
    fun `the newest watcher for a decoder is the only one left`() {
        val watchers = CeilingWatchers<String>()
        val heard = mutableListOf<String>()
        watchers.watch("first") { heard += "old" }
        watchers.watch("first") { heard += "new" }

        watchers.publish()

        assertEquals(listOf("new"), heard)
    }

    @Test
    fun `a decoder that throws does not stop the others`() {
        val watchers = CeilingWatchers<String>()
        var told = 0
        watchers.watch("broken") { error("released mid-move") }
        watchers.watch("fine") { told++ }

        watchers.publish()

        assertEquals(1, told)
    }

    @Test
    fun `a move with nothing alive costs nothing`() {
        val watchers = CeilingWatchers<String>()

        watchers.publish()

        assertEquals(0, watchers.size)
    }
}
