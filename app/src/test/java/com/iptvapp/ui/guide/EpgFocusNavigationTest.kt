package com.iptvapp.ui.guide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EpgFocusNavigationTest {

    private val min = 60_000L
    private val hour = 60 * min
    private val start = 1_800_000_000_000L          // window start (an hour mark)
    private val end = start + 12 * hour

    private fun at(h: Double) = start + (h * hour).toLong()

    @Test
    fun aChannelWithNoGuideIsOneBlockAcrossTheWholeWindow() {
        val slots = GuideFocus.layout(emptyList(), start, end)
        assertEquals(listOf(GuideFocus.Slot(start, end, GuideFocus.NO_LISTING)), slots)
    }

    @Test
    fun showsOnlyOutsideTheWindowStillLeaveABlockToLandOn() {
        val slots = GuideFocus.layout(listOf(at(-5.0) to at(-4.0)), start, end)
        assertEquals(listOf(GuideFocus.Slot(start, end, GuideFocus.NO_LISTING)), slots)
    }

    @Test
    fun holesBecomeNoListingBlocksAndTheRowIsCoveredEndToEnd() {
        val programs = listOf(at(2.0) to at(3.0), at(0.0) to at(1.0))   // out of order on purpose
        val slots = GuideFocus.layout(programs, start, end)
        assertEquals(
            listOf(
                GuideFocus.Slot(at(0.0), at(1.0), 1),
                GuideFocus.Slot(at(1.0), at(2.0), GuideFocus.NO_LISTING),
                GuideFocus.Slot(at(2.0), at(3.0), 0),
                GuideFocus.Slot(at(3.0), end, GuideFocus.NO_LISTING),
            ),
            slots
        )
        slots.zipWithNext().forEach { (a, b) -> assertEquals(a.endMs, b.startMs) }
    }

    @Test
    fun aShortHoleStaysPlainSpace() {
        val slots = GuideFocus.layout(listOf(at(0.0) to at(1.0), at(1.0) + 2 * min to end), start, end)
        assertEquals(GuideFocus.SPACER, slots[1].programIndex)
        assertEquals(2 * min, slots[1].endMs - slots[1].startMs)
    }

    @Test
    fun aShowStartedBeforeTheWindowIsClippedToIt() {
        val slots = GuideFocus.layout(listOf(at(-1.0) to at(1.0)), start, end)
        assertEquals(GuideFocus.Slot(start, at(1.0), 0), slots.first())
    }

    @Test
    fun downLandsOnTheShowAiringAtTheViewersTime() {
        // A movie row and a sitcom row: 11:00 PM (here 3.0 h in) picks what's on then, not the row start.
        val movie = listOf(at(2.0) to at(4.0))
        val sitcoms = (0 until 24).map { at(it * 0.5) to at(it * 0.5 + 0.5) }
        assertEquals(0, GuideFocus.pick(movie, at(3.0)))
        assertEquals(6, GuideFocus.pick(sitcoms, at(3.0)))
        assertEquals("the boundary belongs to the show starting then", 7, GuideFocus.pick(sitcoms, at(3.5)))
    }

    @Test
    fun withNothingAtThatTimeTheNearestBlockIsChosen() {
        val spans = listOf(at(0.0) to at(1.0), at(5.0) to at(6.0))
        assertEquals(0, GuideFocus.pick(spans, at(2.0)))
        assertEquals(1, GuideFocus.pick(spans, at(4.5)))
        assertEquals(-1, GuideFocus.pick(emptyList(), at(1.0)))
    }

    @Test
    fun theViewersTimeFollowsLeftAndRightButNotALongShow() {
        val now = at(3.0)
        // Opening on the live show: now.
        assertEquals(now, GuideFocus.anchorAfterFocus(null, at(2.0), at(4.0), now))
        // Right to the 8:30 show: its start.
        assertEquals(at(5.5), GuideFocus.anchorAfterFocus(now, at(5.5), at(6.0), now))
        // Down into a movie that holds that time: kept, not pulled back to the movie's start.
        assertEquals(at(5.5), GuideFocus.anchorAfterFocus(at(5.5), at(5.0), at(7.0), now))
        // Overlapping listings: a block shown from 6.0 (its show began at 5.5, under the one before)
        // anchors at 6.0, what the viewer sees, not at the earlier time.
        assertEquals(at(6.0), GuideFocus.anchorAfterFocus(at(5.75), at(6.0), at(7.0), now))
    }

    @Test
    fun verticalMovesNeverLeaveTheGridExceptUpFromTheTop() {
        assertEquals(4, GuideFocus.targetRow(3, 1, 10))
        assertEquals(2, GuideFocus.targetRow(3, -1, 10))
        assertEquals("Down from the last channel stays there", 9, GuideFocus.targetRow(9, 1, 10))
        assertNull("Up from the first channel goes on to the day chips", GuideFocus.targetRow(0, -1, 10))
    }

    @Test
    fun everyLaidOutRowHasSomewhereToFocus() {
        val cases = listOf(
            emptyList(),
            listOf(at(0.0) to at(12.0)),
            listOf(at(0.0) to at(0.01)),                 // under a minute: dropped
            listOf(at(6.0) to at(6.5)),
        )
        cases.forEach { programs ->
            assertTrue(GuideFocus.layout(programs, start, end).any { it.programIndex != GuideFocus.SPACER })
        }
    }
}
