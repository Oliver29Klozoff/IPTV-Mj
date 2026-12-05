package com.iptvapp.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrozenPictureDetectorTest {

    /** Feeds one sample a second from [startSec]; returns the seconds at which it said frozen. */
    private fun run(d: FrozenPictureDetector, frames: List<Int>, startSec: Int = 0): List<Int> =
        frames.mapIndexedNotNull { i, f -> if (d.onSample(f, (startSec + i) * 1000L)) startSec + i else null }

    @Test
    fun aPictureThatStopsAfterPlayingIsFrozenAfterFiveSeconds() {
        val d = FrozenPictureDetector()
        // 30 fps for 4 s, then the count stands still (the Shield's 25 s clock jump).
        val frames = listOf(0, 30, 60, 90, 120) + List(8) { 120 }
        assertEquals(listOf(9), run(d, frames))
    }

    @Test
    fun aFreezePartWayThroughASampleIsStillCaught() {
        val d = FrozenPictureDetector()
        // Only 5 frames in the last second before it stopped: still a moving picture that froze.
        val frames = listOf(0, 30, 60, 65) + List(8) { 65 }
        assertEquals(listOf(8), run(d, frames))
    }

    @Test
    fun aPlayingPictureIsNeverFrozen() {
        val d = FrozenPictureDetector()
        assertEquals(emptyList<Int>(), run(d, (0..60).map { it * 30 }))
    }

    @Test
    fun aStillPictureRadioChannelIsLeftAlone() {
        val d = FrozenPictureDetector()
        // One new picture every ten seconds: never a normal frame rate, so never "frozen".
        val frames = (0..60).map { it / 10 }
        assertEquals(emptyList<Int>(), run(d, frames))
    }

    @Test
    fun aShortHiccupIsNotFrozen() {
        val d = FrozenPictureDetector()
        // The 2 s stall the Shield rode out by itself.
        val frames = listOf(0, 30, 60, 60, 60, 90, 120, 150)
        assertEquals(emptyList<Int>(), run(d, frames))
    }

    @Test
    fun saysItOnceThenWaitsForThePictureToMoveAgain() {
        val d = FrozenPictureDetector()
        val frames = listOf(0, 30, 60) + List(20) { 60 }
        assertEquals(listOf(7), run(d, frames))
    }

    @Test
    fun aNewDecoderCountingFromZeroStartsOver() {
        val d = FrozenPictureDetector()
        assertFalse(d.onSample(300, 0))
        assertFalse(d.onSample(330, 1000))
        // Reconnected: the count restarts.
        assertFalse(d.onSample(0, 2000))
        assertFalse(d.onSample(0, 3000))
        assertFalse(d.onSample(0, 6000))
        // Never moved since the new decoder: nothing to compare with yet.
        assertFalse(d.onSample(0, 9000))
    }

    @Test
    fun resetForgetsTheStall() {
        val d = FrozenPictureDetector()
        run(d, listOf(0, 30, 60, 60, 60, 60))
        d.reset() // paused
        assertFalse(d.onSample(60, 6000))
        assertFalse(d.onSample(60, 12000))
        assertTrue(run(d, listOf(90, 120) + List(6) { 120 }, startSec = 13).isNotEmpty())
    }
}
