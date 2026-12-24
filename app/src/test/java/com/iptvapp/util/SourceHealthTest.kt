package com.iptvapp.util

import com.iptvapp.data.local.entities.FeedStatsEntity
import com.iptvapp.ui.player.FeedTracker
import com.iptvapp.ui.player.FrozenPictureDetector
import com.iptvapp.ui.player.LeftSources
import com.iptvapp.ui.player.SourceTrouble
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v8.68: what is remembered of a source, for how long, and when it is left. */
class SourceHealthTest {
    private val day = 24 * 60 * 60_000L
    private val minute = 60_000L
    private val now = 1_800_000_000_000L
    private fun row(outcomes: String = "", minutes: Float = 0f, stalls: Float = 0f, failedAgo: Long? = null, age: Long = 0L) =
        FeedStatsEntity(0, 1, outcomes, 2_000L, stalls, minutes, failedAgo?.let { now - it } ?: 0L, now - age)

    // ── fading ──

    @Test fun `half of what was seen is gone after three days`() {
        val r = row("1111111111", 120f)
        assertEquals(r, FeedScore.faded(r, now))
        val later = FeedScore.faded(r, now + 3 * day)
        assertEquals("11111", later.outcomes)
        assertEquals(60f, later.watchedMinutes, 0.1f)
        assertEquals("", FeedScore.faded(r, now + 30 * day).outcomes)
    }

    @Test fun `a source that failed every time is an unknown one again after a while`() {
        val bad = row("0000000000", failedAgo = 0)
        assertTrue(FeedScore.score(bad, now) < 35)
        val scores = listOf(1, 3, 7, 14, 21).map { FeedScore.score(bad, now + it * day) }
        assertEquals("it only gets better: $scores", scores.sorted(), scores)
        assertEquals(FeedScore.UNKNOWN, scores.last())
    }

    @Test fun `new evidence isn't outvoted by old`() {
        val r = FeedScore.afterStart(row("0000000000", failedAgo = 0), played = true, tuneMs = 1_500, nowMs = now + 9 * day)
        assertEquals("01", r.outcomes)
        assertEquals(now + 9 * day, r.updatedAt)
        val w = FeedScore.afterWatching(row(minutes = 600f, stalls = 30f), 60f, 0, now + 12 * day)
        assertTrue("${w.stallsPerHour}", w.stallsPerHour < 12f)
    }

    // ── worth moving to ──

    @Test fun `proven means watched lately, starting, seldom stalling and not failed just now`() {
        val good = row("111111", 90f, 1f)
        assertTrue(FeedScore.proven(good, now))
        assertFalse("nothing is known", FeedScore.proven(null, now))
        assertFalse("it started, but nobody has watched it", FeedScore.proven(row("111111"), now))
        assertFalse(FeedScore.proven(good.copy(stallsPerHour = 9f), now))
        assertFalse(FeedScore.proven(good.copy(outcomes = "110110"), now))
        assertFalse(FeedScore.proven(good.copy(lastFailureAt = now - 5 * minute), now))
        assertTrue("half an hour later it may take over again", FeedScore.proven(good.copy(lastFailureAt = now - 31 * minute), now))
        assertFalse("weeks ago isn't lately", FeedScore.proven(good, now + 14 * day))
    }

    // ── swapping a channel that keeps failing ──

    @Test fun `a channel that keeps failing is swapped for some hours, not for good`() {
        val r = row("110000", failedAgo = 0)
        assertTrue(FeedScore.keepsFailing(r, now))
        assertTrue(FeedScore.keepsFailing(r, now + 5 * 60 * minute))
        assertFalse("then it gets another chance", FeedScore.keepsFailing(r, now + 6 * 60 * minute))
        assertFalse("and once it works it is kept", FeedScore.keepsFailing(FeedScore.afterStart(r, true, 2_000, now + 60 * minute), now + 60 * minute))
        assertFalse("twice proves nothing", FeedScore.keepsFailing(row("00", failedAgo = 0), now))
        assertFalse(FeedScore.keepsFailing(row("111100", failedAgo = 0), now))
    }

    // ── when a source is left ──

    @Test fun `three failures in a row are enough for a good copy, six for one nobody knows`() {
        val t = SourceTrouble()
        t.reading(1); t.reading(2)
        assertFalse(t.enoughFor(proven = true))
        t.reading(3)
        assertTrue(t.enoughFor(proven = true)); assertFalse(t.enoughFor(proven = false))
        t.reading(5); t.bufferGone(); t.error()
        assertEquals("the buffer's tries and the player's are the same source's", 7, t.tries)
        assertTrue(t.enoughFor(proven = false))
        t.reset(); assertEquals(0, t.tries)
    }

    @Test fun `the provider answering again, or playing for a while, ends it`() {
        val t = SourceTrouble()
        t.reading(2); t.reading(0); t.reading(1)
        assertEquals(1, t.tries)
        t.error(); t.stuck(); t.playedWell()
        assertEquals("the buffer is still failing just now", 1, t.tries)
    }

    @Test fun `silence for a long while counts for three`() {
        val t = SourceTrouble(); t.stuck()
        assertTrue(t.enoughFor(proven = true)); assertFalse(t.enoughFor(proven = false))
        t.stuck(); assertTrue(t.enoughFor(proven = false))
    }

    @Test fun `a copy that was left isn't gone back to for ten minutes`() {
        var clock = 0L
        val left = LeftSources { clock }
        left.left(-1, 100); clock += 5 * minute; left.left(0, 900)
        assertEquals(setOf(-1 to 100, 0 to 900), left.lately())
        clock += 5 * minute
        assertEquals(setOf(0 to 900), left.lately())
    }

    // ── whose fault a stall is ──

    @Test fun `one channel stalling is that source, others stalling too is not`() {
        val line = LineTrouble()
        assertEquals(LineTrouble.Where.SOURCE, line.stalled(-1, 1, 0))
        assertEquals(LineTrouble.Where.SOURCE, line.stalled(-1, 1, minute))
        assertEquals("one other channel may be chance", LineTrouble.Where.SOURCE, line.stalled(-1, 2, minute + 1))
        assertEquals("three of a provider's", LineTrouble.Where.PROVIDER, line.stalled(-1, 3, minute + 2))
        assertEquals("another provider's as well", LineTrouble.Where.LINE, line.stalled(0, 9, minute + 3))
        assertEquals("minutes later it is forgotten", LineTrouble.Where.SOURCE, line.stalled(-1, 1, 10 * minute))
        assertEquals("one stall on the other provider may be chance", LineTrouble.Where.SOURCE, line.stalled(0, 9, 10 * minute + 1))
        assertEquals(LineTrouble.Where.SOURCE, line.stalled(-1, 1, 10 * minute + 2))
        line.stalled(0, 9, 10 * minute + 3)
        assertEquals("two are not", LineTrouble.Where.LINE, line.stalled(-1, 1, 10 * minute + 4))
        line.playsWell()
        assertEquals(LineTrouble.Where.SOURCE, line.stalled(-1, 1, 10 * minute + 5))
    }

    private fun FeedTracker.play(server: Int, id: Int, at: Long, automatic: Boolean = false) { open(FeedTracker.Key(server, id), at, automatic); onReady(at + 1_000) }

    @Test fun `stalls everywhere are held against nobody and move nothing`() {
        val t = FeedTracker(line = LineTrouble())
        var at = 0L
        t.play(0, 9, at); at += 20_000
        repeat(2) { t.onBuffering(at); t.onReady(at + 1_000); at += 5_000 }
        t.play(-1, 1, at)
        at += 20_000
        repeat(5) { assertFalse(t.onBuffering(at)); t.onReady(at + 1_000); at += 15_000 }
        assertEquals(LineTrouble.Where.LINE, t.lastStall)
        val seen = t.flush(at).filterIsInstance<FeedTracker.Report.Watched>().single()
        assertEquals("not in its record", 0, seen.stalls)
        assertTrue(seen.minutes > 1f)
    }

    @Test fun `freezing counts as stalling, once each`() {
        val t = FeedTracker(line = LineTrouble())
        t.play(-1, 1, 0)
        var at = 20_000L
        val enough = (1..3).map { val e = t.onFrozen(at); t.onBuffering(at + 100); t.onReady(at + 2_000); at += 20_000; e }
        assertEquals("the third in two minutes", listOf(false, false, true), enough)
        assertEquals(3, t.flush(at).filterIsInstance<FeedTracker.Report.Watched>().single().stalls)
    }

    @Test fun `a freeze this device made, or before anything played, says nothing about the source`() {
        val t = FeedTracker(line = LineTrouble())
        t.open(FeedTracker.Key(-1, 1), 0)
        assertFalse(t.onFrozen(30_000))
        t.onReady(31_000)
        var at = 60_000L
        repeat(4) { assertFalse(t.onFrozen(at, countable = false)); t.onReady(at + 1_000); at += 10_000 }
        assertEquals(0, t.flush(at).filterIsInstance<FeedTracker.Report.Watched>().single().stalls)
    }

    // ── a still picture ──

    @Test fun `a dark or still scene keeps drawing pictures, so it isn't frozen`() {
        val d = FrozenPictureDetector(); var frames = 0
        for (s in 1..120) { frames += 25; assertFalse(d.onSample(frames, s * 1_000L)); assertEquals(0, d.standing(s * 1_000L)) }
        for (s in 121..124) assertFalse(d.onSample(frames, s * 1_000L))
        assertEquals(4_000, d.standing(124_000))
        assertTrue(d.onSample(frames, 125_000))
    }

    @Test fun `radio with one picture is left alone`() {
        val d = FrozenPictureDetector(); d.onSample(0, 0); d.onSample(1, 1_000)
        for (s in 2..600) assertFalse(d.onSample(1, s * 1_000L))
    }
}
