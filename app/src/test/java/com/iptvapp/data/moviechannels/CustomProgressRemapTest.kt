package com.iptvapp.data.moviechannels

import com.iptvapp.data.moviechannels.CustomChannel.Companion.Entry
import org.junit.Assert.assertEquals
import org.junit.Test

class CustomProgressRemapTest {
    private val twenty = (1..20).map { Entry.Movie(it) }

    @Test
    fun removingAnEarlierMovieKeepsTheNextMovieNext() {
        // 12 played: movie 13 (index 12) is next. Movie 1 is left out tomorrow.
        val p = CustomChannel.remapProgress(CustomProgress(12, emptyMap()), twenty, twenty.drop(1))
        assertEquals(11, p.entry)
        assertEquals(Entry.Movie(13), twenty.drop(1)[p.entry])
    }

    @Test
    fun removedNextMovieMovesOnToTheFollowingOne() {
        val p = CustomChannel.remapProgress(CustomProgress(12, emptyMap()), twenty, twenty.filter { it.streamId != 13 })
        assertEquals(Entry.Movie(14), twenty.filter { it.streamId != 13 }[p.entry])
    }

    @Test
    fun aSeriesRunCarriesOnOnlyWhenItIsStillNext() {
        val old = listOf(Entry.Movie(1), Entry.Show(7), Entry.Movie(2))
        val kept = CustomChannel.remapProgress(CustomProgress(1, mapOf(7 to 3), runLeft = 2), old, listOf(Entry.Show(7), Entry.Movie(2)))
        assertEquals(CustomProgress(0, mapOf(7 to 3), runLeft = 2), kept)
        val gone = CustomChannel.remapProgress(CustomProgress(1, mapOf(7 to 3), runLeft = 2), old, listOf(Entry.Movie(1), Entry.Movie(2)))
        assertEquals(CustomProgress(1, mapOf(7 to 3), runLeft = 0), gone)
    }

    @Test
    fun anAddedMovieBeforeTheCursorShiftsIt() {
        val p = CustomChannel.remapProgress(CustomProgress(2, emptyMap()), twenty.take(5), listOf(Entry.Movie(99)) + twenty.take(5))
        assertEquals(3, p.entry)
    }
}
