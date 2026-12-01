package com.iptvapp.data.moviechannels

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class MovieChannelScheduleTest {

    private val zone = ZoneId.of("America/New_York")
    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int = 0) =
        LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun theDayRunsFromFiveToFive() {
        assertEquals(at(2026, 12, 1, 5), MovieChannelSchedule.dayStartMs(at(2026, 12, 1, 21, 30), zone))
        // 2 a.m. still belongs to the day that started yesterday at 5.
        assertEquals(at(2026, 11, 30, 5), MovieChannelSchedule.dayStartMs(at(2026, 12, 1, 2), zone))
        assertEquals(at(2026, 12, 2, 5), MovieChannelSchedule.nextDayStartMs(at(2026, 12, 1, 5), zone))
    }

    @Test
    fun aClockChangeDayIsTwentyFiveHours() {
        // Clocks go back on 1 Nov 2026 in New York.
        val start = at(2026, 10, 31, 5)
        assertEquals(25 * 3_600_000L, MovieChannelSchedule.nextDayStartMs(start, zone) - start)
    }

    @Test
    fun theOrderIsTheSameEverywhereAndChangesByDay() {
        val items = (1..40).map { "m$it" }
        val a = MovieChannelSchedule.order(items, { it }, "v:12", 20_000)
        val b = MovieChannelSchedule.order(items.reversed(), { it }, "v:12", 20_000)
        assertEquals("not affected by the database's order", a, b)
        assertNotEquals(a, MovieChannelSchedule.order(items, { it }, "v:12", 20_001))
        assertNotEquals(a, MovieChannelSchedule.order(items, { it }, "v:13", 20_000))
        assertEquals(items.toSet(), a.toSet())
    }

    @Test
    fun titlesPlayBackToBackWithTheirRealRunningTimes() = runBlocking {
        val start = at(2026, 12, 1, 5)
        val end = at(2026, 12, 2, 5)
        val runtimes = mapOf("a" to 90 * 60, "b" to 2 * 3600 + 15 * 60, "c" to null)
        val slots = MovieChannelSchedule.lineup(listOf("a", "b", "c"), start, end, MovieChannelSchedule.DEFAULT_MOVIE_SEC) { runtimes[it] }
        assertEquals(start, slots[0].startMs)
        assertEquals(at(2026, 12, 1, 6, 30), slots[0].endMs)
        assertEquals(slots[0].endMs, slots[1].startMs)
        assertEquals(at(2026, 12, 1, 8, 45), slots[1].endMs)
        // Unknown running time: two hours.
        assertEquals(at(2026, 12, 1, 10, 45), slots[2].endMs)
        // The list starts over, and the day's last title stops at 5 a.m.
        assertEquals("a", slots[3].item)
        assertEquals(end, slots.last().endMs)
        for (i in 1 until slots.size) assertEquals(slots[i - 1].endMs, slots[i].startMs)
    }

    @Test
    fun nowAndNextComeFromTheClock() = runBlocking {
        val start = at(2026, 12, 1, 5)
        val slots = MovieChannelSchedule.lineup(listOf("a", "b"), start, at(2026, 12, 2, 5), MovieChannelSchedule.DEFAULT_MOVIE_SEC) { 100 * 60 }
        val now = at(2026, 12, 1, 7, 0) // 2 h in: "b" started at 6:40
        val playing = MovieChannelSchedule.playingAt(slots, now)!!
        assertEquals("b", playing.item)
        assertEquals(20 * 60_000L, playing.progressMs(now))
        assertEquals("a", MovieChannelSchedule.nextAfter(slots, now)!!.item)
        assertNull(MovieChannelSchedule.playingAt(slots, at(2026, 12, 2, 6)))
    }

    @Test
    fun runningTimesAreOnlyLookedUpAsFarAsTheDayReaches() = runBlocking {
        val asked = mutableListOf<Int>()
        val items = (1..500).toList()
        MovieChannelSchedule.lineup(items, 0L, 24 * 3_600_000L, MovieChannelSchedule.DEFAULT_MOVIE_SEC) { asked += it; 2 * 3600 }
        assertEquals((1..12).toList(), asked)
    }

    @Test
    fun implausibleRunningTimesUseTheDefault() {
        assertEquals(7200, MovieChannelSchedule.usableSec(null, 7200))
        assertEquals(7200, MovieChannelSchedule.usableSec(120, 7200)) // a trailer's two minutes
        assertEquals(7200, MovieChannelSchedule.usableSec(90 * 3600, 7200))
        assertEquals(5400, MovieChannelSchedule.usableSec(5400, 7200))
    }

    @Test
    fun providerRunningTimesAreRead() {
        assertEquals(6750, MovieChannelSchedule.parseDuration("01:52:30"))
        assertEquals(6720, MovieChannelSchedule.parseDuration("01:52"))
        assertEquals(2700, MovieChannelSchedule.parseDuration("45:00"))
        assertEquals(6750, MovieChannelSchedule.parseDuration("6750"))
        assertEquals(6720, MovieChannelSchedule.parseDuration("112"))
        assertEquals(6720, MovieChannelSchedule.parseDuration("112 min"))
        assertEquals(6720, MovieChannelSchedule.parseDuration("1h 52m"))
        assertNull(MovieChannelSchedule.parseDuration(""))
        assertNull(MovieChannelSchedule.parseDuration("N/A"))
        assertNull(MovieChannelSchedule.parseDuration("0"))
        assertNull(MovieChannelSchedule.parseDuration(null))
    }

    @Test
    fun aSecondsFieldIsAlwaysSeconds() {
        // A 15-minute episode: not 900 minutes.
        assertEquals(900, MovieChannelSchedule.parseSeconds("900"))
        assertEquals(900, MovieChannelSchedule.parseSeconds(" 900.0 "))
        assertNull(MovieChannelSchedule.parseSeconds("0"))
        assertNull(MovieChannelSchedule.parseSeconds("abc"))
        assertNull(MovieChannelSchedule.parseSeconds(null))
    }

    @Test
    fun anEmptyChannelHasNoSchedule() = runBlocking {
        assertTrue(MovieChannelSchedule.lineup(emptyList<String>(), 0L, 1000L, 7200) { null }.isEmpty())
    }
}
