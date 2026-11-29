package com.iptvapp.ui.guide

/**
 * The guide grid's remote navigation, kept free of views so it can be tested.
 *
 * Every row is covered end to end by blocks that can take focus: real shows, plus "No listing"
 * blocks for holes and for channels with no guide at all. Up/Down never ask Android to search
 * the screen (that search fell through empty rows and gaps to the Back button); they move one
 * row and focus the block at the viewer's time, so going down a column of channels stays on
 * 11:00 PM, or on 8:30 PM after moving there, whatever the shows' lengths.
 */
object GuideFocus {

    /** A program, or a "No listing" hole when [programIndex] is [NO_LISTING]; [SPACER] is a gap
     * too short to be worth a stop of its own (plain space, as before). Times are what's shown:
     * clipped to the window and to the show before. */
    data class Slot(val startMs: Long, val endMs: Long, val programIndex: Int)

    const val NO_LISTING = -1
    const val SPACER = -2

    /** Gaps shorter than this stay plain space: a sliver of a block isn't a useful stop. */
    const val MIN_LISTING_GAP_MS = 5 * 60_000L

    /**
     * Lays out one row over [windowStart, windowEnd). [programs] are (start, stop) in ms, in
     * any order; the indices in the result refer to that list. Shows shorter than a minute on
     * screen are dropped, as the grid always did.
     */
    fun layout(programs: List<Pair<Long, Long>>, windowStart: Long, windowEnd: Long): List<Slot> {
        val slots = mutableListOf<Slot>()
        fun gap(from: Long, to: Long) {
            if (to <= from) return
            slots += Slot(from, to, if (to - from >= MIN_LISTING_GAP_MS) NO_LISTING else SPACER)
        }
        var cursor = windowStart
        programs.indices.sortedBy { programs[it].first }.forEach { i ->
            val (start, stop) = programs[i]
            val visStart = maxOf(start, cursor)
            val visEnd = minOf(stop, windowEnd)
            if (visEnd - visStart < 60_000L) return@forEach
            gap(cursor, visStart)
            slots += Slot(visStart, visEnd, i)
            cursor = visEnd
        }
        gap(cursor, windowEnd)
        // Nothing but a sliver of space: still one block to stand on.
        if (slots.none { it.programIndex != SPACER }) return listOf(Slot(windowStart, windowEnd, NO_LISTING))
        return slots
    }

    /** Index of the span (start, end) holding [anchorMs], else the nearest one; -1 when empty. */
    fun pick(spans: List<Pair<Long, Long>>, anchorMs: Long): Int {
        if (spans.isEmpty()) return -1
        spans.indexOfFirst { (s, e) -> anchorMs >= s && anchorMs < e }.let { if (it >= 0) return it }
        return spans.indices.minByOrNull { i ->
            val (s, e) = spans[i]
            if (anchorMs < s) s - anchorMs else anchorMs - (e - 1)
        } ?: -1
    }

    /**
     * The viewer's time after focus lands on the block shown over [startMs, endMs) by Left/Right,
     * a tap or the guide opening (Up/Down keep it). Kept while still inside the block, so a long
     * movie doesn't pull it back to its start; otherwise now when the block is on now, else the
     * block's start.
     */
    fun anchorAfterFocus(currentAnchor: Long?, startMs: Long, endMs: Long, nowMs: Long): Long = when {
        currentAnchor != null && currentAnchor >= startMs && currentAnchor < endMs -> currentAnchor
        nowMs >= startMs && nowMs < endMs -> nowMs
        else -> startMs
    }

    /** The row Up/Down goes to: null lets Android move on (Up from the top row reaches the day
     * chips); the same row means stay (Down from the last row goes nowhere, never to Back). */
    fun targetRow(current: Int, delta: Int, rowCount: Int): Int? {
        val target = current + delta
        return when {
            target < 0 -> null
            target >= rowCount -> current
            else -> target
        }
    }
}
