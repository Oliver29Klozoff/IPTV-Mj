package com.iptvapp.data.moviechannels

import com.iptvapp.ui.guide.GuideFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * The Movie Channels programme guide: a grid of channels against time, one schedule day at a time.
 * Everything here is free of views so it can be tested. What a channel shows comes only from
 * [MovieChannels.lineup], the one schedule engine; the guide never works a schedule out itself.
 *
 * A guide page is one schedule day, 5 a.m. to 5 a.m. ([MovieChannelSchedule.dayStartMs]), the same
 * span [MovieChannels.lineup] builds: 24 hours, or 23 / 25 on the nights the clocks change.
 */
object MovieChannelGuide {

    /** How Movie Channels opens: the channel list or this guide. */
    enum class Layout { LIST, GRID }

    fun layoutOf(saved: String?): Layout = if (saved == Layout.GRID.name) Layout.GRID else Layout.LIST

    /** One page of the guide: a schedule day from [startMs] (5 a.m.) to [endMs] (the next 5 a.m.). */
    data class Day(val startMs: Long, val endMs: Long)

    /** The schedule day on now, then the [count] - 1 after it. */
    fun days(nowMs: Long, zone: ZoneId, count: Int = DAY_COUNT): List<Day> {
        val out = ArrayList<Day>(count)
        var start = MovieChannelSchedule.dayStartMs(nowMs, zone)
        repeat(count) {
            val end = MovieChannelSchedule.nextDayStartMs(start, zone)
            out += Day(start, end)
            start = end
        }
        return out
    }

    /**
     * The viewer's time [anchorMs] on page [from], moved to page [to] at the same clock time (9 p.m.
     * today becomes 9 p.m. tomorrow, also across a clock change), kept inside [to].
     */
    fun sameClockTime(anchorMs: Long, from: Day, to: Day, zone: ZoneId): Long {
        val fromDate = java.time.Instant.ofEpochMilli(from.startMs).atZone(zone).toLocalDate()
        val toDate = java.time.Instant.ofEpochMilli(to.startMs).atZone(zone).toLocalDate()
        val shift = java.time.temporal.ChronoUnit.DAYS.between(fromDate, toDate)
        val local = java.time.Instant.ofEpochMilli(anchorMs.coerceIn(from.startMs, from.endMs - 1)).atZone(zone).toLocalDateTime()
        val moved = local.plusDays(shift).atZone(zone).toInstant().toEpochMilli()
        return moved.coerceIn(to.startMs, to.endMs - 60_000L)
    }

    // ---- Geometry: where a time sits on the grid ----

    /**
     * Pixels from [windowStartMs] to [ms] at [pxPerMin]. Every edge is worked out from the window's
     * start, never by adding widths, so blocks, the time ruler and the now-line can't drift apart.
     */
    fun x(ms: Long, windowStartMs: Long, pxPerMin: Float): Int =
        ((ms - windowStartMs) / 60_000.0 * pxPerMin).roundToInt()

    /** A programme's block: [index] into the line-up, its left edge and width in pixels, its shown times. */
    data class Block(val index: Int, val left: Int, val width: Int, val startMs: Long, val endMs: Long) {
        /** Too thin to stop on with the remote (a sliver cut off at 5 a.m.). */
        val focusable: Boolean get() = endMs - startMs >= MIN_FOCUS_MS
    }

    /**
     * The blocks for [spans] (start, end) over [window]: each clipped to the window, edge to edge
     * with its neighbours. Spans outside the window are left out.
     */
    fun blocks(spans: List<Pair<Long, Long>>, window: Day, pxPerMin: Float): List<Block> {
        val out = ArrayList<Block>(spans.size)
        spans.forEachIndexed { i, (s, e) ->
            val start = maxOf(s, window.startMs)
            val end = minOf(e, window.endMs)
            if (end <= start) return@forEachIndexed
            val left = x(start, window.startMs, pxPerMin)
            out += Block(i, left, x(end, window.startMs, pxPerMin) - left, start, end)
        }
        return out
    }

    /**
     * How far into a block (left edge [left], [width] wide) its title moves so it starts at the
     * screen's left edge ([scrollX]) when the block began off screen; never so far that less than
     * [keepPx] of the block is left for it.
     */
    fun labelInset(left: Int, width: Int, scrollX: Int, keepPx: Int): Int =
        (scrollX - left).coerceIn(0, (width - keepPx).coerceAtLeast(0))

    /** The time at [px] across [window] (the inverse of [x]). */
    fun timeAt(px: Int, window: Day, pxPerMin: Float): Long =
        (window.startMs + px / pxPerMin.toDouble() * 60_000.0).toLong().coerceIn(window.startMs, window.endMs - 1)

    /**
     * The time the viewer is looking at: [anchorMs] (where remote focus put them) while it's on
     * screen; otherwise, after touch scrolling elsewhere, the time [leadPx] in from the left edge,
     * the spot [scrollTo] puts a time back at.
     */
    fun browsedTime(anchorMs: Long?, window: Day, pxPerMin: Float, scrollX: Int, visibleWidth: Int, leadPx: Int): Long {
        val from = timeAt(scrollX, window, pxPerMin)
        val to = timeAt(scrollX + visibleWidth, window, pxPerMin)
        if (anchorMs != null && anchorMs in from..to) return anchorMs
        return timeAt(scrollX + leadPx, window, pxPerMin)
    }

    /** The whole day's width: the ruler and every row are this wide. */
    fun width(window: Day, pxPerMin: Float): Int = x(window.endMs, window.startMs, pxPerMin)

    /**
     * Where the now-line goes, in the grid's own pixels (left of the time area = 0, after
     * scrolling [scrollX]); null when now isn't on [window] or is scrolled out of [visibleWidth].
     */
    fun nowLineX(nowMs: Long, window: Day, pxPerMin: Float, scrollX: Int, visibleWidth: Int): Int? {
        if (nowMs < window.startMs || nowMs >= window.endMs) return null
        val at = x(nowMs, window.startMs, pxPerMin) - scrollX
        return at.takeIf { it in 0..visibleWidth }
    }

    /** The scroll that puts [ms] [leadPx] in from the left, kept inside the day. */
    fun scrollTo(ms: Long, window: Day, pxPerMin: Float, leadPx: Int, visibleWidth: Int): Int {
        val max = (width(window, pxPerMin) - visibleWidth).coerceAtLeast(0)
        return (x(ms, window.startMs, pxPerMin) - leadPx).coerceIn(0, max)
    }

    /** The ruler's marks: every [stepMin] minutes from the window's start (real time, so a clock change shows twice). */
    fun rulerMarks(window: Day, stepMin: Int = 30): List<Long> {
        val step = stepMin * 60_000L
        val out = ArrayList<Long>()
        var t = window.startMs
        while (t < window.endMs) { out += t; t += step }
        return out
    }

    // ---- Focus ----

    /**
     * The block focus lands on in a row for the viewer's time [anchorMs] (Up/Down keep the time):
     * the focusable block holding it, else the nearest. -1 when the row has none.
     */
    fun focusIndex(blocks: List<Block>, anchorMs: Long): Int {
        val stops = blocks.withIndex().filter { it.value.focusable }
        val i = GuideFocus.pick(stops.map { it.value.startMs to it.value.endMs }, anchorMs)
        return if (i < 0) -1 else stops[i].index
    }

    /**
     * Right on a row's last block / Left on its first: the day to move to (the next or the one
     * before), or null to stay put at the edge of what the guide shows.
     */
    fun dayAcross(dayIndex: Int, direction: Int, dayCount: Int): Int? =
        (dayIndex + direction).takeIf { it in 0 until dayCount }

    /** Where the viewer's time goes on crossing into [day] that way: its first or last minute. */
    fun anchorAcross(day: Day, direction: Int): Long = if (direction > 0) day.startMs else day.endMs - 60_000L

    // ---- Picking a programme ----

    /** What a programme can do when picked. */
    sealed class Action {
        /** On now: Watch Now joins it part-way through. */
        object Watch : Action()
        /** Later: shows when it starts, and doesn't tune. */
        data class Later(val startsInMs: Long) : Action()
        /** Over: no catch-up on Movie Channels. */
        object Ended : Action()
    }

    fun action(startMs: Long, endMs: Long, nowMs: Long): Action = when {
        nowMs >= endMs -> Action.Ended
        nowMs < startMs -> Action.Later(startMs - nowMs)
        else -> Action.Watch
    }

    /** What the channel turned out to be playing when Watch Now was pressed, against what was picked. */
    enum class TuneCheck { SAME, NEXT, CHANGED }

    /**
     * Watch Now on the title [pickedId] (airing [pickedStart] to [pickedEnd]) tuned to [tunedId]
     * starting [tunedStart]. [TuneCheck.NEXT]: the pick was ending, and the channel moved on to its
     * next title [nextId], as the guide shows it (tuning skips a title's last minute; null when the
     * guide doesn't show what's next). [TuneCheck.CHANGED]: the
     * channel is playing something the guide didn't show (a catalog refresh moved the schedule), so
     * nothing plays and the guide is drawn again rather than silently showing a different title.
     */
    fun checkTune(pickedId: String, pickedStart: Long, pickedEnd: Long, nextId: String?, tunedId: String, tunedStart: Long): TuneCheck = when {
        tunedId == pickedId && tunedStart == pickedStart -> TuneCheck.SAME
        tunedStart == pickedEnd && (nextId == null || nextId == tunedId) -> TuneCheck.NEXT
        else -> TuneCheck.CHANGED
    }

    /** Minutes, as "1 h 54 min", "2 h" or "45 min". */
    fun durationLabel(ms: Long): String {
        val min = ((ms + 30_000L) / 60_000L).coerceAtLeast(1L)
        val h = min / 60
        val m = min % 60
        return when {
            h == 0L -> "$m min"
            m == 0L -> "$h h"
            else -> "$h h $m min"
        }
    }

    const val DAY_COUNT = 2
    /** Blocks shorter than this are drawn but not stopped on. */
    const val MIN_FOCUS_MS = 60_000L
}

/**
 * Loads the day's line-up for the guide's rows on screen, a few at a time, from
 * [MovieChannels.lineup] (its cache first; a line-up not built yet asks the provider for running
 * times, behind MovieChannels' own request limit). The same rules as the Quick Peek's loader:
 *
 * - At most [maxConcurrent] rows load at once; a row already loading isn't asked twice.
 * - [request] gets the whole window wanted now: anything loading for a row outside it (scrolled
 *   away, another genre or day) is cancelled.
 * - [cancel] / [forget] drop work in flight; an answer that still arrives afterwards is not kept.
 * - The answers belong to one schedule owner (the provider login and kids-safe setting): a request
 *   under another owner forgets everything first, so one login's schedule never shows under another.
 * - A row with nothing scheduled, or one [kept] says wasn't kept (built while a series couldn't be
 *   looked up), is asked again after [MovieChannelPeek.RETRY_UNAVAILABLE_MS].
 *
 * Main-thread only.
 */
class MovieChannelLineupLoader(
    private val scope: CoroutineScope,
    private val fetch: suspend (Cell) -> List<MovieChannelSchedule.Slot<MovieChannels.Title>>,
    private val clock: () -> Long = System::currentTimeMillis,
    maxConcurrent: Int = MAX_CONCURRENT,
    private val cacheLimit: Int = CACHE_LIMIT,
    private val kept: suspend (Cell) -> Boolean = { true },
) {
    /** One row of one guide page: [channel]'s line-up for the schedule day starting [dayStartMs]. */
    data class Cell(val channel: MovieChannels.Channel, val dayStartMs: Long)

    sealed class Row {
        /** [partial]: built without everything (a series lookup failed), so asked again later. */
        data class Loaded(
            val slots: List<MovieChannelSchedule.Slot<MovieChannels.Title>>,
            val partial: Boolean = false,
            val atMs: Long = 0L,
        ) : Row()
        data class Empty(val atMs: Long) : Row()
    }

    private val permits = Semaphore(maxConcurrent)
    private val cache = HashMap<Cell, Row>()
    private val loading = HashMap<Cell, Job>()
    private var generation = 0
    private var window: Set<Cell> = emptySet()
    /** Whose schedule the answers are; null until the first request. */
    var owner: String? = null
        private set

    fun row(cell: Cell): Row? = cache[cell]

    val inFlight: Int get() = loading.size

    private fun stale(row: Row, now: Long) = when (row) {
        is Row.Empty -> now - row.atMs >= MovieChannelPeek.RETRY_UNAVAILABLE_MS
        is Row.Loaded -> row.partial && now - row.atMs >= MovieChannelPeek.RETRY_UNAVAILABLE_MS
    }

    /**
     * Asks for each of [cells] with no answer yet, in order (the rows on screen first); [onLoaded]
     * runs on each answer kept.
     */
    fun request(owner: String?, cells: List<Cell>, onLoaded: (Cell) -> Unit) {
        if (owner != this.owner) {
            forget()
            this.owner = owner
        }
        val wanted = cells.toHashSet()
        window = wanted
        loading.keys.filter { it !in wanted }.forEach { loading.remove(it)?.cancel() }
        val now = clock()
        val gen = generation
        for (c in cells) {
            val held = cache[c]
            if (held != null && !stale(held, now)) continue
            if (loading[c]?.isActive == true) continue
            loading[c] = scope.launch {
                var partial = false
                val slots = try {
                    permits.withPermit {
                        if (gen != generation) return@withPermit emptyList()
                        fetch(c).also { if (it.isNotEmpty()) partial = !kept(c) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
                if (gen != generation) return@launch
                if (loading[c] === coroutineContext[Job]) loading.remove(c)
                if (cache.size >= cacheLimit) cache.keys.retainAll(window)
                cache[c] = if (slots.isEmpty()) Row.Empty(clock()) else Row.Loaded(slots, partial, clock())
                onLoaded(c)
            }
        }
    }

    /** Stops what is loading; later answers are not kept. What's loaded stays. */
    fun cancel() {
        generation++
        loading.values.forEach { it.cancel() }
        loading.clear()
    }

    /** [cancel], and forgets every answer (a catalog refresh, another login or profile). */
    fun forget() {
        cancel()
        cache.clear()
    }

    companion object {
        const val MAX_CONCURRENT = 2
        private const val CACHE_LIMIT = 240
    }
}
