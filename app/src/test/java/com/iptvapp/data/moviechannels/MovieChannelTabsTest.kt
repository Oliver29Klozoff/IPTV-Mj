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
        assertEquals(order, MovieChannels.rotated(order, 0, 3))
        assertEquals(listOf(4, 5, 6, 7, 8, 9, 1, 2, 3), MovieChannels.rotated(order, 1, 3))
        assertEquals(listOf(7, 8, 9, 1, 2, 3, 4, 5, 6), MovieChannels.rotated(order, 2, 3))
        assertEquals(emptyList<Int>(), MovieChannels.rotated(emptyList<Int>(), 1, 3))
        assertEquals(listOf(0, 1, 1, 2, 2, 3, 3), listOf(0, 1, 3, 4, 8, 9, 40).map { MovieChannels.classicChannelCount(it) })
    }

    @Test
    fun allAndMissingTabsShowEverything() {
        assertEquals(channels, MovieChannels.channelsInTab(channels, null))
        assertEquals(channels, MovieChannels.channelsInTab(channels, "western"))
        assertEquals(channels, MovieChannels.channelsInTab(channels, "nonsense"))
    }
}
