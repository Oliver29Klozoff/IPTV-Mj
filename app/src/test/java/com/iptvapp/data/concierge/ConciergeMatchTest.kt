package com.iptvapp.data.concierge

import com.iptvapp.data.concierge.ConciergeMatch.Fit
import com.iptvapp.data.concierge.ConciergeMatch.SeriesFacts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What fits, what doesn't and what can't be told, kept apart (nothing unknown passes as a match). */
class ConciergeMatchTest {
    private fun series(name: String = "Show", genre: String? = null, category: String? = null, rating: String? = null,
                       favorite: Boolean = false, watched: Boolean? = false) = SeriesFacts(name, genre, category, rating, favorite, watched)

    @Test fun runtimeBoundsIncludeTheirEnd() {
        val q = ConciergeQuery(maxMinutes = 120)
        assertEquals(Fit.YES, ConciergeMatch.runtimeFit(q, 120 * 60))
        assertEquals(Fit.YES, ConciergeMatch.runtimeFit(q, 120 * 60 + 29)) // rounds to 2:00
        assertEquals(Fit.NO, ConciergeMatch.runtimeFit(q, 121 * 60))
        val min = ConciergeQuery(minMinutes = 90)
        assertEquals(Fit.YES, ConciergeMatch.runtimeFit(min, 90 * 60))
        assertEquals(Fit.NO, ConciergeMatch.runtimeFit(min, 89 * 60))
    }

    @Test fun unknownRuntimeIsNeverAMatch() {
        val q = ConciergeQuery(maxMinutes = 120)
        assertEquals(Fit.UNKNOWN, ConciergeMatch.runtimeFit(q, null))
        assertEquals(Fit.UNKNOWN, ConciergeMatch.runtimeFit(q, 0))
        assertEquals(Fit.YES, ConciergeMatch.runtimeFit(ConciergeQuery(), null))
    }

    @Test fun seriesRatingBoundary() {
        val q = ConciergeQuery(minRating = 7.0)
        assertEquals(Fit.YES, ConciergeMatch.seriesFit(q, series(rating = "7"), 2026))
        assertEquals(Fit.YES, ConciergeMatch.seriesFit(q, series(rating = "70"), 2026)) // 0–100 scaled
        assertEquals(Fit.NO, ConciergeMatch.seriesFit(q, series(rating = "6.9"), 2026))
        assertEquals(Fit.UNKNOWN, ConciergeMatch.seriesFit(q, series(rating = null), 2026))
        assertEquals(Fit.UNKNOWN, ConciergeMatch.seriesFit(q, series(rating = "0"), 2026))
    }

    @Test fun seriesGenresFromTextOrCategory() {
        val q = ConciergeQuery(genres = listOf("comedy"))
        assertEquals(Fit.YES, ConciergeMatch.seriesFit(q, series(genre = "Comedy, Drama"), 2026))
        assertEquals(Fit.YES, ConciergeMatch.seriesFit(q, series(category = "US| Comedy Series"), 2026))
        assertEquals(Fit.NO, ConciergeMatch.seriesFit(q, series(genre = "Drama"), 2026))
        // Nothing listed at all: can't be told.
        assertEquals(Fit.UNKNOWN, ConciergeMatch.seriesFit(q, series(), 2026))
        assertEquals(Fit.NO, ConciergeMatch.seriesFit(ConciergeQuery(excludeGenres = listOf("drama")), series(genre = "Comedy, Drama"), 2026))
    }

    @Test fun seriesYearsOnlyFromTheTitle() {
        val q = ConciergeQuery(decades = listOf(1990))
        assertEquals(Fit.YES, ConciergeMatch.seriesFit(q, series(name = "Friends (1994)"), 2026))
        assertEquals(Fit.NO, ConciergeMatch.seriesFit(q, series(name = "Lost (2004)"), 2026))
        assertEquals(Fit.UNKNOWN, ConciergeMatch.seriesFit(q, series(name = "Friends"), 2026))
    }

    @Test fun watchedAndFavorites() {
        val q = ConciergeQuery(unwatched = true)
        assertEquals(Fit.NO, ConciergeMatch.seriesFit(q, series(watched = true), 2026))
        assertEquals(Fit.YES, ConciergeMatch.seriesFit(q, series(watched = false), 2026))
        // Another provider's series: watching isn't recorded, so it can't be said to be unwatched.
        assertEquals(Fit.UNKNOWN, ConciergeMatch.seriesFit(q, series(watched = null), 2026))
        assertEquals(Fit.NO, ConciergeMatch.seriesFit(ConciergeQuery(favoritesOnly = true), series(favorite = false), 2026))
    }

    @Test fun titleWords() {
        val q = ConciergeQuery(words = "star wars", excludeWords = listOf("clone"))
        assertTrue(ConciergeMatch.titleFits(q, "Star Wars: A New Hope (1977)"))
        assertFalse(ConciergeMatch.titleFits(q, "Star Wars: The Clone Wars"))
        assertFalse(ConciergeMatch.titleFits(q, "Star Trek"))
        assertTrue(ConciergeMatch.titleFits(ConciergeQuery(words = "yankees"), "MLB Baseball: Yankees at Red Sox"))
    }

    @Test fun favoriteActorsPreferRepeats() {
        val casts = listOf(
            listOf("Tom Hanks", "Meg Ryan", "Bill Pullman"),
            listOf("Tom Hanks", "Meg Ryan", "Greg Kinnear"),
            listOf("Tom Hanks", "Robin Wright"),
            listOf("Keanu Reeves"),
        )
        assertEquals(listOf("Tom Hanks", "Meg Ryan"), ConciergeMatch.favoriteActors(casts))
        // Nobody in two: the first few of each, in a stable order.
        assertEquals(2, ConciergeMatch.favoriteActors(listOf(listOf("A B"), listOf("C D")), max = 5).size)
        assertTrue(ConciergeMatch.favoriteActors(emptyList()).isEmpty())
        // Only the leads count.
        assertEquals(listOf("Lead One"), ConciergeMatch.favoriteActors(listOf(
            listOf("Lead One", "B", "C", "D", "Extra Person"), listOf("Lead One", "E", "F", "G", "Extra Person"))))
    }

    @Test fun reasonsNameTheFilters() {
        val q = ConciergeQuery(genres = listOf("comedy"), decades = listOf(1990), maxMinutes = 120, unwatched = true)
        assertEquals("Matches Comedy + 90s + up to 2 h + not watched yet", ConciergeMatch.movieReason(q))
        assertEquals(null, ConciergeMatch.movieReason(ConciergeQuery()))
        assertEquals("1 h 52 min", ConciergeMatch.runtimeText(6720))
        assertEquals(null, ConciergeMatch.runtimeText(0))
    }

    @Test fun lookInDefaults() {
        assertEquals(setOf(ConciergeQuery.ContentType.MOVIES), ConciergeQuery(maxMinutes = 90).lookIn())
        assertEquals(setOf(ConciergeQuery.ContentType.LIVE), ConciergeQuery(time = ConciergeQuery.TimeWindow.NOW).lookIn())
        assertEquals(setOf(ConciergeQuery.ContentType.SERIES), ConciergeQuery(types = setOf(ConciergeQuery.ContentType.SERIES)).lookIn())
    }

    /** A big catalog's worth of series is judged quickly and without holding anything (bounded work). */
    @Test fun judgingAHundredThousandSeriesIsQuick() {
        val q = ConciergeQuery(genres = listOf("comedy"), decades = listOf(1990), minRating = 7.0, unwatched = true)
        val items = (0 until 100_000).map { i ->
            series(name = "Show $i (${1960 + i % 60})", genre = if (i % 3 == 0) "Comedy" else "Drama", rating = "${i % 10}", watched = i % 7 == 0)
        }
        val start = System.nanoTime()
        val yes = items.count { ConciergeMatch.seriesFit(q, it, 2026) == Fit.YES }
        val ms = (System.nanoTime() - start) / 1_000_000
        assertTrue("matched some", yes > 0)
        assertTrue("took $ms ms", ms < 10_000)
    }
}
