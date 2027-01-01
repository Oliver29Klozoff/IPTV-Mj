package com.iptvapp.data.search

import com.iptvapp.data.channel.ChannelNumbering
import com.iptvapp.data.channel.LcnMode
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.local.entities.ChannelEntity
import com.iptvapp.data.local.entities.EpgEntity
import com.iptvapp.data.local.entities.MergedChannelEntity
import com.iptvapp.data.local.entities.MergedSeriesEntity
import com.iptvapp.data.local.entities.MergedVodEntity
import com.iptvapp.data.local.entities.RecordingEntity
import com.iptvapp.data.local.entities.SeriesEntity
import com.iptvapp.data.local.entities.VodEntity
import com.iptvapp.data.moviechannels.MovieChannelSchedule
import com.iptvapp.data.moviechannels.MovieChannels
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.util.CategoryLanguage
import com.iptvapp.util.MovieSearch
import com.iptvapp.util.Resource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/** One result of [UniversalSearch]. [title] is what's matched and shown; [provider] names the
 * provider for anything that has one. */
sealed class SearchHit {
    abstract val title: String
    abstract val provider: String?
    abstract val kind: Kind

    /** How well this copy of a channel has played (see FeedScore). [rated] false is a copy never played. */
    data class Feed(val score: Int, val rated: Boolean)

    enum class Kind(val label: String) {
        CHANNEL("Live"), ON_NOW("On now"), MOVIE("Movie"), SERIES("Series"), EPISODE("Episode"),
        RECORDING("Recording"), CATCH_UP("Catch-up"), UPCOMING("Upcoming"),
        /** Movie Channels: a channel by name, a title on air now, a title coming up today or the next day. */
        MC_CHANNEL("Movie Channel"), MC_ON_AIR("On Air"), MC_COMING_UP("Coming Up")
    }

    /** A live channel: [channel] on the main provider, or [merged] on another. */
    data class Channel(
        val channel: ChannelEntity?, val merged: MergedChannelEntity?, override val provider: String?,
        val feed: Feed? = null,
    ) : SearchHit() {
        override val title get() = channel?.name ?: merged?.name.orEmpty()
        override val kind get() = Kind.CHANNEL
        val icon get() = channel?.streamIcon ?: merged?.streamIcon
    }

    /** A guide programme: on now, upcoming, or past and replayable (catch-up, main provider only). */
    data class Program(
        val channel: ChannelEntity?, val merged: MergedChannelEntity?, val programTitle: String,
        val startMs: Long, val stopMs: Long, override val kind: Kind, override val provider: String?,
        val feed: Feed? = null,
    ) : SearchHit() {
        override val title get() = programTitle
        val channelName get() = channel?.name ?: merged?.name.orEmpty()
        val icon get() = channel?.streamIcon ?: merged?.streamIcon
    }

    data class Movie(val vod: VodEntity?, val merged: MergedVodEntity?, override val provider: String?) : SearchHit() {
        override val title get() = vod?.name ?: merged?.name.orEmpty()
        override val kind get() = Kind.MOVIE
        val poster get() = vod?.streamIcon ?: merged?.streamIcon
    }

    data class Series(val series: SeriesEntity?, val merged: MergedSeriesEntity?, override val provider: String?) : SearchHit() {
        override val title get() = series?.name ?: merged?.name.orEmpty()
        override val kind get() = Kind.SERIES
        val cover get() = series?.cover ?: merged?.cover
    }

    /** An episode inside a series that matched (episodes aren't stored; see [UniversalSearch.episodes]). */
    data class Episode(
        val series: Series, val season: Int, val episode: Int, val episodeTitle: String
    ) : SearchHit() {
        override val title get() = episodeTitle
        override val provider get() = series.provider
        override val kind get() = Kind.EPISODE
    }

    /**
     * A Movie Channel ([Kind.MC_CHANNEL], [item] = what's on now, if known), or a title on its
     * actual schedule: on air now ([Kind.MC_ON_AIR]) or coming up ([Kind.MC_COMING_UP]), from
     * [startMs] to [stopMs] on the channel's clock (a started-over channel's delay included).
     * Holds no stream link: playing it asks the channel again (see MovieChannelSearchActions).
     */
    data class MovieChannelHit(
        val channel: com.iptvapp.data.moviechannels.MovieChannels.Channel,
        val item: com.iptvapp.data.moviechannels.MovieChannels.Title?,
        val startMs: Long, val stopMs: Long, override val kind: Kind,
    ) : SearchHit() {
        override val title get() = if (kind == Kind.MC_CHANNEL) channel.name else item?.let { it.seriesName ?: it.name }.orEmpty()
        override val provider: String? get() = null
        val image get() = item?.poster
    }

    data class Recording(val recording: RecordingEntity) : SearchHit() {
        override val title get() = recording.programTitle ?: recording.channelName
        override val provider: String? get() = null
        override val kind get() = Kind.RECORDING
    }
}

/**
 * One search across everything MKTV knows, on every configured provider: live channels, the
 * guide (on now, upcoming, and replayable past programmes), movies, series, episodes and
 * recordings, best match first.
 *
 * Everything but episodes is a local lookup. Episodes aren't stored — a series' episodes come
 * from its provider when it's opened — so [episodes] is a second step: for a query that starts
 * with a series' name ("breaking bad s5e14", "the office dinner party") it asks that series'
 * provider for its episodes and matches the rest.
 */
@Singleton
class UniversalSearch @Inject constructor(
    private val repository: XtreamRepository,
    private val db: IptvDatabase,
    private val prefs: PreferencesManager,
    private val movieChannels: javax.inject.Provider<com.iptvapp.data.moviechannels.MovieChannels>,
) {
    companion object {
        /** How long a search waits for Movie Channel schedules not built yet. */
        const val MOVIE_CHANNEL_BUDGET_MS = 8_000L
        /** Schedules built at once for a search. */
        const val MOVIE_CHANNEL_PARALLEL = 4

        /** How far back catch-up looks (the longest archive a provider commonly keeps). */
        const val CATCH_UP_DAYS = 7L
        /** How far ahead upcoming looks. */
        const val UPCOMING_DAYS = 3L
        /** At most this many of each kind, so a broad query keeps every kind (and its filter). */
        const val MAX_PER_KIND = 150

        /** [local] and what a Roost found, each title once. */
        fun joined(local: List<SearchHit>, roost: List<SearchHit>): List<SearchHit> {
            fun key(hit: SearchHit): Any? = when (hit) {
                is SearchHit.Movie -> Triple("m", hit.merged?.serverIndex ?: -1, hit.merged?.streamId ?: hit.vod?.streamId)
                is SearchHit.Series -> Triple("s", hit.merged?.serverIndex ?: -1, hit.merged?.seriesId ?: hit.series?.seriesId)
                else -> null
            }
            val have = local.mapNotNullTo(HashSet(), ::key)
            return local + roost.filter { have.add(key(it) ?: return@filter true) }
        }

        /** [ranked], keeping only the first [MAX_PER_KIND] of each kind, in order. */
        fun capPerKind(ranked: List<SearchHit>): List<SearchHit> {
            val counts = HashMap<SearchHit.Kind, Int>()
            return ranked.filter { hit ->
                val n = counts.getOrDefault(hit.kind, 0)
                counts[hit.kind] = n + 1
                n < MAX_PER_KIND
            }
        }

        // Equal scores: the kind most likely meant first.
        // Movie Channels: a title on air sits with what's on now; one coming up ahead of
        // catch-up and the live guide's upcoming (it plays from the start at its time).
        private val kindOrder = listOf(
            SearchHit.Kind.CHANNEL, SearchHit.Kind.MC_CHANNEL, SearchHit.Kind.ON_NOW, SearchHit.Kind.MC_ON_AIR,
            SearchHit.Kind.MOVIE, SearchHit.Kind.SERIES, SearchHit.Kind.EPISODE, SearchHit.Kind.RECORDING,
            SearchHit.Kind.MC_COMING_UP, SearchHit.Kind.CATCH_UP, SearchHit.Kind.UPCOMING
        )

        /**
         * [hits] best first: closest title, then kind, then favorites, then the copy that has
         * played best (feed score, so ESPN on a solid provider beats ESPN on a flaky one), then
         * shorter titles.
         *
         * Digits ("206") also match channel numbers under [lcnMode]: the channel numbered
         * exactly that comes first of all, and channels whose number starts with them rank as
         * a title starting with them would, lowest number first.
         */
        fun rank(hits: List<SearchHit>, query: String, lcnMode: LcnMode = LcnMode.OFF): List<SearchHit> {
            val q = MovieSearch.normalizeTitle(query).lowercase()
            val number = ChannelNumbering.numberQuery(query)?.takeIf { ChannelNumbering.searchesNumbers(lcnMode) }
            val exact = number?.toIntOrNull()
            return hits.map { hit ->
                val t = MovieSearch.normalizeTitle(hit.title).lowercase()
                // An episode is only found when the query named its series and the episode
                // (see episodes): it is what was asked for, whatever its own title.
                var score = if (hit is SearchHit.Episode) 0 else MovieSearch.score(t, q)
                val shown = if (number != null) channelNumberOf(hit, lcnMode) else null
                val numbered = number != null && shown != null && shown.toString().startsWith(number)
                if (numbered) score = if (shown == exact) EXACT_NUMBER else minOf(score, 1)
                // A Movie Channel title matched as part of a word ranks after every good match.
                if (hit is SearchHit.MovieChannelHit && score >= 4 && !t.contains(q)) score = 5
                Ranked(hit, score, kindOrder.indexOf(hit.kind), if (numbered) shown!! else Int.MAX_VALUE,
                    if (isFavorite(hit)) 0 else 1, -feedScoreOf(hit), t.length)
            }.sortedWith(compareBy<Ranked>({ it.score }, { it.kind }, { it.number }, { it.favorite }, { it.feed }, { it.length }))
                .map { it.hit }
        }

        /** Ahead of every title score (0 is an exact title). */
        private const val EXACT_NUMBER = -1

        /** The number search finds a channel result by (main provider only), or null. */
        fun channelNumberOf(hit: SearchHit, lcnMode: LcnMode): Int? =
            (hit as? SearchHit.Channel)?.channel?.let { ChannelNumbering.searchableNumber(lcnMode, it) }

        /** Whether [query] is enough to search: 2 characters, or 1 digit when numbers are searched. */
        fun canSearch(query: String, lcnMode: LcnMode): Boolean {
            val q = query.trim()
            return q.length >= 2 || (ChannelNumbering.numberQuery(q) != null && ChannelNumbering.searchesNumbers(lcnMode))
        }

        private data class Ranked(
            val hit: SearchHit, val score: Int, val kind: Int, val number: Int, val favorite: Int, val feed: Int, val length: Int,
        )

        /** A copy never played sits between proven and poor ones, as in backup choice. */
        private fun feedScoreOf(hit: SearchHit): Int = when (hit) {
            is SearchHit.Channel -> hit.feed?.score
            is SearchHit.Program -> hit.feed?.score
            else -> null
        } ?: com.iptvapp.util.FeedScore.UNKNOWN

        private fun isFavorite(hit: SearchHit) = when (hit) {
            is SearchHit.Channel -> hit.channel?.isFavorite == true || hit.merged?.isFavorite == true
            is SearchHit.Movie -> hit.vod?.isFavorite == true || hit.merged?.isFavorite == true
            is SearchHit.Series -> hit.series?.isFavorite == true || hit.merged?.isFavorite == true
            else -> false
        }

        private fun ms(t: Long) = if (t < 100_000_000_000L) t * 1000L else t

        /** Whether [program] on [channel] can be replayed (same rule as the guide's). */
        fun canReplay(channel: ChannelEntity, program: EpgEntity, nowMs: Long): Boolean =
            canReplay(channel.tvArchive, channel.tvArchiveDuration, program, nowMs)

        /** The same rule from a channel's archive flag and days, for any provider. */
        fun canReplay(tvArchive: Int, tvArchiveDuration: Int, program: EpgEntity, nowMs: Long): Boolean {
            if (tvArchive != 1 || ms(program.stopTimestamp) > nowMs) return false
            if (program.hasArchive == 1) return true
            val days = tvArchiveDuration.takeIf { it > 0 } ?: 3
            return ms(program.startTimestamp) >= nowMs - days * 86_400_000L
        }

        // "s5e14", "s05 e14", "5x14" at the end of a query.
        private val episodeCode = Regex("""^(.*?)\s*(?:s(\d{1,2})\s*e(\d{1,3})|(\d{1,2})x(\d{1,3}))$""", RegexOption.IGNORE_CASE)

        /** What a query asks of a series it starts with: its rest as a title, or a season and episode. */
        data class EpisodeAsk(val seriesPart: String, val titlePart: String?, val season: Int?, val episode: Int?)

        fun parseEpisodeAsk(query: String): EpisodeAsk? {
            val q = query.trim()
            episodeCode.matchEntire(q)?.let { m ->
                val name = m.groupValues[1].trim()
                if (name.isEmpty()) return null
                val season = (m.groupValues[2].ifEmpty { m.groupValues[4] }).toInt()
                val episode = (m.groupValues[3].ifEmpty { m.groupValues[5] }).toInt()
                return EpisodeAsk(name, null, season, episode)
            }
            return null
        }

        /** Whether a Movie Channel [title] (normalized, lowercase) matches [q]: by word start, or anywhere in it. */
        fun movieChannelMatches(title: String, q: String): Boolean =
            q.isNotEmpty() && (MovieSearch.score(title, q) <= 3 || MovieSearch.normalizeTitle(title).lowercase().contains(q))

        /**
         * [query]'s matches on one Movie Channel: the channel itself by name, and each title in
         * [slots] (its schedule, today and the next day) that is on air at [nowMs] or still to
         * come, once per title: on air if it is, else its next airing.
         */
        fun matchMovieChannel(
            query: String,
            channel: com.iptvapp.data.moviechannels.MovieChannels.Channel,
            slots: List<com.iptvapp.data.moviechannels.MovieChannelSchedule.Slot<com.iptvapp.data.moviechannels.MovieChannels.Title>>,
            nowMs: Long,
        ): List<SearchHit.MovieChannelHit> {
            val q = MovieSearch.normalizeTitle(query).lowercase()
            if (q.length < 2) return emptyList()
            val out = ArrayList<SearchHit.MovieChannelHit>()
            val onNow = slots.firstOrNull { it.startMs <= nowMs && it.endMs > nowMs }
            if (movieChannelMatches(channel.name, q)) {
                out += SearchHit.MovieChannelHit(channel, onNow?.item, onNow?.startMs ?: 0L, onNow?.endMs ?: 0L, SearchHit.Kind.MC_CHANNEL)
            }
            val seen = HashSet<String>()
            for (slot in slots.sortedBy { it.startMs }) {
                if (slot.endMs <= nowMs) continue
                val t = slot.item
                val names = listOfNotNull(t.seriesName, t.name)
                if (names.none { movieChannelMatches(it, q) }) continue
                // An episode is found by its series or its own title, once per episode.
                if (!seen.add(t.id)) continue
                val kind = if (slot.startMs <= nowMs) SearchHit.Kind.MC_ON_AIR else SearchHit.Kind.MC_COMING_UP
                out += SearchHit.MovieChannelHit(channel, t, slot.startMs, slot.endMs, kind)
            }
            return out
        }
    }

    /** Movie Channel results, and how many channels' schedules weren't ready in time ([pending]). */
    data class MovieChannelResults(val hits: List<SearchHit>, val pending: Int)

    /**
     * [query] on every Movie Channel the Movie Channels screen lists (so US ONLY, the profile,
     * the provider, Kids safe, preferences and Not Interested all apply as they do there): the
     * channels by name, and their titles on air now or coming up, from each channel's actual
     * schedule for today and the next schedule day. Schedules already built come straight from
     * memory; the rest are built a few at a time within [budgetMs], and any not ready by then are
     * counted in [MovieChannelResults.pending] rather than reported as no match.
     */
    suspend fun movieChannelHits(
        query: String,
        nowMs: Long = System.currentTimeMillis(),
        budgetMs: Long = MOVIE_CHANNEL_BUDGET_MS,
    ): MovieChannelResults = coroutineScope {
        val q = query.trim()
        if (q.length < 2) return@coroutineScope MovieChannelResults(emptyList(), 0)
        val channels = movieChannels.get().channels(nowMs)
        if (channels.isEmpty()) return@coroutineScope MovieChannelResults(emptyList(), 0)
        val gate = kotlinx.coroutines.sync.Semaphore(MOVIE_CHANNEL_PARALLEL)
        // Kept as each arrives, so a budget running out keeps what was found: today's schedule
        // without tomorrow's, or only the channel's name.
        val todays = java.util.concurrent.ConcurrentHashMap<String, List<MovieChannelSchedule.Slot<MovieChannels.Title>>>()
        val nexts = java.util.concurrent.ConcurrentHashMap<String, List<MovieChannelSchedule.Slot<MovieChannels.Title>>>()
        // Channels whose two days were both built: a failed lookup stays pending, never "no match".
        val searched = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        withTimeoutOrNull(budgetMs) {
            channels.map { channel ->
                async {
                    gate.acquire()
                    try {
                        val mc = movieChannels.get()
                        var ok = true
                        todays[channel.key] = try { mc.lineup(channel, nowMs) } catch (e: Exception) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            ok = false
                            emptyList()
                        }
                        // The next schedule day, asked for even when today has nothing (a
                        // preference change may start tomorrow). Overlap with a started-over
                        // channel's two-day line-up is dropped below.
                        nexts[channel.key] = try { mc.lineup(channel, mc.nextScheduleDayMs(channel, nowMs)) } catch (e: Exception) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            ok = false
                            emptyList()
                        }
                        if (ok && mc.lineupComplete(channel, nowMs) && mc.lineupComplete(channel, mc.nextScheduleDayMs(channel, nowMs))) searched.add(channel.key)
                    } finally {
                        gate.release()
                    }
                }
            }.awaitAll()
        }
        val hits = channels.flatMap { channel ->
            val slots = (todays[channel.key].orEmpty() + nexts[channel.key].orEmpty()).distinctBy { it.startMs }
            matchMovieChannel(q, channel, slots, nowMs)
        }
        val guard = com.iptvapp.data.profile.KidsGuard.forActive(db, prefs.kidsSafeMode.first())
        MovieChannelResults(if (guard == null) hits else hits.filter(guard::allows), channels.count { it.key !in searched })
    }

    /**
     * Everything local that matches [query], ranked. Programmes are kept one per channel and
     * title: the airing on now, else the next one, else the latest replayable one.
     */
    suspend fun search(query: String, nowMs: Long = System.currentTimeMillis()): List<SearchHit> = coroutineScope {
        val q = query.trim()
        val lcnMode = prefs.lcnMode.first()
        // One digit is a channel number ("7"); one letter is too little to search.
        if (!canSearch(q, lcnMode)) return@coroutineScope emptyList()
        val numberOnly = q.length < 2
        val primaryLabel = prefs.serverNickname.first().ifBlank { "Primary" }
        val englishOnly = prefs.englishOnlyMovies.first()

        val channels = async { channels(q, primaryLabel) }
        val programs = async { if (q.length >= 3) programs(q, nowMs, primaryLabel) else emptyList() }
        val movies = async { if (numberOnly) emptyList() else movies(q, primaryLabel, englishOnly) }
        val series = async { if (numberOnly) emptyList() else series(q, primaryLabel, englishOnly) }
        val recordings = async { if (numberOnly) emptyList() else db.recordingDao().search(q).map { SearchHit.Recording(it) } }
        val all = withFeeds(listOf(channels, programs, movies, series, recordings).awaitAll().flatten())
        // A Kids profile: nothing adult (title or category), whichever list it came from.
        val guard = com.iptvapp.data.profile.KidsGuard.forActive(db, prefs.kidsSafeMode.first())
        withContext(Dispatchers.Default) { capPerKind(rank(if (guard == null) all else all.filter(guard::allows), q, lcnMode)) }
    }

    /** What a Roost found beyond what is on this device. [failed]: it didn't answer, so some may be missing. */
    class RoostResults(val hits: List<SearchHit>, val failed: Boolean)

    suspend fun canAskRoost(): Boolean = repository.canFindOnRoost()

    /** Movies and shows on a Roost server, by title, under the same settings as [search]. Empty without one. */
    suspend fun onRoost(query: String): RoostResults {
        val q = query.trim()
        if (q.length < 2) return RoostResults(emptyList(), false)
        val found = repository.findOnRoost(parseEpisodeAsk(q)?.seriesPart ?: q)
        if (found.isEmpty) return RoostResults(emptyList(), found.failed)
        val label = prefs.serverNickname.first().ifBlank { "Primary" }
        val englishOnly = prefs.englishOnlyMovies.first()
        val movieGroups = if (englishOnly) englishCategoryIds(repository.getVodCategories().first()) else null
        val seriesGroups = if (englishOnly) englishCategoryIds(repository.getSeriesCategories().first()) else null
        val hits = ArrayList<SearchHit>()
        for ((server, ids) in found.movies) {
            if (server == -1) db.vodDao().getVodByIds(ids).filter { movieGroups == null || it.categoryId in movieGroups }.mapTo(hits) { SearchHit.Movie(it, null, label) }
            else ids.mapNotNull { repository.getMergedVodByIndexAndId(server, it) }
                .filter { !it.isHidden && (!englishOnly || CategoryLanguage.isEnglish(it.categoryName)) }.mapTo(hits) { SearchHit.Movie(null, it, it.serverNickname) }
        }
        for ((server, ids) in found.series) {
            if (server == -1) db.seriesDao().getSeriesByIds(ids).filter { !it.isHidden && (seriesGroups == null || it.categoryId in seriesGroups) }.mapTo(hits) { SearchHit.Series(it, null, label) }
            else ids.mapNotNull { repository.getMergedSeriesByIndexAndId(server, it) }
                .filter { !it.isHidden && (!englishOnly || CategoryLanguage.isEnglish(it.categoryName)) }.mapTo(hits) { SearchHit.Series(null, it, it.serverNickname) }
        }
        val guard = com.iptvapp.data.profile.KidsGuard.forActive(db, prefs.kidsSafeMode.first())
        return RoostResults(if (guard == null) hits else hits.filter(guard::allows), found.failed)
    }

    /** Channel and programme hits with their copy's feed score, looked up once for the lot. */
    private suspend fun withFeeds(hits: List<SearchHit>): List<SearchHit> {
        fun keyOf(channel: ChannelEntity?, merged: MergedChannelEntity?) =
            if (channel != null) -1 to channel.streamId else merged?.let { it.serverIndex to it.streamId }
        val keys = hits.mapNotNull {
            when (it) {
                is SearchHit.Channel -> keyOf(it.channel, it.merged)
                is SearchHit.Program -> keyOf(it.channel, it.merged)
                else -> null
            }
        }.toSet()
        if (keys.isEmpty()) return hits
        val feeds = try { repository.feedQuality(keys) } catch (_: Exception) { return hits }
        if (feeds.isEmpty()) return hits
        return hits.map { hit ->
            when (hit) {
                is SearchHit.Channel -> feeds[keyOf(hit.channel, hit.merged)]?.let { hit.copy(feed = it) } ?: hit
                is SearchHit.Program -> feeds[keyOf(hit.channel, hit.merged)]?.let { hit.copy(feed = it) } ?: hit
                else -> hit
            }
        }
    }

    private suspend fun channels(q: String, primaryLabel: String): List<SearchHit> {
        val primary = repository.searchChannels(q).first().map { SearchHit.Channel(it, null, primaryLabel) }
        val merged = repository.searchMergedChannels(q).first().map { SearchHit.Channel(null, it, it.serverNickname) }
        return primary + merged
    }

    private suspend fun programs(q: String, nowMs: Long, primaryLabel: String): List<SearchHit> {
        val nowSec = nowMs / 1000
        val rows = db.epgDao().searchProgramTitles(q, nowSec, nowSec + UPCOMING_DAYS * 86_400) +
            db.epgDao().searchReplayableProgramTitles(q, nowSec, nowSec - CATCH_UP_DAYS * 86_400) +
            db.epgDao().searchReplayableMergedProgramTitles(q, nowSec, nowSec - CATCH_UP_DAYS * 86_400)
        if (rows.isEmpty()) return emptyList()
        val primary = rows.filter { it.serverIndex == -1 }.map { it.streamId }.distinct().chunked(900)
            .flatMap { db.channelDao().getChannelsByIds(it) }.associateBy { it.streamId }
        val merged = HashMap<Pair<Int, Int>, MergedChannelEntity>()
        rows.filter { it.serverIndex != -1 }.groupBy { it.serverIndex }.forEach { (idx, list) ->
            list.map { it.streamId }.distinct().chunked(900).forEach { ids ->
                db.mergedChannelDao().getByServerAndIds(idx, ids).forEach { merged[idx to it.streamId] = it }
            }
        }
        val best = LinkedHashMap<Triple<Int, Int, String>, SearchHit.Program>()
        for (row in rows) {
            val channel = if (row.serverIndex == -1) primary[row.streamId] else null
            val other = if (row.serverIndex != -1) merged[row.serverIndex to row.streamId] else null
            if (channel == null && other == null) continue
            if (channel?.isHidden == true || other?.isHidden == true) continue
            val start = ms(row.startTimestamp)
            val stop = ms(row.stopTimestamp)
            val kind = when {
                start <= nowMs && stop > nowMs -> SearchHit.Kind.ON_NOW
                start > nowMs -> SearchHit.Kind.UPCOMING
                channel != null && canReplay(channel, row, nowMs) -> SearchHit.Kind.CATCH_UP
                other != null && canReplay(other.tvArchive, other.tvArchiveDuration, row, nowMs) -> SearchHit.Kind.CATCH_UP
                else -> continue
            }
            val hit = SearchHit.Program(channel, other, row.title, start, stop, kind, other?.serverNickname ?: primaryLabel)
            val key = Triple(row.serverIndex, row.streamId, row.title.trim().lowercase())
            val kept = best[key]
            if (kept == null || better(hit, kept)) best[key] = hit
        }
        return best.values.toList()
    }

    // On now beats upcoming beats catch-up; the sooner upcoming and the latest catch-up win.
    private fun better(a: SearchHit.Program, b: SearchHit.Program): Boolean {
        val order = listOf(SearchHit.Kind.ON_NOW, SearchHit.Kind.UPCOMING, SearchHit.Kind.CATCH_UP)
        val ka = order.indexOf(a.kind)
        val kb = order.indexOf(b.kind)
        if (ka != kb) return ka < kb
        return if (a.kind == SearchHit.Kind.CATCH_UP) a.startMs > b.startMs else a.startMs < b.startMs
    }

    private suspend fun movies(q: String, primaryLabel: String, englishOnly: Boolean): List<SearchHit> {
        val filter = XtreamRepository.MovieSearchFilter(
            categoryIds = if (englishOnly) englishCategoryIds(repository.getVodCategories().first()) else null,
            otherCategoryNames = if (englishOnly) repository.otherProviderMovieCategoryNames().filter { CategoryLanguage.isEnglish(it) } else null
        )
        val (primary, merged) = repository.searchMoviesEverywhere(q, filter)
        return primary.map { SearchHit.Movie(it, null, primaryLabel) } + merged.map { SearchHit.Movie(null, it, it.serverNickname) }
    }

    private suspend fun series(q: String, primaryLabel: String, englishOnly: Boolean): List<SearchHit> {
        val allowed = if (englishOnly) englishCategoryIds(repository.getSeriesCategories().first()) else null
        // A query naming an episode ("breaking bad s5e14") finds its series by the name part.
        val name = parseEpisodeAsk(q)?.seriesPart ?: q
        val primary = repository.searchSeries(name).first()
            .filter { allowed == null || it.categoryId in allowed }
            .map { SearchHit.Series(it, null, primaryLabel) }
        val merged = repository.searchMergedSeries(name).first()
            .filter { !englishOnly || CategoryLanguage.isEnglish(it.categoryName) }
            .map { SearchHit.Series(null, it, it.serverNickname) }
        return primary + merged
    }

    /** Series on any provider whose bare name is exactly [name] (normalized, lowercase), under
     * the English-only setting like [series]. */
    private suspend fun seriesNamed(name: String): List<SearchHit.Series> {
        fun same(title: String) = MovieSearch.normalizeTitle(title).lowercase() == name
        val primaryLabel = prefs.serverNickname.first().ifBlank { "Primary" }
        val englishOnly = prefs.englishOnlyMovies.first()
        val allowed = if (englishOnly) englishCategoryIds(repository.getSeriesCategories().first()) else null
        return repository.searchSeries(name).first()
            .filter { same(it.name) && (allowed == null || it.categoryId in allowed) }
            .map { SearchHit.Series(it, null, primaryLabel) } +
            repository.searchMergedSeries(name).first()
                .filter { same(it.name) && (!englishOnly || CategoryLanguage.isEnglish(it.categoryName)) }
                .map { SearchHit.Series(null, it, it.serverNickname) }
    }

    // Null when no category is English, so the setting doesn't hide everything on a provider
    // whose names it can't read (the Movies grid does the same).
    private fun englishCategoryIds(categories: List<com.iptvapp.data.local.entities.CategoryEntity>): Set<String>? =
        categories.filter { CategoryLanguage.isEnglish(it.categoryName) }.map { it.categoryId }.toSet().ifEmpty { null }

    /**
     * Episodes for [query] within the series [ranked] found: a series whose name the query
     * starts with, and the rest is a season/episode ("s5e14", "5x14") or words from an episode
     * title. Asks at most [maxSeries] series' providers, each within [timeoutMs].
     */
    suspend fun episodes(query: String, ranked: List<SearchHit>, maxSeries: Int = 2, timeoutMs: Long = 5_000): List<SearchHit.Episode> {
        val q = query.trim()
        val ask = parseEpisodeAsk(q)
        val normalizedQuery = MovieSearch.normalizeTitle(ask?.seriesPart ?: q).lowercase()
        var candidates = ranked.filterIsInstance<SearchHit.Series>().mapNotNull { s ->
            val name = MovieSearch.normalizeTitle(s.title).lowercase()
            when {
                ask != null && normalizedQuery == name -> s to ask
                ask == null && normalizedQuery.startsWith("$name ") ->
                    s to EpisodeAsk(name, normalizedQuery.removePrefix("$name ").trim(), null, null)
                else -> null
            }
        }.take(maxSeries)
        // "world of wonders dinner": the series search wanted every word in the name, so it
        // found nothing. Its name is then the longest run of leading words that is one.
        val words = normalizedQuery.split(' ').filter { it.isNotEmpty() }
        if (candidates.isEmpty() && ask == null && words.size >= 2) {
            for (k in words.size - 1 downTo 1) {
                val name = words.take(k).joinToString(" ")
                val found = seriesNamed(name)
                if (found.isNotEmpty()) {
                    val rest = words.drop(k).joinToString(" ")
                    candidates = found.take(maxSeries).map { it to EpisodeAsk(name, rest, null, null) }
                    break
                }
            }
        }
        if (candidates.isEmpty()) return emptyList()
        return coroutineScope {
            candidates.map { (series, want) ->
                async {
                    val info = withTimeoutOrNull(timeoutMs) {
                        val merged = series.merged
                        if (merged != null) repository.fetchMergedSeriesInfo(merged.serverIndex, merged.seriesId)
                        else repository.fetchSeriesInfo(series.series?.seriesId ?: return@withTimeoutOrNull null)
                    }
                    val episodes = (info as? Resource.Success)?.data?.episodes?.values?.flatten().orEmpty()
                    episodes.filter { ep ->
                        when {
                            want.season != null -> ep.season == want.season && ep.episodeNum == want.episode
                            !want.titlePart.isNullOrBlank() -> MovieSearch.normalizeTitle(ep.title).lowercase().contains(want.titlePart)
                            else -> false
                        }
                    }.sortedWith(compareBy({ it.season }, { it.episodeNum })).take(20)
                        .map { SearchHit.Episode(series, it.season, it.episodeNum, it.title) }
                }
            }.awaitAll().flatten()
        }
    }
}
