package com.iptvapp.watch

import com.iptvapp.data.watch.ViewingSession
import com.iptvapp.data.watch.WatchCodec
import com.iptvapp.data.watch.WatchMerge
import com.iptvapp.data.watch.WatchState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** The rule for combining watch progress, and what counts as having watched something. Pure. */
class WatchMergeTest {
    private val min = 60_000L
    private val length = 120 * min

    private fun WatchState.watch(minutes: Long, at: Long, device: String) = WatchMerge.viewed(this, minutes * min, this@WatchMergeTest.length, at, device)

    // ── The decision table ───────────────────────────────────────────────────────

    @Test fun aLaterViewingWinsEvenWhenItIsEarlierInTheMovie() {
        val phone = WatchState().watch(90, at = 1_000, device = "phone")
        val shield = phone.watch(8, at = 2_000, device = "shield")
        assertEquals(8 * min, WatchMerge.merge(phone, shield).place)
        assertTrue(shield.back)
    }

    @Test fun aSlowClockCantLoseToWhatTheDeviceHadAlreadySeen() {
        val phone = WatchState().watch(90, at = 1_000_000, device = "phone")
        // The Shield's clock is far behind, but it had seen the phone's 90 before restarting.
        val shield = phone.watch(8, at = 5, device = "shield")
        assertTrue(shield.stamp > phone.stamp)
        assertEquals(8 * min, WatchMerge.merge(shield, phone).place)
    }

    @Test fun aDeviceWithAClockYearsAheadIsOvertakenByTheNextChoice() {
        val future = WatchState().watch(90, at = 3_000_000_000_000, device = "tablet")
        val seen = WatchMerge.merge(WatchState().watch(20, at = 1_000, device = "phone"), future)
        assertEquals(90 * min, seen.place)
        assertEquals(5 * min, WatchMerge.merge(future, seen.watch(5, at = 2_000, device = "phone")).place)
    }

    @Test fun aSaveThatLandsLateLosesToAChoiceMadeSince() {
        val start = WatchState().watch(30, at = 1_000, device = "tv")
        val cleared = WatchMerge.cleared(start, atMs = 5_000, device = "tv")
        // The player closed at 4 s, before Clear Progress, but its save is written after it.
        val late = WatchMerge.viewed(start, 45 * min, length, 4_000, "tv")
        assertEquals(0L, WatchMerge.merge(cleared, late).place)
        assertTrue(WatchMerge.merge(cleared, late).blank)
    }

    @Test fun finishingWinsOverAnEarlierPlaceAndCanBeRestarted() {
        val done = WatchState().watch(60, 1_000, "a").watch(119, 2_000, "a")
        assertEquals(119 * min, done.place)
        assertFalse("going on isn't going back", done.back)
        assertEquals(3 * min, WatchMerge.merge(done, done.watch(3, 3_000, "b")).place)
    }

    @Test fun removingKeepsThePlaceAndOnlyALaterViewingBringsItBack() {
        val watched = WatchState().watch(40, 1_000, "tv")
        val removed = WatchMerge.removed(watched, 2_000)
        assertTrue(removed.hidden)
        assertEquals(40 * min, removed.place)
        // Someone else's viewing from before the removal doesn't.
        assertTrue(WatchMerge.merge(removed, WatchState().watch(50, 1_500, "phone")).hidden)
        assertFalse(WatchMerge.merge(removed, WatchState().watch(50, 2_500, "phone")).hidden)
        assertFalse(removed.watch(42, 2_000, "tv").hidden)
    }

    @Test fun concurrentEditsWithTheSameStampKeepTheFurtherPlaceThenTheDeviceId() {
        val a = WatchState().watch(10, 1_000, "aaa")
        val b = WatchState().watch(12, 1_000, "bbb")
        assertEquals(12 * min, WatchMerge.merge(a, b).place)
        assertEquals(WatchMerge.merge(a, b), WatchMerge.merge(b, a))
        val c = WatchState().watch(12, 1_000, "ccc")
        assertEquals("ccc", WatchMerge.merge(b, c).device)
        assertEquals("ccc", WatchMerge.merge(c, b).device)
    }

    // ── Progress without a stamp: old libraries, old versions ────────────────────

    @Test fun oldProgressStillTakesTheFurthestUntilTheTitleIsTakenBack() {
        val old = WatchState.unstamped(90 * min, length)
        assertEquals(90 * min, WatchMerge.merge(old, WatchState.unstamped(30 * min, length)).place)
        // Watched on normally: an old device that is further along still counts, as before v8.61.
        val on = WatchState.unstamped(20 * min, length).watch(30, 1_000, "tv")
        assertEquals(50 * min, WatchMerge.merge(on, WatchState.unstamped(50 * min, length)).place)
        // Restarted: nothing an old version says can undo it, however far along.
        val restarted = old.watch(8, 1_000, "tv")
        assertEquals(8 * min, WatchMerge.merge(restarted, old).place)
        assertEquals(8 * min, WatchMerge.merge(restarted, WatchState.unstamped(110 * min, length)).place)
        // Nor can it show a title that was removed, or fill in one that was cleared.
        assertTrue(WatchMerge.merge(WatchMerge.removed(old, 1_000), WatchState.unstamped(95 * min, length)).hidden)
        assertTrue(WatchMerge.merge(WatchMerge.cleared(old, 1_000, "tv"), old).blank)
    }

    @Test fun markedWatchedCanBeTakenBack() {
        val trakt = WatchState.unstamped(0, 0, watchedAt = 500)
        assertEquals(500L, trakt.markedWatchedAt)
        val cleared = WatchMerge.cleared(trakt, 1_000, "tv")
        assertEquals(0L, cleared.markedWatchedAt)
        assertEquals("the same history again changes nothing", 0L, WatchMerge.merge(cleared, trakt).markedWatchedAt)
    }

    // ── Any order, any number of times ───────────────────────────────────────────

    /** Histories as real devices make them: each viewing builds on something the device knew. */
    private fun randomStates(r: Random, n: Int): List<WatchState> {
        val known = mutableListOf(WatchState(), WatchState.unstamped(r.nextLong(1, 119) * min, length))
        repeat(n) { i ->
            val base = known.random(r)
            val at = r.nextLong(1, 50) // few distinct times, so ties happen
            val device = "d${r.nextInt(3)}"
            known += when (r.nextInt(6)) {
                0 -> WatchMerge.cleared(base, at, device)
                1 -> WatchMerge.removed(base, at)
                2 -> WatchState.unstamped(r.nextLong(0, 119) * min, length, watchedAt = r.nextLong(0, 3))
                3 -> WatchMerge.merge(base, known.random(r))
                else -> base.watch(r.nextLong(0, 119), at, device + i)
            }
        }
        return known
    }

    @Test fun mergingIsTheSameInEveryOrderAndGroupingAndRepeatingItChangesNothing() {
        repeat(400) { seed ->
            val r = Random(seed)
            val states = randomStates(r, 6)
            val expected = states.reduce(WatchMerge::merge)
            repeat(6) {
                val shuffled = states.shuffled(r)
                assertEquals("order, seed $seed", expected, shuffled.reduce(WatchMerge::merge))
                assertEquals("duplicates, seed $seed", expected, (shuffled + states.shuffled(r)).reduce(WatchMerge::merge))
            }
            val (a, b, c) = states.shuffled(r)
            assertEquals("grouping, seed $seed", WatchMerge.merge(WatchMerge.merge(a, b), c), WatchMerge.merge(a, WatchMerge.merge(b, c)))
            for (s in states) {
                assertEquals("idempotent, seed $seed", s, WatchMerge.merge(s, s))
                assertEquals("absorbed, seed $seed", expected, WatchMerge.merge(expected, s))
            }
        }
    }

    // ── On the wire ──────────────────────────────────────────────────────────────

    @Test fun aStateSurvivesTheWireExactlyAndBadTextIsPlainProgress() {
        repeat(200) { seed ->
            for (s in randomStates(Random(seed), 5)) {
                val text = WatchCodec.encode(s)
                if (text == null) assertTrue(s.stamp == 0L && s.hiddenStamp <= WatchState.HIDDEN_BEFORE_STAMPS)
                else assertEquals(if (s.hiddenStamp == WatchState.HIDDEN_BEFORE_STAMPS) s.copy(hiddenStamp = 0L) else s, WatchCodec.decode(text))
            }
        }
        val good = WatchCodec.encode(WatchState().watch(8, 1_000, "tv"))!!
        assertNotNull(WatchCodec.decode(good))
        for (bad in listOf(null, "", "1", "2${good.drop(1)}", "$good;1", good.replace(";tv;", ";TV!;"), good.replaceFirst(";rs;", ";-1;"),
            good.replaceFirst(";rs;", ";zzzzzzzzzzz;"), "x".repeat(500))) {
            assertNull("$bad", WatchCodec.decode(bad))
        }
        assertEquals(WatchState.unstamped(5, 9), WatchCodec.incoming("junk", 5, 9))
        assertFalse("nothing to say: no field at all", WatchCodec.encode(WatchState.unstamped(5, 9)) != null)
    }

    // ── What counts as watching ──────────────────────────────────────────────────

    @Test fun aStreamThatNeverPlayedSavesNothing() {
        assertNull(ViewingSession(90 * min).placeToSave(0L, 60_000))
    }

    @Test fun openingAndClosingAtOnceLeavesThePlaceAlone() {
        val v = ViewingSession(90 * min)
        v.onPlaying(true, 90 * min, 0)
        assertNull(v.placeToSave(90 * min + 4_000, 4_000))
        assertEquals(90 * min + 12_000, v.placeToSave(90 * min + 12_000, 12_000))
    }

    @Test fun startingOverCountsAsSoonAsItPlaysButNotWhenItFails() {
        val v = ViewingSession(90 * min)
        v.onPlaying(true, 90 * min, 0)
        // Fifteen seconds went by behind the question.
        v.startedOver()
        v.onPlaying(false, 0L, 15_000)
        assertNull("the restart never played", v.placeToSave(0L, 45_000))
        v.onPlaying(true, 0L, 45_000)
        assertEquals(2_000L, v.placeToSave(2_000, 47_000))
    }

    @Test fun aJumpNobodyWatchedKeepsTheLastPlaceThatWas() {
        val v = ViewingSession(30 * min)
        v.onPlaying(true, 30 * min, 0)
        val left = 40 * min
        v.onSeek(left, 2 * min, 10 * min)
        assertEquals("closed three seconds after a stray jump", left, v.placeToSave(2 * min + 3_000, 10 * min + 3_000))
        assertEquals("a real rewind, watched", 2 * min + 15_000, v.placeToSave(2 * min + 15_000, 10 * min + 15_000))
    }

    @Test fun goingOnFromTheCreditsMeansTheEpisodeWasWatched() {
        val v = ViewingSession()
        v.onPlaying(true, 0L, 0)
        v.finishedAtCredits(40 * min, 37 * min, 37 * min)
        assertEquals(40 * min, v.placeToSave(37 * min, 37 * min))
        // Gone back after all: the place that is really watched counts again.
        v.onSeek(37 * min, 10 * min, 38 * min)
        assertEquals(11 * min, v.placeToSave(11 * min, 39 * min))
        val peek = ViewingSession()
        peek.onPlaying(true, 37 * min, 0)
        peek.finishedAtCredits(40 * min, 37 * min, 3_000)
        assertNull("three seconds of the credits is not watching it", peek.placeToSave(37 * min, 3_000))
    }

    @Test fun aStreamThatStartsAtTheBeginningByItselfIsNotARestart() {
        // Asked for 90 minutes, and the provider served it from zero.
        val v = ViewingSession(90 * min)
        v.onPlaying(true, 0L, 0)
        assertNull(v.placeToSave(30_000, 30_000))
        assertEquals("watched on from there all the same", 8 * min, v.placeToSave(8 * min, 8 * min))
    }

    @Test fun pausingAndBufferingDontCountAsWatching() {
        val v = ViewingSession()
        v.onPlaying(true, 0L, 0)
        v.onPlaying(false, 6_000, 6_000)
        assertNull("six seconds, then paused for an hour", v.placeToSave(6_000, 3_600_000))
        v.onPlaying(true, 6_000, 3_600_000)
        assertEquals(11_000L, v.placeToSave(11_000, 3_605_000))
    }

    @Test fun playingToTheEndIsFinishing() {
        val v = ViewingSession(100 * min)
        v.onPlaying(true, 100 * min, 0)
        // Twenty seconds, then skipped through the credits.
        v.onSeek(100 * min + 20_000, length - 2_000, 20_000)
        v.onEnded(length, 22_000)
        v.onPlaying(false, length, 22_000)
        assertEquals(length, v.placeToSave(length, 30_000))
    }

    @Test fun aStreamThatEndsRightAwayOrIsCutShortIsNotFinished() {
        val v = ViewingSession(90 * min)
        v.onPlaying(true, 0L, 0)
        v.onEnded(3_000, 3_000)
        assertNull(v.placeToSave(3_000, 4_000))
        // Cut off by the provider twelve minutes in: that is where you are.
        val w = ViewingSession()
        w.onPlaying(true, 0L, 0)
        w.onEnded(12 * min, 12 * min)
        assertEquals(12 * min, w.placeToSave(12 * min, 12 * min))
    }

    @Test fun aNotAvailableClipIsNotTheMovie() {
        val known = WatchState().watch(90, 1_000, "tv")
        assertFalse(WatchMerge.couldBe(known, 30_000))
        assertTrue("another cut of it", WatchMerge.couldBe(known, 100 * min))
        assertTrue("nothing known yet", WatchMerge.couldBe(WatchState(), 30_000))
    }
}
