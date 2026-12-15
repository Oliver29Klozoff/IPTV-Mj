package com.iptvapp.data.moviechannels

import com.iptvapp.data.moviechannels.MovieChannelGuide.Action
import com.iptvapp.data.moviechannels.MovieChannelGuide.Day
import com.iptvapp.data.moviechannels.MovieChannelGuide.TuneCheck
import com.iptvapp.data.moviechannels.MovieChannelLineupLoader.Cell
import com.iptvapp.data.moviechannels.MovieChannelLineupLoader.Row
import com.iptvapp.data.moviechannels.MovieChannelPeek.Selection.Decision
import com.iptvapp.data.moviechannels.MovieChannels.Channel
import com.iptvapp.data.moviechannels.MovieChannels.Kind
import com.iptvapp.ui.guide.GuideFocus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class MovieChannelGuideTest {

    private val ny = ZoneId.of("America/New_York")
    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int = 0, zone: ZoneId = ny) =
        LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()
    private val min = 60_000L
    private val hour = 60 * min

    private val channels = listOf(
        Channel("g:action", 1, "Action", Kind.GENRE, "action"),
        Channel("g:horror", 2, "Horror", Kind.GENRE, "horror"),
        Channel("v:31", 3, "|EN| ACTION/THRILLER", Kind.MOVIES, "31"),
        Channel("v:40", 4, "|EN| HORROR", Kind.MOVIES, "40"),
        Channel("v:41", 5, "|EN| 4K MOVIES", Kind.MOVIES, "41"),
        Channel("s:50", 6, "|EN| HORROR SERIES", Kind.SERIES, "50"),
    )

    private fun title(id: String) = MovieChannels.Title(id, "Film $id", null, "mp4", null)
    private fun slot(id: String, start: Long, end: Long) = MovieChannelSchedule.Slot(title(id), start, end)

    /** Back-to-back slots of [lengthsMin] minutes from [start]. */
    private fun spans(start: Long, vararg lengthsMin: Int): List<Pair<Long, Long>> {
        var t = start
        return lengthsMin.map { m -> (t to t + m * min).also { t += m * min } }
    }

    // ── The day ─────────────────────────────────────────────────────

    @Test
    fun aGuidePageIsTheScheduleDayFrom5amTo5am() {
        val days = MovieChannelGuide.days(at(2026, 12, 12, 21), ny)
        assertEquals(2, days.size)
        assertEquals(Day(at(2026, 12, 12, 5), at(2026, 12, 13, 5)), days[0])
        // Tomorrow starts where today ends.
        assertEquals(Day(at(2026, 12, 13, 5), at(2026, 12, 14, 5)), days[1])
    }

    @Test
    fun before5amIsStillYesterdaysPageAnd5amStartsTheNextOne() {
        assertEquals(at(2026, 12, 12, 5), MovieChannelGuide.days(at(2026, 12, 13, 4, 59), ny)[0].startMs)
        assertEquals(at(2026, 12, 13, 5), MovieChannelGuide.days(at(2026, 12, 13, 5, 0), ny)[0].startMs)
        // The page shown matches the one MovieChannels builds its line-up for.
        val now = at(2026, 12, 13, 2)
        assertEquals(MovieChannelSchedule.dayStartMs(now, ny), MovieChannelGuide.days(now, ny)[0].startMs)
    }

    @Test
    fun theNightTheClocksGoBackIsA25HourPageAndSpringForwardA23HourOne() {
        val px = 3f
        val fallBack = MovieChannelGuide.days(at(2026, 10, 31, 22), ny)[0]
        assertEquals(25 * hour, fallBack.endMs - fallBack.startMs)
        assertEquals((25 * 60 * px).toInt(), MovieChannelGuide.width(fallBack, px))
        // Half-hour marks in real time: 50 of them, the repeated hour included.
        assertEquals(50, MovieChannelGuide.rulerMarks(fallBack).size)

        val springForward = MovieChannelGuide.days(at(2026, 3, 7, 22), ny)[0]
        assertEquals(23 * hour, springForward.endMs - springForward.startMs)
        assertEquals(46, MovieChannelGuide.rulerMarks(springForward).size)
        // Tomorrow's page is an ordinary 24 hours again.
        val after = MovieChannelGuide.days(at(2026, 3, 7, 22), ny)[1]
        assertEquals(24 * hour, after.endMs - after.startMs)
    }

    @Test
    fun switchingDaysKeepsTheClockTimeEvenAcrossAClockChange() {
        val ordinary = MovieChannelGuide.days(at(2026, 12, 12, 21), ny)
        assertEquals(at(2026, 12, 13, 21), MovieChannelGuide.sameClockTime(at(2026, 12, 12, 21), ordinary[0], ordinary[1], ny))
        assertEquals(at(2026, 12, 12, 21), MovieChannelGuide.sameClockTime(at(2026, 12, 13, 21), ordinary[1], ordinary[0], ny))
        // Spring forward (Sun 8 Mar 2026, 2 a.m. -> 3 a.m.): 4 a.m. Sunday is 4 a.m. Monday, not 3.
        val spring = MovieChannelGuide.days(at(2026, 3, 7, 22), ny)
        assertEquals(at(2026, 3, 9, 4), MovieChannelGuide.sameClockTime(at(2026, 3, 8, 4), spring[0], spring[1], ny))
        // Fall back (Sun 1 Nov 2026): 9 p.m. Saturday is 9 p.m. Sunday.
        val fall = MovieChannelGuide.days(at(2026, 10, 31, 22), ny)
        assertEquals(at(2026, 11, 1, 21), MovieChannelGuide.sameClockTime(at(2026, 10, 31, 21), fall[0], fall[1], ny))
        // Always inside the page it lands on.
        val moved = MovieChannelGuide.sameClockTime(ordinary[0].endMs - 1, ordinary[0], ordinary[1], ny)
        assertTrue(moved in ordinary[1].startMs until ordinary[1].endMs)
    }

    @Test
    fun aTouchScrollIsWhatTheNextDayOpensOn() {
        val day = Day(0L, 24 * hour)
        // Remote focus at 3:00, still on screen (scrolled to 2:00, 1000 px = 5.5 h wide): kept.
        assertEquals(3 * hour, MovieChannelGuide.browsedTime(3 * hour, day, 3f, scrollX = 360, visibleWidth = 1000, leadPx = 90))
        // Swiped on to 10:00 by touch: the anchor is off screen, so 10:00 plus the 30 min lead.
        val browsed = MovieChannelGuide.browsedTime(3 * hour, day, 3f, scrollX = 1800, visibleWidth = 1000, leadPx = 90)
        assertEquals(10 * hour + 30 * min, browsed)
        // Scrolling back to that time puts the view where it was.
        assertEquals(1800, MovieChannelGuide.scrollTo(browsed, day, 3f, leadPx = 90, visibleWidth = 1000))
        // No anchor yet (touch from the start): the screen decides.
        assertEquals(30 * min, MovieChannelGuide.browsedTime(null, day, 3f, 0, 1000, 90))
        assertEquals(10 * hour, MovieChannelGuide.timeAt(1800, day, 3f))
    }

    @Test
    fun aLineupRunningPastTheClockChangeStillMeetsEdgeToEdge() = runTest {
        val day = MovieChannelGuide.days(at(2026, 10, 31, 22), ny)[0]
        val slots = MovieChannelSchedule.lineup(listOf("a", "b", "c"), day.startMs, day.endMs, MovieChannelSchedule.DEFAULT_MOVIE_SEC) { 100 * 60 }
        val blocks = MovieChannelGuide.blocks(slots.map { it.startMs to it.endMs }, day, 3f)
        assertEquals(slots.size, blocks.size)
        blocks.zipWithNext().forEach { (a, b) -> assertEquals(a.left + a.width, b.left) }
        assertEquals(MovieChannelGuide.width(day, 3f), blocks.last().left + blocks.last().width)
    }

    // ── Blocks ──────────────────────────────────────────────────────

    @Test
    fun blocksAreAsWideAsTheirRunningTimes() {
        val day = Day(0L, 24 * hour)
        val blocks = MovieChannelGuide.blocks(spans(0L, 120, 105, 45), day, 3f)
        assertEquals(listOf(0, 360, 675), blocks.map { it.left })
        assertEquals(listOf(360, 315, 135), blocks.map { it.width })
    }

    @Test
    fun oddPixelScalesNeverDriftFromTheRuler() {
        // 2.625 px a minute (3.5 dp at 0.75): rounding each width on its own would add up.
        val px = 2.625f
        val day = Day(0L, 24 * hour)
        val lengths = IntArray(30) { 47 }
        val blocks = MovieChannelGuide.blocks(spans(0L, *lengths), day, px)
        blocks.zipWithNext().forEach { (a, b) -> assertEquals(a.left + a.width, b.left) }
        blocks.forEach { assertEquals(MovieChannelGuide.x(it.startMs, 0L, px), it.left) }
        // A block starting on a half hour lines up with that ruler mark exactly.
        val onMark = MovieChannelGuide.blocks(spans(0L, 30, 60, 90), day, px)
        val marks = MovieChannelGuide.rulerMarks(day).map { MovieChannelGuide.x(it, day.startMs, px) }
        onMark.forEach { assertTrue(it.left in marks) }
    }

    @Test
    fun blocksAreClippedToThePageAndOutsideOnesLeftOut() {
        val day = Day(10 * hour, 20 * hour)
        val blocks = MovieChannelGuide.blocks(
            listOf(8 * hour to 11 * hour, 11 * hour to 19 * hour, 19 * hour to 22 * hour, 22 * hour to 23 * hour), day, 1f,
        )
        assertEquals(listOf(0, 1, 2), blocks.map { it.index })
        assertEquals(10 * hour, blocks[0].startMs)
        assertEquals(60, blocks[0].width)
        assertEquals(20 * hour, blocks[2].endMs)
        assertEquals(600, blocks.last().left + blocks.last().width)
    }

    @Test
    fun missingRunningTimesUseTheDefaultsSoTheDayStillFills() = runTest {
        val day = Day(at(2026, 12, 12, 5), at(2026, 12, 13, 5))
        val slots = MovieChannelSchedule.lineup((1..20).map { "m$it" }, day.startMs, day.endMs, MovieChannelSchedule.DEFAULT_MOVIE_SEC) { null }
        val blocks = MovieChannelGuide.blocks(slots.map { it.startMs to it.endMs }, day, 3f)
        assertEquals(12, blocks.size)
        assertTrue(blocks.all { it.width == 360 })
        // Implausible running times (a trailer, a typo) are treated as unknown too.
        val odd = MovieChannelSchedule.lineup(listOf("a", "b"), day.startMs, day.endMs, MovieChannelSchedule.DEFAULT_MOVIE_SEC) { if (it == "a") 120 else 900 * 3600 }
        assertTrue(odd.all { it.endMs - it.startMs == 2 * hour })
    }

    @Test
    fun anEmptyScheduleHasNoBlocksAndNowhereToFocus() = runTest {
        val day = Day(0L, 24 * hour)
        val slots = MovieChannelSchedule.lineup(emptyList<String>(), day.startMs, day.endMs, MovieChannelSchedule.DEFAULT_MOVIE_SEC) { null }
        assertTrue(slots.isEmpty())
        val blocks = MovieChannelGuide.blocks(emptyList(), day, 3f)
        assertTrue(blocks.isEmpty())
        assertEquals(-1, MovieChannelGuide.focusIndex(blocks, 5 * hour))
    }

    @Test
    fun theProgrammeShownOnNowIsTheOneTheScheduleIsPlaying() = runTest {
        val day = Day(at(2026, 12, 12, 5), at(2026, 12, 13, 5))
        val lengths = mapOf("a" to 95, "b" to 130, "c" to 88, "d" to 101)
        val slots = MovieChannelSchedule.lineup(listOf("a", "b", "c", "d"), day.startMs, day.endMs, MovieChannelSchedule.DEFAULT_MOVIE_SEC) {
            lengths.getValue(it) * 60
        }
        val now = at(2026, 12, 12, 21, 17)
        val blocks = MovieChannelGuide.blocks(slots.map { it.startMs to it.endMs }, day, 3f)
        val onNow = blocks.single { MovieChannelGuide.action(it.startMs, it.endMs, now) == Action.Watch }
        assertEquals(MovieChannelSchedule.playingAt(slots, now), slots[onNow.index])
    }

    // ── The now-line and scrolling ──────────────────────────────────

    @Test
    fun theNowLineSitsAtTheCurrentTimeLessTheScroll() {
        val day = Day(0L, 24 * hour)
        assertEquals(540, MovieChannelGuide.nowLineX(3 * hour, day, 3f, scrollX = 0, visibleWidth = 1000))
        assertEquals(240, MovieChannelGuide.nowLineX(3 * hour, day, 3f, scrollX = 300, visibleWidth = 1000))
        // Scrolled away, or not on this page (tomorrow): no line.
        assertNull(MovieChannelGuide.nowLineX(3 * hour, day, 3f, scrollX = 600, visibleWidth = 1000))
        assertNull(MovieChannelGuide.nowLineX(3 * hour, day, 3f, scrollX = 0, visibleWidth = 500))
        assertNull(MovieChannelGuide.nowLineX(25 * hour, day, 3f, 0, 10_000))
        assertNull(MovieChannelGuide.nowLineX(-1L, day, 3f, 0, 10_000))
    }

    @Test
    fun aFilmThatBeganOffScreenShowsItsTitleAtTheScreenEdge() {
        // A 2-hour film at 3 px a minute (0..360), scrolled 270 px in: the title moves 270 px in.
        assertEquals(270, MovieChannelGuide.labelInset(left = 0, width = 360, scrollX = 270, keepPx = 80))
        // Never so far that the title has under 80 px left.
        assertEquals(280, MovieChannelGuide.labelInset(left = 0, width = 360, scrollX = 340, keepPx = 80))
        // A block starting on screen, or narrower than the room needed, keeps its title at its start.
        assertEquals(0, MovieChannelGuide.labelInset(left = 400, width = 360, scrollX = 270, keepPx = 80))
        assertEquals(0, MovieChannelGuide.labelInset(left = 0, width = 60, scrollX = 30, keepPx = 80))
    }

    @Test
    fun scrollingToATimeLeavesALeadAndStaysInsideTheDay() {
        val day = Day(0L, 24 * hour)
        assertEquals(3 * 180 - 90, MovieChannelGuide.scrollTo(3 * hour, day, 3f, leadPx = 90, visibleWidth = 1000))
        assertEquals(0, MovieChannelGuide.scrollTo(10 * min, day, 3f, leadPx = 90, visibleWidth = 1000))
        assertEquals(24 * 180 - 1000, MovieChannelGuide.scrollTo(23 * hour + 50 * min, day, 3f, leadPx = 90, visibleWidth = 1000))
    }

    // ── Focus ───────────────────────────────────────────────────────

    @Test
    fun upAndDownKeepTheTimeAcrossChannelsWithDifferentLengths() {
        val day = Day(0L, 24 * hour)
        val films = MovieChannelGuide.blocks(spans(0L, 120, 120, 120), day, 3f)
        val episodes = MovieChannelGuide.blocks(spans(0L, 45, 45, 45, 45, 45, 45, 45, 45), day, 3f)
        // Right twice in the episodes row: the viewer is at 1:30.
        var anchor: Long? = null
        anchor = GuideFocus.anchorAfterFocus(anchor, episodes[2].startMs, episodes[2].endMs, nowMs = 10 * hour)
        assertEquals(90 * min, anchor)
        // Up to the films: the 0:00-2:00 film, and the time stays 1:30 ...
        assertEquals(0, MovieChannelGuide.focusIndex(films, anchor))
        // ... so Down again lands back on the same episode, not the one at 0:00.
        assertEquals(2, MovieChannelGuide.focusIndex(episodes, anchor))
        // Right in the films row moves the time to that film.
        anchor = GuideFocus.anchorAfterFocus(anchor, films[1].startMs, films[1].endMs, nowMs = 10 * hour)
        assertEquals(120 * min, anchor)
        assertEquals(2, MovieChannelGuide.focusIndex(episodes, anchor))
    }

    @Test
    fun aSliverAt5amIsDrawnButNotStoppedOn() {
        val day = Day(0L, 3 * hour)
        val blocks = MovieChannelGuide.blocks(listOf(0L to 3 * hour - 30_000L, 3 * hour - 30_000L to 4 * hour), day, 3f)
        assertEquals(2, blocks.size)
        assertFalse(blocks[1].focusable)
        assertEquals(0, MovieChannelGuide.focusIndex(blocks, 3 * hour - 10_000L))
    }

    @Test
    fun rightOffTheLastProgrammeGoesToTomorrowAndLeftOffTheFirstComesBack() {
        val days = MovieChannelGuide.days(at(2026, 12, 12, 21), ny)
        assertEquals(1, MovieChannelGuide.dayAcross(0, 1, days.size))
        assertEquals(0, MovieChannelGuide.dayAcross(1, -1, days.size))
        // The guide shows two days: no further either way.
        assertNull(MovieChannelGuide.dayAcross(1, 1, days.size))
        assertNull(MovieChannelGuide.dayAcross(0, -1, days.size))
        assertEquals(days[1].startMs, MovieChannelGuide.anchorAcross(days[1], 1))
        assertEquals(days[0].endMs - min, MovieChannelGuide.anchorAcross(days[0], -1))
    }

    // ── Picking ─────────────────────────────────────────────────────

    @Test
    fun onlyTheProgrammeOnNowCanBeWatched() {
        assertEquals(Action.Watch, MovieChannelGuide.action(10 * min, 20 * min, 10 * min))
        assertEquals(Action.Watch, MovieChannelGuide.action(10 * min, 20 * min, 20 * min - 1))
        assertEquals(Action.Later(5 * min), MovieChannelGuide.action(10 * min, 20 * min, 5 * min))
        // Over: no catch-up, whatever the provider keeps.
        assertEquals(Action.Ended, MovieChannelGuide.action(10 * min, 20 * min, 20 * min))
    }

    @Test
    fun watchNowPlaysOnlyWhatTheGuideShowed() {
        // The same airing.
        assertEquals(TuneCheck.SAME, MovieChannelGuide.checkTune("v1", 0L, 100 * min, "v2", "v1", 0L))
        // Its last minute: the channel has moved on to the next title the guide shows.
        assertEquals(TuneCheck.NEXT, MovieChannelGuide.checkTune("v1", 0L, 100 * min, "v2", "v2", 100 * min))
        assertEquals(TuneCheck.NEXT, MovieChannelGuide.checkTune("v1", 0L, 100 * min, null, "v9", 100 * min))
        // A refresh moved the schedule: something else is on, or on next.
        assertEquals(TuneCheck.CHANGED, MovieChannelGuide.checkTune("v1", 0L, 100 * min, "v2", "v7", 0L))
        assertEquals(TuneCheck.CHANGED, MovieChannelGuide.checkTune("v1", 0L, 100 * min, "v2", "v1", 20 * min))
        assertEquals(TuneCheck.CHANGED, MovieChannelGuide.checkTune("v1", 0L, 100 * min, "v2", "v7", 100 * min))
    }

    @Test
    fun aSecondWatchNowWhileTheFirstIsTuningDoesNothing() {
        val picks = MovieChannelPeek.Selection(null)
        assertEquals(Decision.Tune("v:40"), picks.select("v:40"))
        assertEquals(Decision.Ignore, picks.select("v:40"))
        assertEquals(Decision.Ignore, picks.select("v:31"))
        picks.clearPending()
        assertEquals(Decision.Tune("v:31"), picks.select("v:31"))
        // The Quick Peek's own use is unchanged: the playing channel just closes.
        assertEquals(Decision.Close, MovieChannelPeek.Selection("v:40").select("v:40"))
    }

    @Test
    fun durationsReadNaturally() {
        assertEquals("45 min", MovieChannelGuide.durationLabel(45 * min))
        assertEquals("2 h", MovieChannelGuide.durationLabel(120 * min))
        assertEquals("1 h 54 min", MovieChannelGuide.durationLabel(114 * min))
        assertEquals("1 min", MovieChannelGuide.durationLabel(5_000L))
    }

    @Test
    fun theListStaysTheDefaultUntilTheGuideIsPicked() {
        assertEquals(MovieChannelGuide.Layout.LIST, MovieChannelGuide.layoutOf(null))
        assertEquals(MovieChannelGuide.Layout.LIST, MovieChannelGuide.layoutOf("tiles"))
        assertEquals(MovieChannelGuide.Layout.GRID, MovieChannelGuide.layoutOf(MovieChannelGuide.Layout.GRID.name))
        assertEquals(MovieChannelGuide.Layout.LIST, MovieChannelGuide.layoutOf(MovieChannelGuide.Layout.LIST.name))
    }

    @Test
    fun genreFiltersListTheSameRowsAsTheListAndQuickPeek() {
        val horror = MovieChannelPeek.tabs(channels).first { it.id == "horror" }
        assertEquals(listOf("g:horror", "v:40", "s:50"), MovieChannelPeek.rows(channels, horror).map { it.key })
        assertEquals(MovieChannels.channelsInTab(channels, "horror"), MovieChannelPeek.rows(channels, horror))
    }

    // ── Loading ─────────────────────────────────────────────────────

    private class FakeLineups {
        val asked = ArrayList<Cell>()
        val gates = HashMap<Cell, CompletableDeferred<Unit>>()
        var running = 0
        var mostAtOnce = 0
        val answers = HashMap<Cell, () -> List<MovieChannelSchedule.Slot<MovieChannels.Title>>>()

        suspend fun lineup(c: Cell): List<MovieChannelSchedule.Slot<MovieChannels.Title>> {
            asked += c
            running++
            mostAtOnce = maxOf(mostAtOnce, running)
            try {
                gates[c]?.await()
                return answers[c]?.invoke() ?: emptyList()
            } finally {
                running--
            }
        }
    }

    private val today = 0L
    private val tomorrow = 24 * hour
    private fun cells(day: Long, list: List<Channel> = channels) = list.map { Cell(it, day) }
    private fun TestScope.loaderScope() = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
    private fun CoroutineScope.stop() = coroutineContext[Job]!!.cancel()

    @Test
    fun atMostTwoRowsLoadAtOnceAndNoneTwice() = runTest {
        val fake = FakeLineups()
        val rows = cells(today)
        rows.forEach { c -> fake.gates[c] = CompletableDeferred(); fake.answers[c] = { listOf(slot(c.channel.key, 0L, hour)) } }
        val scope = loaderScope()
        val loader = MovieChannelLineupLoader(scope, fake::lineup, { 0L })
        val loaded = ArrayList<Cell>()
        loader.request("A", rows) { loaded += it }
        loader.request("A", rows) { loaded += it }
        advanceUntilIdle()
        assertEquals(2, fake.asked.size)
        assertEquals(rows.size, loader.inFlight)
        rows.forEach { fake.gates.getValue(it).complete(Unit) }
        advanceUntilIdle()
        assertEquals(2, fake.mostAtOnce)
        assertEquals(rows.toSet(), fake.asked.toSet())
        assertEquals(rows.size, fake.asked.size)
        assertEquals(rows.toSet(), loaded.toSet())
        assertTrue(rows.all { loader.row(it) is Row.Loaded })
        scope.stop()
    }

    @Test
    fun changingDayOrGenreCancelsTheRowsLeftBehind() = runTest {
        val fake = FakeLineups()
        val day0 = cells(today)
        val day1 = cells(tomorrow, channels.take(2))
        (day0 + day1).forEach { c -> fake.gates[c] = CompletableDeferred(); fake.answers[c] = { listOf(slot("x", c.dayStartMs, c.dayStartMs + hour)) } }
        val scope = loaderScope()
        val loader = MovieChannelLineupLoader(scope, fake::lineup, { 0L })
        loader.request("A", day0) {}
        advanceUntilIdle()
        assertEquals(day0.size, loader.inFlight)
        // Tomorrow: today's rows stop loading; tomorrow's go first.
        loader.request("A", day1) {}
        assertEquals(day1.size, loader.inFlight)
        (day0 + day1).forEach { fake.gates.getValue(it).complete(Unit) }
        advanceUntilIdle()
        assertTrue(day1.all { loader.row(it) is Row.Loaded })
        assertTrue(day0.all { loader.row(it) == null })
        // A row is asked for its own day: tomorrow's line-up is tomorrow's.
        assertTrue(fake.asked.filter { it in day1 }.all { it.dayStartMs == tomorrow })
        scope.stop()
    }

    @Test
    fun aCatalogRefreshThrowsAwayAnswersStillOnTheirWay() = runTest {
        val fake = FakeLineups()
        val c = Cell(channels[0], today)
        fake.gates[c] = CompletableDeferred()
        fake.answers[c] = { listOf(slot("old", 0L, hour)) }
        val scope = loaderScope()
        val loader = MovieChannelLineupLoader(scope, fake::lineup, { 0L })
        val loaded = ArrayList<Cell>()
        loader.request("A", listOf(c)) { loaded += it }
        advanceUntilIdle()
        loader.forget()
        fake.gates.getValue(c).complete(Unit)
        advanceUntilIdle()
        assertNull(loader.row(c))
        assertTrue(loaded.isEmpty())
        // Asked again, the new catalog's answer is the one kept.
        fake.gates.remove(c)
        fake.answers[c] = { listOf(slot("new", 0L, hour)) }
        loader.request("A", listOf(c)) { loaded += it }
        advanceUntilIdle()
        assertEquals("new", ((loader.row(c) as Row.Loaded).slots.single().item.id))
        scope.stop()
    }

    @Test
    fun anotherLoginNeverSeesThePreviousOnesSchedule() = runTest {
        val fake = FakeLineups()
        val c = Cell(channels[2], today)
        val scope = loaderScope()
        val loader = MovieChannelLineupLoader(scope, fake::lineup, { 0L })
        fake.answers[c] = { listOf(slot("providerA-film", 0L, hour)) }
        loader.request("A|false", listOf(c)) {}
        advanceUntilIdle()
        assertEquals("providerA-film", (loader.row(c) as Row.Loaded).slots.single().item.id)
        // Provider B (or a kids-safe profile) asks for the same channel key: A's answer is gone.
        fake.gates[c] = CompletableDeferred()
        fake.answers[c] = { listOf(slot("providerB-film", 0L, hour)) }
        loader.request("B|false", listOf(c)) {}
        assertNull(loader.row(c))
        assertEquals("B|false", loader.owner)
        // An answer started under A and arriving after the switch is not kept either.
        val d = Cell(channels[3], today)
        fake.gates[d] = CompletableDeferred()
        fake.answers[d] = { listOf(slot("providerA-late", 0L, hour)) }
        loader.request("B|false", listOf(c, d)) {}
        advanceUntilIdle()
        loader.request("A|true", listOf(c)) {}
        fake.gates.getValue(d).complete(Unit)
        advanceUntilIdle()
        assertNull(loader.row(d))
        scope.stop()
    }

    @Test
    fun aRowWithNothingScheduledIsAskedAgainAfterFiveMinutesAndALoadedOneNever() = runTest {
        var now = 0L
        val fake = FakeLineups()
        val empty = Cell(channels[0], today)
        val full = Cell(channels[1], today)
        fake.answers[full] = { listOf(slot("f", 0L, 24 * hour)) }
        val scope = loaderScope()
        val loader = MovieChannelLineupLoader(scope, fake::lineup, { now })
        loader.request("A", listOf(empty, full)) {}
        advanceUntilIdle()
        assertTrue(loader.row(empty) is Row.Empty)
        now += MovieChannelPeek.RETRY_UNAVAILABLE_MS - 1
        loader.request("A", listOf(empty, full)) {}
        advanceUntilIdle()
        assertEquals(2, fake.asked.size)
        now += 1
        loader.request("A", listOf(empty, full)) {}
        advanceUntilIdle()
        assertEquals(listOf(empty, full, empty), fake.asked)
        scope.stop()
    }

    @Test
    fun aRowBuiltWithoutEverythingIsShownThenAskedAgainAfterFiveMinutes() = runTest {
        var now = 0L
        var settled = false
        val fake = FakeLineups()
        val c = Cell(channels[0], today)
        fake.answers[c] = { listOf(slot(if (settled) "with-series" else "movies-only", 0L, 24 * hour)) }
        val scope = loaderScope()
        val loader = MovieChannelLineupLoader(scope, fake::lineup, { now }, kept = { settled })
        loader.request("A", listOf(c)) {}
        advanceUntilIdle()
        assertTrue((loader.row(c) as Row.Loaded).partial)
        settled = true
        now += MovieChannelPeek.RETRY_UNAVAILABLE_MS - 1
        loader.request("A", listOf(c)) {}
        advanceUntilIdle()
        assertEquals(1, fake.asked.size)
        now += 1
        loader.request("A", listOf(c)) {}
        advanceUntilIdle()
        val row = loader.row(c) as Row.Loaded
        assertEquals("with-series", row.slots.single().item.id)
        assertFalse(row.partial)
        // Kept now: never asked again.
        now += 10 * MovieChannelPeek.RETRY_UNAVAILABLE_MS
        loader.request("A", listOf(c)) {}
        advanceUntilIdle()
        assertEquals(2, fake.asked.size)
        scope.stop()
    }

    @Test
    fun aFullCacheKeepsTheRowsOnScreen() = runTest {
        val fake = FakeLineups()
        val all = cells(today) + cells(tomorrow)
        all.forEach { c -> fake.answers[c] = { listOf(slot("x", 0L, hour)) } }
        val scope = loaderScope()
        val loader = MovieChannelLineupLoader(scope, fake::lineup, { 0L }, cacheLimit = 4)
        loader.request("A", all.take(4)) {}
        advanceUntilIdle()
        val window = all.drop(4).take(3)
        loader.request("A", window) {}
        advanceUntilIdle()
        assertTrue(window.all { loader.row(it) is Row.Loaded })
        scope.stop()
    }

    @Test
    fun aFailedLoadShowsNothingScheduledRatherThanBreaking() = runTest {
        val c = Cell(channels[0], today)
        val scope = loaderScope()
        val loader = MovieChannelLineupLoader(scope, { throw IllegalStateException("provider down") }, { 0L })
        val loaded = ArrayList<Cell>()
        loader.request("A", listOf(c)) { loaded += it }
        advanceUntilIdle()
        assertTrue(loader.row(c) is Row.Empty)
        assertEquals(listOf(c), loaded)
        scope.stop()
    }
}
