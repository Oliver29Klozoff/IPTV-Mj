package com.iptvapp.data.moviechannels

import com.iptvapp.data.moviechannels.MovieChannels.Channel
import com.iptvapp.data.moviechannels.MovieChannels.Kind
import org.junit.Assert.assertEquals
import org.junit.Test

class MovieChannelTabsTest {

    private val channels = listOf(
        Channel("g:christmas", 1, "Christmas", Kind.GENRE, "christmas"),
        Channel("g:action", 2, "Action", Kind.GENRE, "action"),
        Channel("g:horror", 3, "Horror", Kind.GENRE, "horror"),
        Channel("v:31", 4, "|EN| ACTION/THRILLER", Kind.MOVIES, "31"),
        Channel("v:40", 5, "|EN| HORROR", Kind.MOVIES, "40"),
        Channel("v:41", 6, "|EN| 4K MOVIES", Kind.MOVIES, "41"),
        Channel("s:50", 7, "|EN| HORROR SERIES", Kind.SERIES, "50"),
    )

    @Test
    fun oneTabPerGenreChannelInOrder() {
        assertEquals(listOf("christmas", "action", "horror"), MovieChannels.tabs(channels).map { it.id })
    }

    @Test
    fun aTabHoldsItsGenreChannelAndTheCategoriesThatSayIt() {
        assertEquals(listOf("g:horror", "v:40", "s:50"), MovieChannels.channelsInTab(channels, "horror").map { it.key })
        // ACTION/THRILLER is an action category; the Christmas genre channel isn't.
        assertEquals(listOf("g:action", "v:31"), MovieChannels.channelsInTab(channels, "action").map { it.key })
        assertEquals(listOf("g:christmas"), MovieChannels.channelsInTab(channels, "christmas").map { it.key })
    }

    @Test
    fun sisterChannelsStartPartWayThroughTheSameOrder() {
        val order = (1..9).toList()
        assertEquals(listOf(4, 5, 6, 7, 8, 9, 1, 2, 3), MovieChannels.rotated(order, 3))
        assertEquals(order, MovieChannels.rotated(order, 9))
        assertEquals(emptyList<Int>(), MovieChannels.rotated(emptyList<Int>(), 1))
        assertEquals(listOf(0, 1, 1, 2, 2, 3, 3), listOf(0, 1, 3, 4, 8, 9, 40).map { MovieChannels.classicChannelCount(it) })
        // Equal films: a third of the way by time is a third of the way by count.
        val even = List(9) { 100 }
        assertEquals(listOf(0, 3, 6), (0 until 3).map { MovieChannels.rotationStart(even, it, 3) })
    }

    @Test
    fun sistersAreSpacedByTimeSoTheyNeverShareAFilm() = kotlinx.coroutines.runBlocking {
        // One long film among short specials: counting titles would put two sisters on it at once.
        val films = listOf("A" to 130, "B" to 26, "C" to 25, "D" to 26, "E" to 95, "F" to 100, "G" to 90, "H" to 105, "I" to 30)
        val secs = films.map { it.second * 60 }
        val day = 24 * 3600_000L
        val lineups = (0 until 3).map { r ->
            val order = MovieChannels.rotated(films, MovieChannels.rotationStart(secs, r, 3))
            MovieChannelSchedule.lineup(order, 0L, day, MovieChannelSchedule.DEFAULT_MOVIE_SEC) { it.second * 60 }
        }
        for (minute in 0 until 24 * 60) {
            val at = minute * 60_000L
            val now = lineups.map { MovieChannelSchedule.playingAt(it, at)!!.item.first }
            assertEquals("minute $minute: $now", 3, now.toSet().size)
        }
    }

    @Test
    fun allAndMissingTabsShowEverything() {
        assertEquals(channels, MovieChannels.channelsInTab(channels, null))
        assertEquals(channels, MovieChannels.channelsInTab(channels, "western"))
        assertEquals(channels, MovieChannels.channelsInTab(channels, "nonsense"))
    }
}
