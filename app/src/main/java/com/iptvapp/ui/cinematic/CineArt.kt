package com.iptvapp.ui.cinematic

import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.data.search.SearchHit
import com.iptvapp.util.Resource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Wide pictures for titles. The lists only carry posters, so the provider is asked once per title
 * and the answer kept while MKTV runs (a "none" too, so a title without one isn't asked again).
 */
object CineArt {
    private const val MOST = 120
    private val known = object : LinkedHashMap<String, String>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > MOST
    }

    /** Null when there is none, or the provider didn't answer: the poster stays. */
    suspend fun backdrop(repository: XtreamRepository, hit: SearchHit): String? {
        val movie = (hit as? SearchHit.Movie)?.vod
        val series = (hit as? SearchHit.Series)?.series ?: (hit as? SearchHit.Episode)?.series?.series
        val key = when {
            movie != null -> "m${movie.streamId}\u0000${movie.name}"
            series != null -> "s${series.seriesId}\u0000${series.name}"
            else -> return null
        }
        synchronized(known) { known[key] }?.let { return it.ifEmpty { null } }
        val url = withTimeoutOrNull(12_000L) {
            if (movie != null) {
                (repository.fetchVodInfo(movie.streamId) as? Resource.Success)?.let { it.data.info?.backdropPath.orEmpty().firstOrNull(::isPicture).orEmpty() }
            } else {
                (repository.fetchSeriesInfo(series!!.seriesId) as? Resource.Success)?.let { it.data.info?.backdrops().orEmpty().firstOrNull(::isPicture).orEmpty() }
            }
        } ?: return null
        synchronized(known) { known[key] = url }
        return url.ifEmpty { null }
    }

    /** What Movies and Series show about the title the remote is on. */
    data class Details(val wide: String?, val line: String?, val plot: String?, val trailer: String? = null)

    private val details = object : LinkedHashMap<String, Details>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Details>) = size > MOST
    }

    /** Null when the provider didn't answer (asked again next time) or isn't the main one. */
    suspend fun details(repository: XtreamRepository, hit: SearchHit): Details? {
        val movie = (hit as? SearchHit.Movie)?.vod
        val series = (hit as? SearchHit.Series)?.series
        val key = when {
            movie != null -> "m${movie.streamId}\u0000${movie.name}"
            series != null -> "s${series.seriesId}\u0000${series.name}"
            else -> return null
        }
        synchronized(details) { details[key] }?.let { return it }
        val found = withTimeoutOrNull(12_000L) {
            if (movie != null) (repository.fetchVodInfo(movie.streamId) as? Resource.Success)?.data?.let { answer ->
                val i = answer.info
                Details(i?.backdropPath.orEmpty().firstOrNull(::isPicture),
                    listOfNotNull(i?.releaseDate?.take(4)?.takeIf { y -> y.length == 4 && y.all(Char::isDigit) }, i?.genre?.trim()?.ifEmpty { null }).joinToString("  ·  "),
                    (i?.plot ?: i?.description)?.trim(), i?.youtubeTrailer?.trim()?.ifEmpty { null })
            } else (repository.fetchSeriesInfo(series!!.seriesId) as? Resource.Success)?.data?.let { answer ->
                val i = answer.info
                val seasons = answer.episodes?.size ?: 0
                Details(i?.backdrops().orEmpty().firstOrNull(::isPicture),
                    listOfNotNull(if (seasons > 0) "$seasons season${if (seasons == 1) "" else "s"}" else null, i?.genre?.trim()?.ifEmpty { null }).joinToString("  ·  "),
                    i?.plot?.trim(), i?.youtubeTrailer?.trim()?.ifEmpty { null })
            }
        } ?: return null
        synchronized(details) { details[key] = found }
        synchronized(known) { known[key] = found.wide.orEmpty() }
        return found
    }

    /** A picture for something in the guide: [wide] when the provider has one, else its [poster]. */
    data class Art(val poster: String?, val wide: String?)

    /** Guide titles looked up already; null for one that isn't in Movies or Series. */
    private val programs = object : LinkedHashMap<String, Art?>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Art?>) = size > MOST
    }

    /**
     * The guide has no pictures of its own, so a program is looked for by its exact name in the
     * main provider's series, then movies ("EN - Harbor Lights (2019)" is "Harbor Lights").
     */
    suspend fun forProgram(repository: XtreamRepository, db: com.iptvapp.data.local.IptvDatabase, title: String): Art? {
        val name = com.iptvapp.util.MovieSearch.normalizeTitle(title).lowercase()
        if (name.length < 3) return null
        synchronized(programs) { if (programs.containsKey(name)) return programs[name] }
        // All its words, from the search index.
        val pattern = name.split(' ').joinToString(" ") { "\"$it\"" }
        fun same(other: String) = com.iptvapp.util.MovieSearch.normalizeTitle(other).lowercase() == name
        val series = db.seriesDao().searchSeries(pattern).first().firstOrNull { same(it.name) }
        val movie = if (series != null) null else db.vodDao().searchVod(pattern).first().firstOrNull { same(it.name) }
        val hit = when {
            series != null -> SearchHit.Series(series, null, null)
            movie != null -> SearchHit.Movie(movie, null, null)
            else -> null
        }
        val art = hit?.let { Art(series?.cover ?: movie?.streamIcon, backdrop(repository, it)) }
        synchronized(programs) { programs[name] = art }
        return art
    }

    private fun isPicture(url: String) = url.startsWith("http")
}
