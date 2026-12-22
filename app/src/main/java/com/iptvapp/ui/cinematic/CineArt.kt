package com.iptvapp.ui.cinematic

import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.data.search.SearchHit
import com.iptvapp.util.Resource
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

    private fun isPicture(url: String) = url.startsWith("http")
}
