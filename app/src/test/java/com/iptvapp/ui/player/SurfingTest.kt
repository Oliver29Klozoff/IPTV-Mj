package com.iptvapp.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** One press starts at once; going through channels opens only the one that settles; LAST stays what it was. */
class SurfingTest {
    private var now = 10_000L
    private val surf = Surfing { now }
    private fun press(afterMs: Long) { now += afterMs; surf.press() }

    @Test fun `a press on its own doesn't wait`() {
        press(0); assertEquals(0L, surf.waitMs(TurboTune.AUTOMATIC, 0)); surf.open()
        press(5_000); assertEquals(0L, surf.waitMs(TurboTune.AUTOMATIC, 0)); surf.open()
        press(5_000); assertEquals("however long the saved wait is", 0L, surf.waitMs(TurboTune.PERFORMANCE, 150))
    }

    @Test fun `presses close together wait for the next one`() {
        press(0); surf.open()
        press(200); assertEquals(100L, surf.waitMs(TurboTune.AUTOMATIC, 0))
        press(50); assertEquals(150L, surf.waitMs(TurboTune.PERFORMANCE, 150))
        press(TurboTune.QUIET_MS); assertEquals(0L, surf.waitMs(TurboTune.AUTOMATIC, 0))
    }

    /** A remote's button repeats half a second after it went down, then twenty times a second. */
    @Test fun `a held button opens the first and the last`() {
        val waits = ArrayList<Long>()
        press(0); waits += surf.waitMs(TurboTune.AUTOMATIC, 0); surf.open()
        press(500); waits += surf.waitMs(TurboTune.AUTOMATIC, 0)
        repeat(10) { press(50); waits += surf.waitMs(TurboTune.AUTOMATIC, 0) }
        assertEquals(listOf(0L) + List(11) { 100L }, waits)
    }

    @Test fun `with Turbo Tune off every press waits as Channel Change Speed says`() {
        press(0); assertEquals(400L, surf.waitMs(TurboTune.OFF, 400)); surf.open()
        press(9_000); assertEquals(400L, surf.waitMs(TurboTune.OFF, 400))
        assertEquals(0L, surf.waitMs(TurboTune.OFF, 0))
        assertFalse(surf.onlyPassed(TurboTune.OFF, 400))
    }

    @Test fun `a channel left right away isn't what LAST goes back to`() {
        press(0); surf.open()
        press(9_000); assertFalse(surf.onlyPassed(TurboTune.AUTOMATIC, 0)); surf.open()
        // Left after 60 ms: it used to be never opened at all.
        press(60); assertTrue(surf.onlyPassed(TurboTune.AUTOMATIC, 0))
        press(60); assertTrue("whatever is pressed after that", surf.onlyPassed(TurboTune.AUTOMATIC, 0)); surf.open()
        // Left after 150 ms: it was opened, and remembered, before too.
        press(150); assertFalse(surf.onlyPassed(TurboTune.AUTOMATIC, 0))
    }

    @Test fun `it knows how many were chosen since the one that is on`() {
        press(0); assertEquals(1, surf.chosen); surf.open(); assertEquals(0, surf.chosen)
        press(80); press(80); assertEquals(2, surf.chosen)
    }
}
