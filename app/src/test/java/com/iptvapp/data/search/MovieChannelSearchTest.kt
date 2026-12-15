package com.iptvapp.data.search

import com.iptvapp.data.moviechannels.MovieChannelSchedule
import com.iptvapp.data.moviechannels.MovieChannels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Movie Channel results in search: what matches, as what, and in which order. */
class MovieChannelSearchTest {
    private val hour = 3_600_000L
    private val now = 100 * hour

    private val thriller = MovieChannels.Channel("g:thriller", 101, "Thriller", MovieChannels.Kind.GENRE, "thriller")
    private val mine = MovieChannels.Channel("c:abc", 1001, "Friday Night", MovieChannels.Kind.CUSTOM, "c:abc")

    private fun title(id: String, name: String, series: String? = null) =
        MovieChannels.Title(id, name, null, "mp4", 5400, vodStreamId = id.drop(1).toIntOrNull() ?: -1,
            episodeId = if (series != null) id else null, seriesName = series)

    private fun slot(t: MovieChannels.Title, startH: Int, hours: Int = 2) =
        MovieChannelSchedule.Slot(t, now + startH * hour, now + (startH + hours) * hour)

    @Test
    fun aTitleOnAirAndOneComingUpAreFoundFromTheSchedule() {
        val slots = listOf(
            slot(title("v1", "Heat (1995)"), -3),       // over
            slot(title("v2", "Heat Wave"), -1),         // on now
            slot(title("v3", "The Heat"), 1),           // coming up
            slot(title("v4", "Cold Feet"), 3),
        )
        val hits = UniversalSearch.matchMovieChannel("heat", thriller, slots, now)
        assertEquals(listOf("v2" to SearchHit.Kind.MC_ON_AIR, "v3" to SearchHit.Kind.MC_COMING_UP),
            hits.map { it.item!!.id to it.kind })
        // The airing's own times, for Start over and View in Guide.
        assertEquals(now - hour, hits[0].startMs)
        assertEquals(now + hour, hits[0].stopMs)
    }

    @Test
    fun aTitleIsListedOnceAtItsFirstAiringStillToCome() {
        val t = title("v2", "Heat Wave")
        val slots = listOf(slot(t, 5), slot(t, -1), slot(t, 20))
        val hits = UniversalSearch.matchMovieChannel("heat wave", thriller, slots, now)
        assertEquals(1, hits.size)
        assertEquals(SearchHit.Kind.MC_ON_AIR, hits.single().kind)
    }

    @Test
    fun theChannelItselfIsFoundByNameWithWhatIsOnNow() {
        val on = title("v9", "Some Film")
        val hits = UniversalSearch.matchMovieChannel("friday", mine, listOf(slot(on, -1)), now)
        val hit = hits.single()
        assertEquals(SearchHit.Kind.MC_CHANNEL, hit.kind)
        assertEquals("Friday Night", hit.title)
        assertEquals("v9", hit.item?.id)
    }

    @Test
    fun anEpisodeIsFoundByItsSeriesAndShowsTheSeriesName() {
        val ep = title("e5", "Pilot", series = "Cheers")
        val hits = UniversalSearch.matchMovieChannel("cheers", thriller, listOf(slot(ep, 2)), now)
        assertEquals("Cheers", hits.single().title)
    }

    @Test
    fun nothingMatchesAShortOrUnrelatedQuery() {
        val slots = listOf(slot(title("v2", "Heat Wave"), -1))
        assertTrue(UniversalSearch.matchMovieChannel("h", thriller, slots, now).isEmpty())
        assertTrue(UniversalSearch.matchMovieChannel("zebra", thriller, slots, now).isEmpty())
    }

    @Test
    fun exactBeforeStrongBeforePartialAndOnAirBeforeComingUp() {
        fun hit(id: String, name: String, kind: SearchHit.Kind, start: Int) =
            SearchHit.MovieChannelHit(thriller, title(id, name), now + start * hour, now + (start + 2) * hour, kind)
        val partial = hit("v1", "Overheated", SearchHit.Kind.MC_ON_AIR, -1)
        val strongLater = hit("v2", "Heat Wave", SearchHit.Kind.MC_COMING_UP, 1)
        val strongNow = hit("v3", "Heat Wave 2", SearchHit.Kind.MC_ON_AIR, -1)
        val exact = hit("v4", "Heat", SearchHit.Kind.MC_COMING_UP, 4)
        val ranked = UniversalSearch.rank(listOf(partial, strongLater, strongNow, exact), "heat")
        assertEquals(listOf("v4", "v3", "v2", "v1"), ranked.map { (it as SearchHit.MovieChannelHit).item!!.id })
    }

    @Test
    fun resultsCarryNoStreamLinks() {
        val hit = SearchHit.MovieChannelHit(thriller, title("v2", "Heat Wave"), now, now + hour, SearchHit.Kind.MC_ON_AIR)
        assertTrue("http" !in hit.toString())
        assertEquals(null, hit.provider)
    }
}
