package com.iptvapp.data.concierge

import com.iptvapp.data.concierge.ConciergeMatch.Fit
import com.iptvapp.data.concierge.ConciergeQuery.ContentType
import com.iptvapp.data.concierge.ConciergeQuery.Goal
import com.iptvapp.data.concierge.ConciergeQuery.TimeWindow
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.local.entities.ChannelEntity
import com.iptvapp.data.local.entities.EpgEntity
import com.iptvapp.data.local.entities.MergedChannelEntity
import com.iptvapp.data.local.entities.MergedVodEntity
import com.iptvapp.data.local.entities.VodEntity
import com.iptvapp.data.moviechannels.MovieChannels
import com.iptvapp.data.moviechannels.MovieGenres
import com.iptvapp.data.moviechannels.SmartRules
import com.iptvapp.data.profile.KidsGuard
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.data.search.SearchHit
import com.iptvapp.data.search.UniversalSearch
import com.iptvapp.util.CategoryLanguage
import com.iptvapp.util.GameAlerts
import com.iptvapp.util.SportsFinder
import com.iptvapp.util.SportsMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/**
 * Runs a [ConciergeQuery] against what this device already has: the movie and series lists of
 * every provider, the TV guide, Movie Channels and the active profile's favorites and history.
 * Kids profiles, US ONLY, Not Interested and hidden channels apply as everywhere else. Catalogs
 * are read a page at a time; the provider is asked nothing unless the viewer taps "Check more"
 * (bounded by Smart Channels' daily allowance). Nothing leaves the device.
 */
@Singleton
class ConciergeEngine @Inject constructor(
    private val repository: XtreamRepository,
    private val db: IptvDatabase,
    private val prefs: PreferencesManager,
    private val search: UniversalSearch,
    private val movieChannels: Provider<MovieChannels>,
) {
    /** One result. [facts] and [reasons] are shown under the title; [remind] is set for reminder results. */
    data class Card(
        val hit: SearchHit,
        val facts: List<String> = emptyList(),
        val reasons: List<String> = emptyList(),
        val remind: Remind? = null,
        /** Plain-search results read their detail line the way Search shows it. */
        val searchStyle: Boolean = false,
    ) {
        val title: String get() = hit.title
    }

    data class Remind(val serverIndex: Int, val streamId: Int, val channelName: String, val title: String, val startMs: Long, val stopMs: Long)

    /** Asking the provider about more movies (their cast, genres and running times), only when the viewer taps it. */
    data class LookUp(val count: Int, internal val scan: MovieChannels.SmartScan)

    enum class AlertKind { TEAM, SHOW }

    /** A standing alert the viewer may turn on (every game of a team, or every airing of a show). */
    data class AlertOffer(val kind: AlertKind, val name: String, val alreadyOn: Boolean)

    data class Answer(
        val cards: List<Card>,
        /** Plain-words notes: what couldn't be told, what wasn't searched and why. */
        val lines: List<String>,
        val lookUp: LookUp? = null,
        /** [Goal.CREATE_CHANNEL]: the rules the Smart Channel builder opens with (never saved here). */
        val channelRules: SmartRules? = null,
        val alertOffer: AlertOffer? = null,
        /** Why there are no results, when there are none. */
        val empty: String? = null,
    )

    suspend fun answer(q: ConciergeQuery, nowMs: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): Answer =
        withContext(Dispatchers.IO) {
            when (q.goal) {
                Goal.REMIND -> remind(q, nowMs, zone)
                Goal.CREATE_CHANNEL -> channel(q)
                Goal.FIND -> find(q, nowMs, zone)
            }
        }

    /** Looks up [l]'s movies (up to [MAX_LOOKUPS], within the daily allowance). Returns how many were looked up. */
    suspend fun lookUp(l: LookUp): Int = movieChannels.get().learnSmart(l.scan, MAX_LOOKUPS, runtimes = true)

    // ── Find ─────────────────────────────────────────────────────────────────

    private suspend fun find(q: ConciergeQuery, nowMs: Long, zone: ZoneId): Answer {
        // Only words: the ordinary search, everywhere (it finds channels, programmes and Movie Channels too).
        if (!q.hasFilters && !q.words.isNullOrBlank() && q.excludeWords.isEmpty()) return plainSearch(q.words, nowMs)
        val kinds = q.lookIn()
        val cards = ArrayList<Card>()
        val lines = ArrayList<String>()
        var lookUp: LookUp? = null
        val guard = KidsGuard.forActive(db, prefs.kidsSafeMode.first())
        if (ContentType.LIVE in kinds) {
            if (q.needsCatalogFacts) {
                lines += "The TV guide doesn't list genres, years, ratings, running times or cast, so live TV isn't included for this. Remove those filters to see the guide."
            } else {
                val live = live(q, nowMs, zone, guard)
                cards += live.first
                lines += live.second
            }
        }
        if (ContentType.MOVIES in kinds) {
            // "With my favorite actors": who they are first; with none known, no movies rather than every movie.
            val fav = if (q.favoriteActors) favoriteActors(forChannel = false) else null
            if (fav != null) { lines += fav.lines; lookUp = fav.lookUp }
            if (fav == null || fav.names.isNotEmpty()) {
                val m = movies(q, guard, fav?.names.orEmpty())
                cards += m.cards
                lines += m.lines
                lookUp = lookUp ?: m.lookUp
            }
        }
        if (ContentType.SERIES in kinds) {
            if (q.hasPeople || q.hasRuntime) {
                lines += "Cast and running times are only known for movies, so series aren't included."
            } else {
                val s = series(q, guard)
                cards += s.first
                lines += s.second
            }
        }
        if (q.unwatched && ContentType.LIVE in kinds && !q.needsCatalogFacts) lines += "“Not watched yet” is for movies and series; live TV isn't filtered by it."
        val empty = if (cards.isEmpty()) "Nothing matches all of these filters. Remove one above, or start over." else null
        return Answer(cards, lines.distinct(), lookUp, empty = empty)
    }

    private suspend fun plainSearch(words: String, nowMs: Long): Answer {
        val local = try { search.search(words, nowMs) } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emptyList()
        }
        val channels = try { search.movieChannelHits(words, nowMs) } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            UniversalSearch.MovieChannelResults(emptyList(), 0)
        }
        val roost = try { search.onRoost(words) } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            UniversalSearch.RoostResults(emptyList(), true)
        }
        val ranked = UniversalSearch.rank(UniversalSearch.joined(local, roost.hits) + channels.hits, words).take(MAX_PLAIN)
        val lines = ArrayList<String>()
        if (channels.pending > 0) lines += "${channels.pending} Movie Channel schedules weren't ready yet; try again in a moment to search them too."
        if (roost.failed) lines += "Roost didn't answer, so its movies and series may be missing here."
        return Answer(ranked.map { Card(it, reasons = listOf("Title match"), searchStyle = true) }, lines,
            empty = if (ranked.isEmpty()) "Nothing called “$words” was found on any of your providers." else null)
    }

    // ── Movies ───────────────────────────────────────────────────────────────

    private data class MovieResult(val cards: List<Card>, val lines: List<String>, val lookUp: LookUp?, val total: Int)

    private suspend fun movies(q: ConciergeQuery, guard: KidsGuard?, extraActors: List<String>): MovieResult {
        val mc = movieChannels.get()
        val rules = q.movieRules(extraActors)
        val servers = repository.movieChannelExtraServers()
        val keyOfServer = servers.associate { it.index to it.key }
        fun keyOf(serverIndex: Int, id: Int) = if (serverIndex < 0) "v$id" else keyOfServer[serverIndex]?.let { SmartRules.movieKey(it, id) }
        val notInterested = mc.excludedMovies().filter { it.listed }
        val niIds = notInterested.map { it.streamId }.toHashSet()
        val niFilms = notInterested.map { it.filmKey }.filter { it.isNotEmpty() }.toHashSet()
        val watched = if (q.unwatched) db.vodDao().watchedRefs() + db.mergedVodDao().watchedRefs() else emptyList()
        val watchedKeys = watched.mapNotNull { keyOf(it.serverIndex, it.id) }.toHashSet()
        val watchedFilms = watched.map { MovieGenres.sameFilmKey(it.name) }.filter { it.isNotEmpty() }.toHashSet()
        val favorites = db.vodDao().favoriteRefs() + db.mergedVodDao().favoriteRefs()
        val favKeys = favorites.mapNotNull { keyOf(it.serverIndex, it.id) }.toHashSet()
        val primary = prefs.serverNickname.first().ifBlank { "Primary" }
        fun hitOf(m: MovieChannels.SmartMovie, fav: Boolean): SearchHit.Movie = if (m.serverIndex < 0) {
            SearchHit.Movie(VodEntity(m.streamId, m.name, m.icon, null, m.rating?.toString(), m.ext, null, isFavorite = fav), null, primary)
        } else {
            SearchHit.Movie(null, MergedVodEntity(m.serverIndex, m.streamId, m.name, m.icon, m.providerName, null, null,
                m.rating?.toString(), m.ext, null, isFavorite = fav), m.providerName)
        }
        // A copy Not Interested or watched is left out (the film too, when it's marked by film).
        fun excluded(m: MovieChannels.SmartMovie): Boolean {
            val film = MovieGenres.sameFilmKey(m.name)
            return (m.serverIndex < 0 && m.streamId in niIds) || film in niFilms ||
                (q.unwatched && (m.key in watchedKeys || film in watchedFilms))
        }
        // Copies are judged before one per film is kept: a film starred, the right length, not
        // excluded, or allowed for this profile on one provider counts.
        val scan = mc.scanSmart(rules,
            keep = { m -> !excluded(m) && (!q.favoritesOnly || m.key in favKeys) && ConciergeMatch.runtimeFit(q, m.runtimeSec) != Fit.NO &&
                (guard == null || guard.allows(hitOf(m, false))) },
            rank = { m -> (if (ConciergeMatch.runtimeFit(q, m.runtimeSec) == Fit.YES) 0 else 2) + (if (m.key in favKeys) 0 else 1) })

        val kept = ArrayList<MovieChannels.SmartMovie>()
        val noLength = ArrayList<MovieChannels.SmartMovie>()
        var lengthMissing = 0
        for (m in scan.matches) {
            yield()
            if (excluded(m)) continue
            if (q.favoritesOnly && m.key !in favKeys) continue
            when (ConciergeMatch.runtimeFit(q, m.runtimeSec)) {
                Fit.YES -> kept += m
                Fit.NO -> Unit
                Fit.UNKNOWN -> if (m.runtimeSec == null) noLength += m else lengthMissing++
            }
        }
        // Favorites first, then the scan's own order (best rated, newest).
        val ordered = kept.sortedBy { if (it.key in favKeys) 0 else 1 }
        val reason = ConciergeMatch.movieReason(q)
        val cards = ArrayList<Card>()
        for (m in ordered) {
            if (cards.size >= ConciergeMatch.MAX_SHOWN) break
            val fav = m.key in favKeys
            val hit = hitOf(m, fav)
            if (guard != null && !guard.allows(hit)) continue
            cards += Card(hit,
                facts = listOfNotNull(m.year?.toString(), ConciergeMatch.runtimeText(m.runtimeSec), ConciergeMatch.ratingText(m.rating), hit.provider),
                reasons = listOfNotNull(reason, if (fav) "In your favorites" else null))
        }
        val lines = ArrayList<String>()
        if (ordered.size > cards.size) lines += "Showing ${cards.size} of ${ordered.size} matching movies, best rated first."
        if (scan.pending > 0) lines += "${scan.pending} more movies might match once their details are checked."
        if (noLength.isNotEmpty()) lines += "${noLength.size} more match everything else, but their running time hasn't been checked yet."
        if (lengthMissing > 0) lines += "$lengthMissing more don't list a running time, so they're left out."
        if (scan.missing > 0) lines += "${scan.missing} can't be told: their provider doesn't list enough about them."
        if (q.unwatched && watched.isEmpty()) lines += "Nothing has been watched in this profile yet, so every match counts as not watched."
        val toLookUp = (scan.toLookUp + noLength.sortedByDescending { it.rating ?: 5.0 }).distinctBy { it.key }.take(MAX_TO_LOOK_UP)
        val lookUp = if (toLookUp.isEmpty() || mc.smartLookupsLeft() <= 0) null
            else LookUp(minOf(MAX_LOOKUPS, toLookUp.size), scan.copy(toLookUp = toLookUp))
        if (toLookUp.isNotEmpty() && lookUp == null) lines += "Today's checks with your provider are used up; more movies can be checked tomorrow."
        return MovieResult(cards, lines, lookUp, ordered.size)
    }

    // ── Series ───────────────────────────────────────────────────────────────

    private suspend fun series(q: ConciergeQuery, guard: KidsGuard?): Pair<List<Card>, List<String>> {
        val year = java.time.LocalDate.now().year
        val englishOnly = prefs.englishOnlyMovies.first()
        val categories = repository.getSeriesCategories().first()
        val catNames = categories.associate { it.categoryId to it.categoryName }
        val english = if (englishOnly) categories.filter { CategoryLanguage.isEnglish(it.categoryName) }.map { it.categoryId }.toSet().ifEmpty { null } else null
        val primary = prefs.serverNickname.first().ifBlank { "Primary" }
        data class Found(val card: SearchHit.Series, val rating: Double?, val fav: Boolean)
        val found = ArrayList<Found>()
        var total = 0
        var unknown = 0
        var unwatchedUnknown = 0
        fun keep(f: Found) {
            total++
            found += f
            // Bounded: only the best are ever drawn, so the rest needn't be held.
            if (found.size > KEEP_WHILE_SCANNING) {
                val best = found.sortedWith(compareBy<Found>({ if (it.fav) 0 else 1 }, { -(it.rating ?: -1.0) })).take(ConciergeMatch.MAX_SHOWN)
                found.clear(); found += best
            }
        }
        var after = 0
        while (true) {
            yield()
            val page = db.seriesDao().page(after, PAGE)
            if (page.isEmpty()) break
            for (s in page) {
                if (english != null && s.categoryId !in english) continue
                val facts = ConciergeMatch.SeriesFacts(s.name, s.genre, catNames[s.categoryId], s.rating, s.isFavorite, s.watchedMs > 0 || s.lastWatchedAt > 0)
                when (ConciergeMatch.seriesFit(q, facts, year)) {
                    Fit.YES -> {
                        val hit = SearchHit.Series(s, null, primary)
                        if (guard == null || guard.allows(hit)) keep(Found(hit, com.iptvapp.data.moviechannels.MovieFacts.rating10(s.rating), s.isFavorite))
                    }
                    Fit.UNKNOWN -> unknown++
                    Fit.NO -> Unit
                }
            }
            after = page.last().seriesId
            if (page.size < PAGE) break
        }
        var offset = 0
        while (true) {
            yield()
            val page = db.mergedSeriesDao().page(offset, PAGE)
            if (page.isEmpty()) break
            for (s in page) {
                if (englishOnly && !CategoryLanguage.isEnglish(s.categoryName)) continue
                val facts = ConciergeMatch.SeriesFacts(s.name, s.genre, s.categoryName, s.rating, s.isFavorite, watched = null)
                when (ConciergeMatch.seriesFit(q, facts, year)) {
                    Fit.YES -> {
                        val hit = SearchHit.Series(null, s, s.serverNickname)
                        if (guard == null || guard.allows(hit)) keep(Found(hit, com.iptvapp.data.moviechannels.MovieFacts.rating10(s.rating), s.isFavorite))
                    }
                    Fit.UNKNOWN -> if (q.unwatched && ConciergeMatch.seriesFit(q.copy(unwatched = false), facts, year) == Fit.YES) unwatchedUnknown++ else unknown++
                    Fit.NO -> Unit
                }
            }
            offset += page.size
            if (page.size < PAGE) break
        }
        val best = found.sortedWith(compareBy<Found>({ if (it.fav) 0 else 1 }, { -(it.rating ?: -1.0) })).take(ConciergeMatch.MAX_SHOWN)
        val reason = ConciergeMatch.movieReason(q)
        val cards = best.map { f ->
            Card(f.card, facts = listOfNotNull("Series", f.rating?.let { ConciergeMatch.ratingText(it) }, f.card.provider),
                reasons = listOfNotNull(reason, if (f.fav) "In your favorites" else null))
        }
        val lines = ArrayList<String>()
        if (total > cards.size) lines += "Showing ${cards.size} of $total matching series, best rated first."
        if (unknown > 0) lines += "$unknown series can't be told: their provider doesn't list the genre, year or rating asked for."
        if (unwatchedUnknown > 0) lines += "$unwatchedUnknown series from your other providers are left out: MKTV doesn't record watching for them."
        return cards to lines
    }

    // ── Live TV (the guide) ──────────────────────────────────────────────────

    private suspend fun live(q: ConciergeQuery, nowMs: Long, zone: ZoneId, guard: KidsGuard?): Pair<List<Card>, List<String>> {
        val window = (if (q.time == TimeWindow.ANY) TimeWindow.NOW else q.time).range(nowMs, zone)
        val lines = ArrayList<String>()
        if (db.epgDao().getEpgCount() == 0) {
            return emptyList<Card>() to listOf("The TV guide hasn't downloaded, so nothing on TV can be shown yet. Fix My MKTV can download it again.")
        }
        val guideEnd = guideEnd()
        if (guideEnd in 1 until window.last) {
            lines += "Your TV guide only runs until ${java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(guideEnd))}, so later programmes can't be shown."
        }
        val favMain = db.channelDao().getFavoriteChannels().first()
        val favMerged = db.mergedChannelDao().getAllFavorites().first()
        val favIds = favMain.map { -1 to it.streamId }.toHashSet() + favMerged.map { it.serverIndex to it.streamId }
        val rows = ArrayList<Pair<EpgEntity, String?>>()  // programme, why it was picked
        // The games themselves (every feed carrying one), by channel and title: other programmes on those channels aren't games.
        val games = HashMap<String, String>()
        fun gameKey(serverIndex: Int, streamId: Int, title: String) = "$serverIndex:$streamId:${title.trim().lowercase()}"
        if (q.sports || (!q.favoritesOnly && q.words == null)) {
            val preferred = SportsFinder.decodePreferred(prefs.sportsPreferredNetworks.first())
            // The finder looks ahead from the clock, so the hours are counted from it too.
            val hours = (((window.last - System.currentTimeMillis()) / 3_600_000L) + 1).toInt().coerceIn(1, GameAlerts.AHEAD_HOURS)
            SportsFinder.find(db, hours, preferred, profileId = prefs.activeProfileId.first())
                .filter { it.stopMs > window.first && it.startMs <= window.last }
                .filter { g -> q.words == null || SportsMode.titleHasTeam(g.title, q.words) || ConciergeMatch.titleFits(q, g.title) }
                .forEach { g -> g.feeds.forEach { feed -> games[gameKey(feed.serverIndex, feed.streamId, g.title)] = g.league } }
        }
        when {
            q.words != null -> {
                guideTitles(q.words, window.first, window.last) { ConciergeMatch.titleFits(q, it) }
                    .forEach { rows += it to "“${q.words}” in the title" }
            }
            else -> {
                if (!q.sports) {
                    favMain.map { it.streamId }.chunked(500).forEach { ids ->
                        db.epgDao().getProgramsBetween(ids, -1, window.first, window.last).forEach { rows += it to "On a favorite channel" }
                    }
                    favMerged.groupBy { it.serverIndex }.forEach { (idx, list) ->
                        list.map { it.streamId }.chunked(500).forEach { ids ->
                            db.epgDao().getProgramsBetween(ids, idx, window.first, window.last).forEach { rows += it to "On a favorite channel" }
                        }
                    }
                    if (favMain.isEmpty() && favMerged.isEmpty()) {
                        lines += if (q.favoritesOnly) "You haven't starred any channels yet. Star a channel to make it a favorite."
                            else "Star your favorite channels and I'll pick from them too. For now, here are the games."
                    }
                }
                if (!q.favoritesOnly || q.sports) {
                    games.keys.map { it.split(':') }.groupBy { it[0].toInt() }.forEach { (idx, keys) ->
                        keys.map { it[1].toInt() }.distinct().chunked(500).forEach { ids ->
                            db.epgDao().getProgramsBetween(ids, idx, window.first, window.last)
                                .filter { e -> games.containsKey(gameKey(idx, e.streamId, e.title)) }
                                .forEach { rows += it to "Live game" }
                        }
                    }
                }
            }
        }
        // Channels for every programme, looked up once; hidden ones drop out.
        val mainIds = rows.filter { it.first.serverIndex == -1 }.map { it.first.streamId }.distinct()
        val mains = mainIds.chunked(900).flatMap { db.channelDao().getChannelsByIds(it) }.associateBy { it.streamId }
        val merged = HashMap<Pair<Int, Int>, MergedChannelEntity>()
        rows.filter { it.first.serverIndex != -1 }.groupBy { it.first.serverIndex }.forEach { (idx, list) ->
            list.map { it.first.streamId }.distinct().chunked(900).forEach { ids ->
                db.mergedChannelDao().getByServerAndIds(idx, ids).forEach { merged[idx to it.streamId] = it }
            }
        }
        val primary = prefs.serverNickname.first().ifBlank { "Primary" }
        val seen = HashSet<String>()
        val cards = ArrayList<Pair<Card, Long>>()
        for ((e, why) in rows.sortedBy { ms(it.first.startTimestamp) }) {
            val ch: ChannelEntity? = if (e.serverIndex == -1) mains[e.streamId] else null
            val mc: MergedChannelEntity? = if (e.serverIndex != -1) merged[e.serverIndex to e.streamId] else null
            if (ch == null && mc == null) continue
            if (ch?.isHidden == true || mc?.isHidden == true) continue
            // Title words and "not …" hold for every route (favorites and games too).
            if (!ConciergeMatch.titleFits(q, e.title)) continue
            val start = ms(e.startTimestamp)
            val stop = ms(e.stopTimestamp)
            val league = games[gameKey(e.serverIndex, e.streamId, e.title)]
            if (q.sports && league == null) continue
            // "Favorites only" holds for every route, title searches included.
            if (q.favoritesOnly && (e.serverIndex to e.streamId) !in favIds) continue
            if (!seen.add("${e.serverIndex}:${e.streamId}:$start:${e.title.trim().lowercase()}")) continue
            val kind = if (start <= nowMs && stop > nowMs) SearchHit.Kind.ON_NOW else SearchHit.Kind.UPCOMING
            if (stop <= nowMs) continue
            val hit = SearchHit.Program(ch, mc, e.title, start, stop, kind, mc?.serverNickname ?: primary)
            if (guard != null && !guard.allows(hit)) continue
            val reasons = ArrayList<String>()
            why?.let { reasons += it }
            val key = e.serverIndex to e.streamId
            if (key in favIds && why != "On a favorite channel") reasons += "On a favorite channel"
            reasons.remove("Live game")
            league?.let { reasons += "Game · $it" }
            if (e.isNewEpisode == true) reasons += "New episode"
            val sort = (if (kind == SearchHit.Kind.ON_NOW) 0L else start) + (if (key in favIds) 0L else 1L)
            cards += Card(hit, facts = listOf(hit.channelName), reasons = reasons) to sort
        }
        val shown = cards.sortedBy { it.second }.map { it.first }
        if (shown.size > MAX_LIVE) lines += "Showing the first $MAX_LIVE of ${shown.size} programmes."
        if (shown.isEmpty() && q.words != null) lines += "Nothing with “${q.words}” in its title is in the guide for ${q.time.label.lowercase().ifEmpty { "now" }}."
        return shown.take(MAX_LIVE) to lines
    }

    // ── Reminders ────────────────────────────────────────────────────────────

    private suspend fun remind(q: ConciergeQuery, nowMs: Long, zone: ZoneId): Answer {
        val target = q.remindAbout?.trim().orEmpty()
        if (target.isEmpty()) return Answer(emptyList(), emptyList(), empty = "Say a team or a show to be reminded about.")
        val guard = KidsGuard.forActive(db, prefs.kidsSafeMode.first())
        val preferred = SportsFinder.decodePreferred(prefs.sportsPreferredNetworks.first())
        // "…tonight" / "…tomorrow" holds: only airings in that window. Otherwise the next week.
        val window = if (q.time == TimeWindow.ANY) nowMs..(nowMs + REMIND_DAYS * 86_400_000L) else q.time.range(nowMs, zone)
        val teamGames = SportsFinder.find(db, GameAlerts.AHEAD_HOURS, preferred, profileId = prefs.activeProfileId.first()).filter { SportsMode.titleHasTeam(it.title, target) }
        val games = teamGames.filter { it.stopMs > window.first && it.startMs <= window.last }
        val primary = prefs.serverNickname.first().ifBlank { "Primary" }
        val cards = ArrayList<Card>()
        val taken = HashSet<String>()
        suspend fun channelOf(serverIndex: Int, streamId: Int): Pair<ChannelEntity?, MergedChannelEntity?>? =
            if (serverIndex == -1) db.channelDao().getChannelsByIds(listOf(streamId)).firstOrNull()?.takeUnless { it.isHidden }?.let { it to null }
            else db.mergedChannelDao().getByServerAndIds(serverIndex, listOf(streamId)).firstOrNull()?.takeUnless { it.isHidden }?.let { null to it }
        for (g in games.sortedBy { it.startMs }) {
            if (cards.size >= MAX_REMIND) break
            val kind = if (g.isLive(nowMs)) SearchHit.Kind.ON_NOW else SearchHit.Kind.UPCOMING
            // The best feed this viewer can watch: a hidden or blocked one gives way to the next.
            for (feed in g.feeds) {
                val (ch, mc) = channelOf(feed.serverIndex, feed.streamId) ?: continue
                val stop = feed.stopMs.takeIf { it > 0 } ?: g.stopMs
                val hit = SearchHit.Program(ch, mc, g.title, g.startMs, stop, kind, mc?.serverNickname ?: primary)
                if (guard != null && !guard.allows(hit)) continue
                taken += "${g.title.lowercase()}@${g.startMs}"
                cards += Card(hit, facts = listOf(hit.channelName), reasons = listOf("Game · ${g.league}"),
                    remind = Remind(feed.serverIndex, feed.streamId, hit.channelName, g.title, g.startMs, stop))
                break
            }
        }
        if (teamGames.isEmpty()) {
            val asked = ConciergeQuery(words = target)
            val rows = guideTitles(target, window.first, window.last) { ConciergeMatch.titleFits(asked, it) }
            // The next airing of each title on each channel.
            val next = rows.filter { ms(it.stopTimestamp) > nowMs }.groupBy { "${it.serverIndex}:${it.streamId}:${it.title.trim().lowercase()}" }
                .values.map { list -> list.minBy { ms(it.startTimestamp) } }.sortedBy { ms(it.startTimestamp) }
            for (e in next) {
                if (cards.size >= MAX_REMIND) break
                val start = ms(e.startTimestamp)
                // One card per airing; a copy on a hidden or blocked channel doesn't take the place.
                val airing = "${e.title.lowercase()}@$start"
                if (airing in taken) continue
                val (ch, mc) = channelOf(e.serverIndex, e.streamId) ?: continue
                val kind = if (start <= nowMs) SearchHit.Kind.ON_NOW else SearchHit.Kind.UPCOMING
                val hit = SearchHit.Program(ch, mc, e.title, start, ms(e.stopTimestamp), kind, mc?.serverNickname ?: primary)
                if (guard != null && !guard.allows(hit)) continue
                taken += airing
                cards += Card(hit, facts = listOf(hit.channelName), reasons = listOfNotNull(if (e.isNewEpisode == true) "New episode" else null),
                    remind = Remind(e.serverIndex, e.streamId, hit.channelName, e.title, start, ms(e.stopTimestamp)))
            }
        }
        val team = teamGames.isNotEmpty() || q.remindTeam
        val alreadyOn = if (team) {
            prefs.gameAlerts.first() && SportsMode.parseTeams(prefs.favoriteTeams.first()).any { it.equals(target, ignoreCase = true) }
        } else {
            prefs.getShowAlertKeywords().any { it.equals(target, ignoreCase = true) }
        }
        val lines = ArrayList<String>()
        val guideEnd = guideEnd()
        val until = if (guideEnd > 0) java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(guideEnd)) else null
        val empty = when {
            cards.isNotEmpty() -> null
            db.epgDao().getEpgCount() == 0 -> "The TV guide hasn't downloaded, so I can't see when “$target” is on. Fix My MKTV can download it again."
            q.time != TimeWindow.ANY -> "“$target” isn't on ${when (q.time) { TimeWindow.NOW -> "right now"; TimeWindow.TODAY -> "for the rest of today"; else -> q.time.label.lowercase() }} in your TV guide." + if (team) " The alert below still covers every game." else ""
            until != null -> "“$target” isn't in your TV guide between now and $until."
            else -> "“$target” isn't in your TV guide."
        }
        if (cards.isNotEmpty()) lines += "Pick one to be reminded when it starts. Nothing is set until you say so."
        return Answer(cards, lines, alertOffer = AlertOffer(if (team) AlertKind.TEAM else AlertKind.SHOW, target, alreadyOn), empty = empty)
    }

    // ── Smart Channel ────────────────────────────────────────────────────────

    /** "My favorite actors": who they are, what was said about it, and an offer to check more favorites' casts. */
    private data class FavoriteActors(val names: List<String>, val lines: List<String>, val lookUp: LookUp?)

    private suspend fun favoriteActors(forChannel: Boolean): FavoriteActors {
        val lines = ArrayList<String>()
        var extra = emptyList<String>()
        var lookUp: LookUp? = null
        run {
            val servers = repository.movieChannelExtraServers().associate { it.index to it.key }
            val favorites = db.vodDao().favoriteRefs() + db.mergedVodDao().favoriteRefs()
            val keyed = favorites.mapNotNull { r ->
                val k = if (r.serverIndex < 0) "v${r.id}" else servers[r.serverIndex]?.let { SmartRules.movieKey(it, r.id) }
                k?.let { it to r }
            }
            val casts = movieChannels.get().castOf(keyed.map { it.first })
            extra = ConciergeMatch.favoriteActors(casts.values)
            when {
                favorites.isEmpty() -> lines += "You haven't added any movies to your favorites yet, so I can't tell who your favorite actors are. Pick actors in the builder instead."
                extra.isEmpty() -> lines += "The cast of your favorite movies hasn't been checked yet."
                else -> lines += "Your favorite actors, from the ${casts.size} favorite movies whose cast is known: ${SmartRules.joinWords(extra, "and")}." +
                    if (forChannel) " Change them in the builder if they're not right." else ""
            }
            val unknown = keyed.filter { it.first !in casts }
            if (unknown.isNotEmpty() && movieChannels.get().smartLookupsLeft() > 0) {
                val todo = unknown.take(MAX_TO_LOOK_UP).map { (k, r) ->
                    MovieChannels.SmartMovie(k, r.serverIndex, if (r.serverIndex < 0) "" else servers[r.serverIndex].orEmpty(), "", r.id, r.name, null, "",
                        null, null, 0L, false, SmartRules.Verdict.PENDING)
                }
                lookUp = LookUp(minOf(MAX_LOOKUPS, todo.size), MovieChannels.SmartScan(emptyList(), emptyList(), todo.size, 0, todo, true))
                lines += "${unknown.size} favorite movies' cast isn't known yet."
            }
        }
        return FavoriteActors(extra, lines, lookUp)
    }

    private suspend fun channel(q: ConciergeQuery): Answer {
        val lines = ArrayList<String>()
        var extra = emptyList<String>()
        var lookUp: LookUp? = null
        if (q.favoriteActors) {
            val fav = favoriteActors(forChannel = true)
            extra = fav.names
            lines += fav.lines
            lookUp = fav.lookUp
            // Never a channel of everything else instead: no favorite actors known, no rules yet.
            if (extra.isEmpty()) return Answer(emptyList(), lines, lookUp, channelRules = null,
                empty = "I need your favorite movies' cast first" + (if (lookUp != null) ": tap Check to look it up." else "."))
        }
        // Smart Channels can't keep these, so the preview leaves them out too and says so:
        // what's shown is exactly what the channel would play.
        val cantKeep = channelCantKeep(q)
        val rules = q.movieRules(extra)
        if (rules.isEmpty) {
            return Answer(emptyList(), lines, lookUp, channelRules = null,
                empty = (if (cantKeep.isEmpty()) "" else "A channel can't choose by ${SmartRules.joinWords(cantKeep, "or")}. ") +
                    "Tell me what the channel should play: an actor, a director, a genre, years or a rating. For example “a channel of 80s action movies”.")
        }
        if (cantKeep.isNotEmpty()) lines += "A channel can't choose by ${SmartRules.joinWords(cantKeep, "or")}, so it would play movies of any kind there; this preview shows the same."
        // A look at what it would play, from what's known now (the builder checks more).
        val guard = KidsGuard.forActive(db, prefs.kidsSafeMode.first())
        val sample = movies(q.copy(goal = Goal.FIND, favoriteActors = false, actors = rules.actors, allActors = rules.allActors,
            maxMinutes = null, minMinutes = null, unwatched = false, favoritesOnly = false), guard, emptyList())
        lines += "It would play: " + rules.describe() + " Nothing is saved until you press Create in the builder."
        if (sample.total == 0) lines += "No movie matches yet from what's known; the builder checks more as you look."
        return Answer(sample.cards.take(SAMPLE), lines + sample.lines.filter { !it.startsWith("Showing") }, lookUp ?: sample.lookUp, channelRules = rules)
    }

    /** What a request asks that a Smart Channel's rules can't hold. */
    private fun channelCantKeep(q: ConciergeQuery): List<String> = listOfNotNull(
        "running time".takeIf { q.maxMinutes != null || q.minMinutes != null },
        "what you've watched".takeIf { q.unwatched },
        "your favorites".takeIf { q.favoritesOnly },
    )

    private fun ms(t: Long) = if (t < 100_000_000_000L) t * 1000L else t

    /** Where the furthest guide ends, over the main provider and every other one searched (0 = none). */
    private suspend fun guideEnd(): Long {
        val servers = listOf(-1) + db.mergedChannelDao().getServerSummaries().first().map { it.serverIndex }
        return servers.distinct().mapNotNull { db.epgDao().getNewestEpgStopTimestamp(it)?.let(::ms) }.maxOrNull() ?: 0L
    }

    /**
     * Guide programmes in [fromMs]..[toMs] that may have every word of [words] in the title: found
     * by its longest word (so "Yankees Red Sox" finds "Red Sox vs Yankees"); the caller checks all of them.
     */
    private suspend fun guideTitles(words: String, fromMs: Long, toMs: Long, fits: (String) -> Boolean): List<EpgEntity> {
        // Split as typed (not normalized), so the word is spelled as the guide spells it: "O'Brien" looks for "Brien".
        val key = words.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.maxByOrNull { it.length } ?: return emptyList()
        // Every candidate is checked, a page at a time, so a match late in a big guide isn't cut off;
        // only airings that fit every word are kept (bounded, far more than any answer shows).
        val kept = ArrayList<EpgEntity>()
        var offset = 0
        while (kept.size < MAX_GUIDE_MATCHES) {
            yield()
            val page = db.epgDao().titlesWithWord(key, fromMs, toMs, GUIDE_PAGE, offset)
            page.filterTo(kept) { fits(it.title) }
            if (page.size < GUIDE_PAGE) break
            offset += GUIDE_PAGE
        }
        return kept
    }

    companion object {
        /** Movies looked up per "Check more" tap (Smart Channels' daily allowance still caps it). */
        const val MAX_LOOKUPS = 40
        const val MAX_TO_LOOK_UP = 200
        const val MAX_PLAIN = 60
        const val MAX_LIVE = 60
        const val MAX_REMIND = 20
        const val REMIND_DAYS = 7L
        const val SAMPLE = 12
        private const val PAGE = 500
        private const val GUIDE_PAGE = 2000
        private const val MAX_GUIDE_MATCHES = 5000
        private const val KEEP_WHILE_SCANNING = 400
    }
}
