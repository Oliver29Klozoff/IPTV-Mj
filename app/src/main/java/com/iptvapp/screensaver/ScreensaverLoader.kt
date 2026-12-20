package com.iptvapp.screensaver

import android.content.Context
import com.iptvapp.handoff.Handoff
import com.iptvapp.util.LiveScores
import com.iptvapp.util.Resource
import com.iptvapp.util.SportsFinder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Calendar

/**
 * Fills a [ScreensaverSnapshot] from what MKTV already has: favourites and the guide on the device,
 * the movie and series catalog, Continue Watching, Sports' game finder. The only network use is
 * the weather (at most every 30 minutes), the live scores feed Sports already uses (its own cache),
 * and one movie's details now and then ([details]). No stream is ever opened. Every part fails on
 * its own: a missing part is left empty, never filled with made-up data.
 */
class ScreensaverLoader(context: Context) {

    private val app = context.applicationContext
    private val deps get() = Handoff.deps(app)

    suspend fun load(settings: ScreensaverSettings, nowMs: Long = System.currentTimeMillis()): ScreensaverSnapshot =
        withContext(Dispatchers.IO) {
            val year = Calendar.getInstance().get(Calendar.YEAR)
            ScreensaverSnapshot(
                features = part { features(settings, year) }.orEmpty(),
                // Live TV Showcase needs these; the dashboard leaves them out when personal things are hidden.
                channels = part { channels(settings, nowMs) }.orEmpty(),
                resume = if (!settings.shows(ScreensaverWidget.CONTINUE)) emptyList() else part { resume() }.orEmpty(),
                sports = if (!settings.shows(ScreensaverWidget.SPORTS)) emptyList() else part { sports(nowMs) }.orEmpty(),
                scores = if (!settings.shows(ScreensaverWidget.SCORES)) emptyList() else part { scores(nowMs) }.orEmpty(),
                weather = settings.weatherPlace?.takeIf { settings.shows(ScreensaverWidget.WEATHER) }?.let { p ->
                    part { withTimeoutOrNull(12_000L) { ScreensaverWeather.forecast(app, p, nowMs) } }
                },
                loadedAtMs = nowMs,
            ).let { snap ->
                val state = when {
                    settings.weatherPlace == null -> WeatherState.NOT_SET
                    snap.weather != null -> WeatherState.OK
                    else -> WeatherState.UNAVAILABLE
                }
                snap.copy(weatherState = state)
            }
        }

    private suspend fun <T> part(block: suspend () -> T): T? = try {
        block()
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        android.util.Log.w("Screensaver", "part failed: ${e.javaClass.simpleName}")
        null
    }

    private suspend fun features(settings: ScreensaverSettings, year: Int): List<SsFeature> {
        val db = deps.database()
        val repo = deps.repository()
        // The repository's category lists are already kids-safe on a Kids profile.
        val vodCats = repo.getVodCategories().first().associate { it.categoryId to it.categoryName }
        val seriesCats = repo.getSeriesCategories().first().associate { it.categoryId to it.categoryName }
        val movies = db.vodDao().randomWithArt(POOL).filter { it.categoryId in vodCats }.map { v ->
            SsCandidate(SsKind.MOVIE, v.streamId, v.name, vodCats[v.categoryId], null, v.rating, v.streamIcon,
                null, v.containerExtension, v.isFavorite)
        }
        val series = db.seriesDao().randomWithArt(POOL / 2).filter { it.categoryId in seriesCats }.map { s ->
            SsCandidate(SsKind.SERIES, s.seriesId, s.name, seriesCats[s.categoryId], s.genre, s.rating, s.cover,
                s.plot, favorite = s.isFavorite)
        }
        return MoviePicker.pick(movies + series, settings, year)
    }

    private suspend fun channels(settings: ScreensaverSettings, nowMs: Long): List<SsChannel> {
        val db = deps.database()
        val favs = deps.repository().getFavoriteChannels().first().filter { !it.isHidden }
        val chosen = if (settings.channels.isEmpty()) favs.take(ScreensaverSettings.MAX_CHANNELS)
        else settings.channels.mapNotNull { id -> favs.firstOrNull { it.streamId == id } }
        if (chosen.isEmpty()) return emptyList()
        val programs = db.epgDao().getProgramsBetween(chosen.map { it.streamId }, -1, nowMs, nowMs + 8 * 3_600_000L)
            .groupBy { it.streamId }
        return chosen.map { ch ->
            val list = programs[ch.streamId].orEmpty().map {
                SsProgram(it.title.trim(), it.description.trim(), ms(it.startTimestamp), ms(it.stopTimestamp))
            }.sortedBy { it.startMs }
            val now = list.firstOrNull { it.isOn(nowMs) }
            val next = list.firstOrNull { it.startMs >= (now?.stopMs ?: nowMs) && it !== now }
            SsChannel(ch.streamId, ch.name, ch.streamIcon, now, next)
        }
    }

    private suspend fun resume(): List<SsResume> {
        val db = deps.database()
        val repo = deps.repository()
        // Same rule as the picks: only categories this profile can see (kids-safe on a Kids profile).
        val vodCats = repo.getVodCategories().first().mapTo(HashSet()) { it.categoryId }
        val seriesCats = repo.getSeriesCategories().first().mapTo(HashSet()) { it.categoryId }
        val movies = db.vodDao().getInProgressVodRecent(8).filter { it.categoryId in vodCats }.map { v ->
            SsResume(SsKind.MOVIE, v.streamId, MoviePicker.cleanTitle(v.name), v.streamIcon,
                (v.watchedMs.toFloat() / v.durationMs.coerceAtLeast(1)).coerceIn(0f, 1f), v.watchedMs, v.containerExtension)
        }
        val shows = db.seriesDao().getInProgressSeriesLimited(6, 0.95).filter { it.series.categoryId in seriesCats }.map { r ->
            SsResume(SsKind.SERIES, r.series.seriesId, r.series.name, r.series.cover,
                (r.lastEpisodeWatchedMs.toFloat() / r.lastEpisodeDurationMs.coerceAtLeast(1)).coerceIn(0f, 1f),
                r.lastEpisodeWatchedMs, season = r.lastSeason, episode = r.lastEpisode)
        }
        return (movies + shows).filter { !com.iptvapp.util.KidsFilter.isAdult(it.title) }.take(10)
    }

    private suspend fun sports(nowMs: Long): List<SsSports> =
        SportsFinder.find(deps.database(), aheadHours = 12).filter { it.stopMs > nowMs }.take(8).map { g ->
            SsSports(g.league, g.title, g.startMs, g.stopMs, g.channel.network, g.channel.streamId, g.channel.serverIndex)
        }

    private fun scores(nowMs: Long): List<SsScore> =
        LiveScores.events(nowMs = nowMs).filter { it.state != "pre" }.sortedBy { if (it.state == "in") 0 else 1 }.take(8).map { e ->
            SsScore(e.league, "${e.away.abbr} ${e.away.score}  ·  ${e.home.abbr} ${e.home.score}", e.detail, e.state == "in")
        }

    /**
     * The provider's description, genres, year and backdrop for one movie, kept for the session.
     * Asked for one movie at a time (the one about to be shown), at most every [DETAILS_GAP_MS].
     */
    suspend fun details(feature: SsFeature): SsFeature {
        if (feature.kind != SsKind.MOVIE) return feature
        // Keyed by account too: another provider can reuse the same movie number. Without the
        // app's services (never in the app; only bare test apps) the movie is shown as it is.
        val account = try {
            deps.preferences().credentials.first().let { "${it.serverUrl}|${it.username}" }
        } catch (e: IllegalStateException) {
            return feature
        }
        val key = "$account|${feature.id}"
        synchronized(detailCache) { detailCache[key] }?.let { return merge(feature, it) }
        val now = System.currentTimeMillis()
        if (now - lastDetailAt < DETAILS_GAP_MS) return feature
        lastDetailAt = now
        val info = withContext(Dispatchers.IO) {
            part { withTimeoutOrNull(10_000L) { deps.repository().fetchVodInfo(feature.id) } }
        }
        val d = (info as? Resource.Success)?.data?.info ?: return feature
        synchronized(detailCache) {
            if (detailCache.size > 80) detailCache.clear()
            detailCache[key] = d
        }
        return merge(feature, d)
    }

    private fun merge(f: SsFeature, d: com.iptvapp.data.api.VodInfoDetail): SsFeature {
        val year = f.year ?: com.iptvapp.data.moviechannels.MovieFacts.yearFromReleaseDate(d.releaseDate, Calendar.getInstance().get(Calendar.YEAR))
        val text = (d.plot ?: d.description)?.trim()?.takeIf { it.length > 10 }?.let { MoviePicker.clip(it, 260) }
        val genres = f.genres.ifEmpty {
            d.genre.orEmpty().split(',', '/', '|').map { it.trim() }.filter { it.isNotEmpty() && it.length < 24 }.take(3)
        }
        val backdrop = d.backdropPath.orEmpty().firstOrNull { it.startsWith("http") }
        return f.copy(
            year = year,
            description = f.description ?: text,
            genres = genres,
            rating = f.rating ?: com.iptvapp.data.moviechannels.MovieFacts.rating10(d.rating),
            backdrop = backdrop ?: f.backdrop,
        )
    }

    companion object {
        private const val POOL = 400
        const val DETAILS_GAP_MS = 40_000L
        private val detailCache = HashMap<String, com.iptvapp.data.api.VodInfoDetail>()
        @Volatile private var lastDetailAt = 0L

        fun ms(t: Long) = if (t < 100_000_000_000L) t * 1000L else t
    }
}
