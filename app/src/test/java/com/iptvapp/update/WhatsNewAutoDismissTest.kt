package com.iptvapp.update

import com.iptvapp.ui.settings.AutoDismissCountdown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsNewAutoDismissTest {

    @Test
    fun itStartsAtFifteenSeconds() {
        val c = AutoDismissCountdown(onTick = {}, onDone = {})
        assertEquals(15, c.seconds)
        assertEquals(15, c.remaining)
        assertEquals("Close (15)", AutoDismissCountdown.label("Close", c.remaining))
    }

    @Test
    fun fifteenTicksCountDownAndCloseItOnce() {
        val shown = mutableListOf<Int>()
        var closed = 0
        val c = AutoDismissCountdown(onTick = { shown += it }, onDone = { closed++ })
        var ticks = 0
        while (c.tick()) ticks++
        assertEquals((14 downTo 1).toList(), shown)
        assertEquals(14, ticks)
        assertEquals(1, closed)
        assertFalse(c.active)
        assertFalse("nothing after the close", c.tick())
        assertEquals(1, closed)
    }

    @Test
    fun closingByHandStopsTheTicks() {
        val shown = mutableListOf<Int>()
        var closed = 0
        val c = AutoDismissCountdown(onTick = { shown += it }, onDone = { closed++ })
        assertTrue(c.tick())
        c.cancel()
        assertFalse(c.tick())
        assertEquals(listOf(14), shown)
        assertEquals(0, closed)
    }
}
