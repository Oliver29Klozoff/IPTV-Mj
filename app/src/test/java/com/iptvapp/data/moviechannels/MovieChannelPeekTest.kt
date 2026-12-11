package com.iptvapp.data.moviechannels

import com.iptvapp.data.moviechannels.MovieChannelPeek.Entry
import com.iptvapp.data.moviechannels.MovieChannelPeek.Selection.Decision
import com.iptvapp.data.moviechannels.MovieChannels.Channel
import com.iptvapp.data.moviechannels.MovieChannels.Kind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MovieChannelPeekTest {

    private val channels = listOf(
        Channel("g:christmas", 1, "Christmas", Kind.GENRE, "christmas"),
        Channel("g:action", 2, "Action", Kind.GENRE, "action"),
        Channel("g:horror", 3, "Horror", Kind.GENRE, "horror"),
        Channel("v:31", 4, "|EN| ACTION/THRILLER", Kind.MOVIES, "31"),
        Channel("v:40", 5, "|EN| HORROR", Kind.MOVIES, "40"),
        Channel("v:41", 6, "|EN| 4K MOVIES", Kind.MOVIES, "41"),
        Channel("s:50", 7, "|EN| HORROR SERIES", Kind.SERIES, "50"),
    )
    private fun ch(key: String) = channels.first { it.key == key }

    private fun title(id: String, name: String, series: String? = null) =
        MovieChannels.Title(id, name, null, "mp4", null, seriesName = series)

    private fun airing(channel: Channel, start: Long, end: Long, next: Long? = null, name: String = "Film") =
        MovieChannels.Airing(
            channel,
            MovieChannelSchedule.Slot(title("v1", name), start, end),
            next?.let { MovieChannelSchedule.Slot(title("v2", "Next film"), end, it) },
        )

    // ── Lists ───────────────────────────────────────────────────────

    @Test
    fun tabsAreAllThenOneGenreEachInOrder() {
        val tabs = MovieChannelPeek.tabs(channels)
        assertEquals(listOf(null, "christmas", "action", "horror"), tabs.map { it.id })
        assertEquals(MovieChannelPeek.ALL_LABEL, tabs[0].label)
        // No genre channels: just All.
        assertEquals(listOf<String?>(null), MovieChannelPeek.tabs(channels.filter { it.kind != Kind.GENRE }).map { it.id })
    }

    @Test
    fun aGenreTabListsItsGenreChannelAndCategoriesByNumber() {
        val horror = MovieChannelPeek.tabs(channels).first { it.id == "horror" }
        assertEquals(listOf("g:horror", "v:40", "s:50"), MovieChannelPeek.rows(channels, horror).map { it.key })
        assertEquals(channels, MovieChannelPeek.rows(channels, MovieChannelPeek.Tab(null, "All")))
        // A tab with nothing in it (the season ended): every channel rather than an empty list.
        assertEquals(channels, MovieChannelPeek.rows(channels, MovieChannelPeek.Tab("western", "Western")))
    }

    @Test
    fun itOpensOnTheTabTheChannelWasPickedFrom() {
        val tabs = MovieChannelPeek.tabs(channels)
        assertEquals(3, MovieChannelPeek.startTab(tabs, channels, null, playerTab = "horror", playingKey = "v:40"))
        // Picked from All: All.
        assertEquals(0, MovieChannelPeek.startTab(tabs, channels, null, playerTab = null, playingKey = "v:40"))
        // The playing channel isn't in that tab (CH +/- then walks every channel): All.
        assertEquals(0, MovieChannelPeek.startTab(tabs, channels, null, playerTab = "horror", playingKey = "v:31"))
        // That genre is gone now (Christmas after the season): All.
        assertEquals(0, MovieChannelPeek.startTab(tabs, channels, null, playerTab = "western", playingKey = "v:40"))
    }

    @Test
    fun reopeningGoesBackToTheTabBrowsedLast() {
        val tabs = MovieChannelPeek.tabs(channels)
        val action = tabs.first { it.id == "action" }
        assertEquals(2, MovieChannelPeek.startTab(tabs, channels, action, playerTab = "horror", playingKey = "v:40"))
        // Unless that tab is gone after a refresh.
        val noAction = channels.filter { it.key != "g:action" }
        val fewer = MovieChannelPeek.tabs(noAction)
        assertEquals(fewer.indexOfFirst { it.id == "horror" }, MovieChannelPeek.startTab(fewer, noAction, action, "horror", "v:40"))
    }

    @Test
    fun focusGoesToThePlayingChannelThenTheHighlightedOneThenTheTop() {
        val rows = MovieChannelPeek.rows(channels, MovieChannelPeek.Tab("horror", "Horror"))
        assertEquals(1, MovieChannelPeek.focusIndex(rows, "v:40", "s:50"))
        assertEquals(2, MovieChannelPeek.focusIndex(rows, "v:31", "s:50"))
        assertEquals(0, MovieChannelPeek.focusIndex(rows, "v:31", null))
        assertEquals(-1, MovieChannelPeek.focusIndex(emptyList(), "v:40"))
    }

    @Test
    fun rowIdsFollowTheChannelKeyNotItsPlace() {
        val ids = MovieChannelPeek.StableIds()
        val horror = ids.of("v:40")
        val action = ids.of("v:31")
        assertNotEquals(horror, action)
        // Same channel in another tab or after a refresh renumbered it: same id.
        assertEquals(horror, ids.of("v:40"))
        // Keys are the identity, not the title on now or a movie id.
        val keys = channels.map { ids.of(it.key) }
        assertEquals(keys.size, keys.toSet().size)
    }

    // ── Picking ─────────────────────────────────────────────────────

    @Test
    fun highlightingNeverTunes() {
        val s = MovieChannelPeek.Selection("v:40")
        s.highlight("v:31")
        s.highlight("s:50")
        assertNull(s.pending)
        assertEquals("s:50", s.highlighted)
        assertEquals("v:40", s.playing)
    }

    @Test
    fun pickingThePlayingChannelJustCloses() {
        val s = MovieChannelPeek.Selection("v:40")
        assertEquals(Decision.Close, s.select("v:40"))
        assertNull(s.pending)
    }

    @Test
    fun pickingAnotherChannelTunesIt() {
        val s = MovieChannelPeek.Selection("v:40")
        assertEquals(Decision.Tune("s:50"), s.select("s:50"))
        assertEquals("s:50", s.pending)
    }

    @Test
    fun rapidPicksTuneOnlyOnce() {
        val s = MovieChannelPeek.Selection("v:40")
        assertEquals(Decision.Tune("s:50"), s.select("s:50"))
        assertEquals(Decision.Ignore, s.select("s:50"))
        assertEquals(Decision.Ignore, s.select("v:31"))
        assertEquals(Decision.Ignore, s.select("v:40"))
        // The pick didn't open a player (nothing on there): picks work again.
        s.clearPending()
        assertEquals(Decision.Tune("v:31"), s.select("v:31"))
    }

    // ── What's on ───────────────────────────────────────────────────

    @Test
    fun nowAndNextComeFromTheAiring() {
        val a = MovieChannels.Airing(
            ch("s:50"),
            MovieChannelSchedule.Slot(title("e1", "S1 E1 · Pilot", series = "Show"), 1_000L, 2_000L),
            MovieChannelSchedule.Slot(title("e2", "S1 E2 · Second", series = "Show"), 2_000L, 3_000L),
        )
        val shows = MovieChannelPeek.nowNext(a)
        assertEquals(MovieChannelPeek.Show("Show · S1 E1 · Pilot", 1_000L, 2_000L), shows.now)
        assertEquals(MovieChannelPeek.Show("Show · S1 E2 · Second", 2_000L, 3_000L), shows.next)
        assertNull(MovieChannelPeek.nowNext(airing(ch("v:40"), 0L, 10L)).next)
    }

    @Test
    fun anEntryGoesStaleWhenItsTitleEnds() {
        val on = Entry.On(MovieChannelPeek.nowNext(airing(ch("v:40"), 0L, 60_000L, 120_000L)))
        assertFalse(MovieChannelPeek.stale(on, 59_999L))
        // The boundary itself: the next title is on, so it's asked for again.
        assertTrue(MovieChannelPeek.stale(on, 60_000L))
        val none = Entry.Unavailable(1_000L)
        assertFalse(MovieChannelPeek.stale(none, 1_000L + MovieChannelPeek.RETRY_UNAVAILABLE_MS - 1))
        assertTrue(MovieChannelPeek.stale(none, 1_000L + MovieChannelPeek.RETRY_UNAVAILABLE_MS))
    }

    @Test
    fun onlyTheRowsAroundTheScreenAreAsked() {
        assertEquals(8..16, MovieChannelPeek.window(100, 10, 14, 2))
        assertEquals(0..5, MovieChannelPeek.window(6, 0, 4, 2))
        assertTrue(MovieChannelPeek.window(0, 0, 0, 2).isEmpty())
        assertTrue(MovieChannelPeek.window(10, -1, -1, 2).isEmpty())
    }

    @Test
    fun talkBackReadsTheRow() {
        val entry = Entry.On(MovieChannelPeek.nowNext(airing(ch("v:40"), 0L, 30 * 60_000L, 60 * 60_000L, name = "Halloween")))
        val said = MovieChannelPeek.describe(ch("v:40"), entry, playing = true, nowMs = 10 * 60_000L)
        assertEquals("Channel 5, |EN| HORROR, playing now, On now: Halloween, 20 min left, Next: Next film", said)
        assertTrue(MovieChannelPeek.describe(ch("v:40"), null, false, 0L).endsWith("Loading what's on"))
        assertTrue(MovieChannelPeek.describe(ch("v:40"), Entry.Unavailable(0L), false, 0L).endsWith("Nothing to show right now"))
    }

    // ── Loading ─────────────────────────────────────────────────────

    private class FakeSchedule(val clock: () -> Long) {
        val asked = ArrayList<String>()
        val gates = HashMap<String, CompletableDeferred<Unit>>()
        var running = 0
        var mostAtOnce = 0
        val answers = HashMap<String, (Long) -> MovieChannels.Airing?>()

        suspend fun airing(c: Channel): MovieChannels.Airing? {
            asked += c.key
            running++
            mostAtOnce = maxOf(mostAtOnce, running)
            try {
                gates[c.key]?.await()
                return answers[c.key]?.invoke(clock())
            } finally {
                running--
            }
        }
    }

    @Test
    fun atMostTwoChannelsLoadAtOnceAndNoneTwice() = runTest {
        var now = 0L
        val fake = FakeSchedule { now }
        val rows = channels.take(6)
        rows.forEach { c -> fake.gates[c.key] = CompletableDeferred(); fake.answers[c.key] = { airing(c, 0L, 60_000L) } }
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val loader = MovieChannelAiringLoader(scope, fake::airing, { now })
        val loaded = ArrayList<String>()
        loader.request(rows) { loaded += it.key }
        // The same rows again (a scroll back): nothing asked twice.
        loader.request(rows) { loaded += it.key }
        advanceUntilIdle()
        assertEquals(2, fake.asked.size)
        assertEquals(6, loader.inFlight)
        rows.forEach { fake.gates.getValue(it.key).complete(Unit) }
        advanceUntilIdle()
        assertEquals(2, fake.mostAtOnce)
        assertEquals(rows.map { it.key }.sorted(), fake.asked.sorted())
        assertEquals(rows.map { it.key }.sorted(), loaded.sorted())
        assertTrue(rows.all { loader.entry(it) is Entry.On })
        scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
    }

    @Test
    fun scrollingAwayCancelsRowsLeftBehindSoTheNewOnesLoadFirst() = runTest {
        val now = 0L
        val fake = FakeSchedule { now }
        val rows = channels.take(6)
        rows.forEach { c -> fake.gates[c.key] = CompletableDeferred(); fake.answers[c.key] = { airing(c, 0L, 60_000L) } }
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val loader = MovieChannelAiringLoader(scope, fake::airing, { now })
        loader.request(rows.take(4)) {}
        advanceUntilIdle()
        assertEquals(listOf("g:christmas", "g:action"), fake.asked)
        // Scrolled down: only the last two rows are wanted now.
        loader.request(rows.drop(4)) {}
        advanceUntilIdle()
        // The two rows left behind were cancelled mid-load, the queued ones never asked.
        assertEquals(2, fake.running)
        assertEquals(listOf("g:christmas", "g:action", "v:40", "v:41"), fake.asked)
        assertEquals(2, loader.inFlight)
        rows.forEach { fake.gates.getValue(it.key).complete(Unit) }
        advanceUntilIdle()
        assertTrue(rows.drop(4).all { loader.entry(it) is Entry.On })
        assertTrue(rows.take(4).all { loader.entry(it) == null })
        scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
    }

    @Test
    fun aFullCacheDropsRowsAwayFromTheScreenNotTheOnesOnIt() = runTest {
        val now = 0L
        val fake = FakeSchedule { now }
        channels.forEach { c -> fake.answers[c.key] = { airing(c, 0L, 60_000L) } }
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val loader = MovieChannelAiringLoader(scope, fake::airing, { now }, cacheLimit = 4)
        loader.request(channels.take(4)) {}
        advanceUntilIdle()
        // Scrolled on: the cache is full when these arrive.
        val onScreen = channels.drop(4)
        loader.request(onScreen) {}
        advanceUntilIdle()
        assertTrue(onScreen.all { loader.entry(it) is Entry.On })
        assertTrue(channels.take(4).all { loader.entry(it) == null })
        scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
    }

    @Test
    fun closingCancelsWhatIsLoadingAndALateAnswerIsDropped() = runTest {
        var now = 0L
        val fake = FakeSchedule { now }
        val c = ch("v:40")
        fake.gates[c.key] = CompletableDeferred()
        fake.answers[c.key] = { airing(c, 0L, 60_000L) }
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val loader = MovieChannelAiringLoader(scope, fake::airing, { now })
        val loaded = ArrayList<String>()
        loader.request(listOf(c)) { loaded += it.key }
        advanceUntilIdle()
        assertEquals(1, fake.running)
        loader.forget()
        advanceUntilIdle()
        // The fetch was cancelled, not left running.
        assertEquals(0, fake.running)
        fake.gates.getValue(c.key).complete(Unit)
        advanceUntilIdle()
        assertTrue(loaded.isEmpty())
        assertNull(loader.entry(c))
        scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
    }

    @Test
    fun anAnswerForATabLeftBehindIsNotKept() = runTest {
        var now = 0L
        // A fetch that can't be cancelled part-way (already past its last suspension) still lands late.
        val c = ch("v:40")
        val release = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val loader = MovieChannelAiringLoader(scope, {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { release.await() }
            airing(it, 0L, 60_000L)
        }, { now })
        val loaded = ArrayList<String>()
        loader.request(listOf(c)) { loaded += it.key }
        advanceUntilIdle()
        loader.cancel() // tab change
        release.complete(Unit)
        advanceUntilIdle()
        assertTrue(loaded.isEmpty())
        assertNull(loader.entry(c))
        scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
    }

    @Test
    fun aTitleEndingIsAskedForAgainAndTheNextOneShows() = runTest {
        var now = 0L
        val fake = FakeSchedule { now }
        val c = ch("v:40")
        // The schedule engine moves on by the clock: Film until 60 s, Next film after.
        fake.answers[c.key] = { at -> if (at < 60_000L) airing(c, 0L, 60_000L, 120_000L) else airing(c, 60_000L, 120_000L, name = "Next film") }
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val loader = MovieChannelAiringLoader(scope, fake::airing, { now })
        loader.request(listOf(c)) {}
        advanceUntilIdle()
        assertEquals("Film", (loader.entry(c) as Entry.On).shows.now.title)
        now = 30_000L
        assertFalse(loader.dropStale(listOf(c)))
        loader.request(listOf(c)) {}
        advanceUntilIdle()
        assertEquals(1, fake.asked.size)
        now = 60_000L
        assertTrue(loader.dropStale(listOf(c)))
        loader.request(listOf(c)) {}
        advanceUntilIdle()
        assertEquals(2, fake.asked.size)
        assertEquals("Next film", (loader.entry(c) as Entry.On).shows.now.title)
        scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
    }

    @Test
    fun aChannelWithNothingIsNotAskedOnEveryScroll() = runTest {
        var now = 0L
        val fake = FakeSchedule { now }
        val c = ch("v:41")
        var failNext = true
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val loader = MovieChannelAiringLoader(scope, {
            fake.asked += it.key
            if (failNext) { failNext = false; throw java.io.IOException("provider down") }
            null
        }, { now })
        loader.request(listOf(c)) {}
        advanceUntilIdle()
        // A failure is shown as nothing on, not an error, and not asked again straight away.
        assertTrue(loader.entry(c) is Entry.Unavailable)
        repeat(5) { now += 10_000L; loader.request(listOf(c)) {}; advanceUntilIdle() }
        assertEquals(1, fake.asked.size)
        now += MovieChannelPeek.RETRY_UNAVAILABLE_MS
        loader.request(listOf(c)) {}
        advanceUntilIdle()
        assertEquals(2, fake.asked.size)
        scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
    }

    @Test
    fun aCatalogRefreshForgetsEveryAnswer() = runTest {
        val now = 0L
        val fake = FakeSchedule { now }
        val c = ch("v:40")
        fake.answers[c.key] = { airing(c, 0L, 60_000L) }
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val loader = MovieChannelAiringLoader(scope, fake::airing, { now })
        loader.request(listOf(c)) {}
        advanceUntilIdle()
        loader.forget()
        assertNull(loader.entry(c))
        loader.request(listOf(c)) {}
        advanceUntilIdle()
        assertEquals(2, fake.asked.size)
        scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
    }
}
