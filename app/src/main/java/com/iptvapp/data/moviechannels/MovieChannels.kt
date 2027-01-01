package com.iptvapp.data.moviechannels

import android.content.Context
import com.iptvapp.data.local.entities.VodEntity
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.util.CategoryLanguage
import com.iptvapp.util.Resource
import dagger.hilt.android.qualifiers.ApplicationContext
import com.iptvapp.data.repository.keptCatalogMessage
import com.iptvapp.data.repository.wasSuperseded
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Movie Channels: the main provider's movie and series categories as always-on channels. Each
 * channel plays its category's titles back to back on a schedule worked out from the clock
 * ([MovieChannelSchedule]), and tuning in joins the title already playing part-way through, like
 * live TV.
 *
 * Running times come from the provider (one movie-info call per movie, once: they're kept in a
 * small file per provider login). A series channel runs marathons: up to [MARATHON_EPISODES]
 * episodes of one series in order, then the next series.
 */
@Singleton
class MovieChannels @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: XtreamRepository,
) {

    /**
     * [CUSTOM]: one of My Channels, made by the user ([Channel.custom] says what it plays).
     * [DECADE]: an optional decade channel ("80s Movies"), switched on in Movie Channel Preferences.
     */
    enum class Kind { GENRE, MOVIES, SERIES, CUSTOM, DECADE }

    /**
     * One channel. A category channel plays [categoryId]; a genre channel ([Kind.GENRE],
     * [categoryId] = the genre's id) plays every category in [categoryIds] and, for Christmas,
     * the holiday films found by title in [titleSearchIds].
     */
    data class Channel(
        val key: String,
        val number: Int,
        val name: String,
        val kind: Kind,
        val categoryId: String,
        val categoryIds: List<String> = listOf(categoryId),
        val titleSearchIds: List<String> = emptyList(),
        /** Christmas Classics: only that group's films ([MovieGenres.CLASSIC_GROUPS]) from the title search; -1 otherwise. */
        val classicGroup: Int = -1,
        /**
         * Sister channels sharing one line-up order ([shuffleKey]): this one starts [rotation] /
         * [rotations] of the way through it, so each sister is on a different film.
         */
        val shuffleKey: String = key,
        val rotation: Int = 0,
        val rotations: Int = 1,
        /** My Channels: the definition this channel was listed with (its revision included). */
        val custom: CustomChannel? = null,
        /**
         * Start over: how far this channel's whole schedule runs behind the clock (0 = on schedule).
         * Restarting a title pushes everything after it back by the same amount.
         */
        val delayMs: Long = 0L,
        /** A decade channel's decade (1980 for "80s Movies"); 0 otherwise. */
        val decade: Int = 0,
        /** Where its titles are: -1 the main provider; otherwise Roost as an extra provider, and [serverKey] a hash of its login. */
        val serverIndex: Int = -1,
        val serverKey: String = "",
    )

    /** One thing a channel plays: a movie, or one episode of a series. */
    data class Title(
        val id: String,
        val name: String,
        val poster: String?,
        val ext: String,
        val runtimeSec: Int?,
        val vodStreamId: Int = -1,
        val episodeId: String? = null,
        val seriesName: String? = null,
        /** -1: the main provider. 0..n: the extra provider it plays from (My Channels), and [serverKey] a hash of its login. */
        val serverIndex: Int = -1,
        val serverKey: String = "",
    )

    data class Airing(
        val channel: Channel,
        val now: MovieChannelSchedule.Slot<Title>,
        val next: MovieChannelSchedule.Slot<Title>?,
    )

    /**
     * What tuning [channel] in plays: [url] from [offsetMs] into it. [shift]: a schedule change
     * (Start from beginning, Play now) the player saves once the title really starts.
     */
    data class Tune(
        val channel: Channel,
        val title: Title,
        val url: String,
        val offsetMs: Long,
        val slotStartMs: Long,
        val slotEndMs: Long,
        val shift: Shift? = null,
    )

    /**
     * A channel's schedule moved so a title starts now: [delayMs] is how far the channel's clock
     * runs behind (+) or ahead (-) of its own schedule. [seq] orders changes: an older one never
     * replaces a newer one. [scope] is the login and profile it was made for.
     */
    data class Shift(val channelKey: String, val delayMs: Long, val seq: Long, val scope: String)

    private val zone: ZoneId get() = ZoneId.systemDefault()
    private val lineups = object : LinkedHashMap<String, List<MovieChannelSchedule.Slot<Title>>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<MovieChannelSchedule.Slot<Title>>>?) = size > MAX_LINEUPS
    }
    private val lineupLock = Mutex()
    /** Line-ups last built with something missing (a series the provider didn't answer for). */
    private val incompleteLineups = java.util.Collections.synchronizedSet(HashSet<String>())
    private val buildLocks = HashMap<String, Mutex>()
    private val network = Semaphore(MAX_REQUESTS)
    private val runtimes = HashMap<String, Int>()
    private var runtimesProvider: String? = null
    private val runtimesLock = Mutex()
    private val episodesBySeries = HashMap<String, List<Title>>()
    private var holidayCheck: Pair<String, HolidayFinds>? = null
    private var holidayCheckedAt = 0L

    private val settings get() = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val customStore by lazy { CustomChannelStore(context.getSharedPreferences(CustomChannelStore.PREFS, Context.MODE_PRIVATE)) }
    private val smartStore by lazy { SmartPrefsStore(context.getSharedPreferences(SmartPrefsStore.PREFS, Context.MODE_PRIVATE)) }
    /** Release years from the provider's movie info: id → (year, the schedule day it was learned). */
    private val years = HashMap<String, LongArray>()
    /** Channels whose movies the preferences filtered out entirely (the list says so). */
    private val emptied = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private var popularCache: Pair<String, Set<String>>? = null
    private val decadePools = HashMap<String, List<VodEntity>>()

    /** The clock schedule days are counted from (tests set it). */
    internal var clock: () -> Long = System::currentTimeMillis

    private fun today(): Long = MovieChannelSchedule.dayNumber(MovieChannelSchedule.dayStartMs(clock(), zone), zone)

    // ---- Refresh: download the provider's movies and series again ----

    /** Outlives the screen, so turning the phone mid-refresh doesn't cancel the download. */
    private val refreshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _refreshing = MutableStateFlow(false)
    /** Whether a refresh is downloading. */
    val refreshing: StateFlow<Boolean> = _refreshing
    private val _refreshed = MutableSharedFlow<String>(extraBufferCapacity = 1)
    private val _generation = MutableStateFlow(0)
    /** Goes up each time a refresh finishes: a screen that showed an older one lists again. */
    val generation: StateFlow<Int> = _generation
    /** What each finished refresh found, to tell the user. */
    val refreshed: SharedFlow<String> = _refreshed

    /**
     * Downloads the main provider's movie and series lists again, then forgets the channels and
     * line-ups worked out from the old ones. Does nothing while a refresh is already running.
     */
    fun refresh() {
        if (!_refreshing.compareAndSet(false, true)) return
        refreshScope.launch {
            val said = try {
                // A failed category list still lets the titles download, as the Movies screen does.
                val movies = repository.fetchVodCategories().takeIf { it.wasSuperseded() } ?: repository.fetchVodStreams()
                // Series channels come from the series categories, so those download too.
                val series = repository.fetchSeriesCategories().takeIf { it.wasSuperseded() } ?: repository.fetchSeries()
                val main = refreshMessage(describe(movies, "movies"), describe(series, "series"))
                // The extra providers' movies and series, which My Channels can play from.
                val extras = try { repository.refreshExtraCatalogs(force = true) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { null }
                loadRoost(force = true)
                listOfNotNull(main, extras?.let { extrasMessage(it) }?.takeIf { it.isNotBlank() }).joinToString("\n")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                "Couldn't refresh. Check your connection and try again."
            } finally {
                // Part of the catalog may have changed even when something failed.
                forgetCatalog()
                _generation.value++
                _refreshing.value = false
            }
            refreshSmartSoon(force = true)
            _refreshed.tryEmit(said)
        }
    }

    private val _extrasDownloading = MutableStateFlow(false)
    /** Whether the extra providers' movies and series are downloading on their own. */
    val extrasDownloading: StateFlow<Boolean> = _extrasDownloading
    @Volatile private var extrasJob: kotlinx.coroutines.Job? = null

    /**
     * Downloads the extra providers' movies and series in the background when none are stored
     * or they're a day old (see [XtreamRepository.refreshExtraCatalogs]); otherwise does nothing.
     */
    fun refreshExtrasIfNeeded(delayMs: Long = 0) {
        refreshExtras(delayMs)
        // One still waiting to begin gives way to the screen that needs it now.
        if (roostJob?.isActive == true && (delayMs > 0 || _roostProgress.value != null)) return
        roostJob?.cancel()
        roostJob = refreshScope.launch {
            extrasJob?.join()
            // From Home only what is already in use is kept up to date; Movie Channels' own screens load it the first time.
            if (delayMs > 0 && repository.movieChannelRoost()?.let { roostReady(it.key) } != true) return@launch
            if (loadRoost(force = false)) refreshSmartSoon(force = true)
        }
    }

    // ---- Roost: its movies and series load one group at a time, so the ones the channels need are loaded here ----

    private val _roostProgress = MutableStateFlow<Pair<Int, Int>?>(null)
    /** Groups looked at so far, of how many, while Roost's library loads; null when it isn't loading. */
    val roostProgress: StateFlow<Pair<Int, Int>?> = _roostProgress
    @Volatile private var roostJob: kotlinx.coroutines.Job? = null

    /** Whether the library of this Roost has been loaded once, so its channels are complete. */
    private fun roostReady(key: String) = settings.getBoolean("roost-ready/$key", false)

    /** True when something new was loaded. */
    private suspend fun loadRoost(force: Boolean): Boolean {
        val roost = repository.movieChannelRoost() ?: return false
        if (!roost.byGroup || !roost.on) return false
        var listedAt = System.currentTimeMillis()
        var shown = false
        try {
            val result = repository.loadRoostLibrary(usOnly, force) { done, of ->
                _roostProgress.value = done to of
                // The main provider's channels appear as their groups come in.
                if (roost.index < 0 && !roostReady(roost.key) && System.currentTimeMillis() - listedAt >= LIST_AGAIN_MS) {
                    listedAt = System.currentTimeMillis()
                    forgetCatalog()
                    _generation.value++
                }
            } ?: return false
            val first = result.finished && !roostReady(roost.key)
            if (first) settings.edit().putBoolean("roost-ready/${roost.key}", true).apply()
            shown = result.loaded > 0 || first
            return shown
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        } finally {
            _roostProgress.value = null
            if (shown) { forgetCatalog(); _generation.value++ }
        }
    }

    /**
     * The Roost the built-in channels play from when it is an extra provider: switched on, and its library here.
     * Null: they play from the main provider (which may itself be Roost).
     */
    private suspend fun roostSource(): XtreamRepository.MovieChannelRoost? =
        repository.movieChannelRoost()?.takeIf { it.index >= 0 && it.on && (!it.byGroup || roostReady(it.key)) }

    private fun refreshExtras(delayMs: Long) {
        if (extrasJob?.isActive == true) return
        extrasJob = refreshScope.launch {
            if (delayMs > 0) kotlinx.coroutines.delay(delayMs)
            val result = try {
                repository.refreshExtraCatalogs(force = false) { _extrasDownloading.value = true }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } finally {
                _extrasDownloading.value = false
            }
            if (result?.ran == true) {
                if (result.stored) {
                    forgetCatalog()
                    _generation.value++
                    refreshSmartSoon(force = true)
                }
                _refreshed.tryEmit(extrasMessage(result))
            }
        }
    }

    private fun describe(result: Resource<*>, kind: String): String = when {
        result is Resource.Success -> "%,d $kind".format((result.data as? List<*>)?.size ?: 0)
        result.wasSuperseded() -> "$kind replaced by a newer refresh"
        else -> result.keptCatalogMessage() ?: "$kind didn't download"
    }

    /**
     * Goes up when a refresh drops the cached line-ups, holiday films and episode lists: anything
     * worked out under an older count isn't kept (it may hold films the refresh removed).
     */
    @Volatile private var catalogGen = 0

    /** Drops what was worked out from the old catalog: line-ups, holiday films, episode lists. */
    private suspend fun forgetCatalog() {
        // Counted first: work begun on the old catalog and finishing after this keeps nothing.
        lineupLock.withLock {
            catalogGen++
            lineups.clear()
        }
        synchronized(this) { holidayCheck = null }
        synchronized(episodesBySeries) { episodesBySeries.clear() }
    }

    /** "US only": just the categories the provider tags US or EN (on unless switched off). */
    var usOnly: Boolean
        get() = settings.getBoolean(KEY_US_ONLY, true)
        set(value) { settings.edit().putBoolean(KEY_US_ONLY, value).apply() }

    /**
     * The channels, numbered from 1: genre channels first, then movie categories, then series
     * categories, and last the Christmas channels (in the holiday season), so the others keep their
     * numbers when those come and go. With [usOnly] on, only categories tagged US or EN.
     */
    suspend fun channels(nowMs: Long = System.currentTimeMillis()): List<Channel> = withContext(Dispatchers.IO) {
        val usOnly = usOnly
        fun allowed(name: String) = !usOnly || CategoryLanguage.isEnglish(name)
        var roost = roostSource()
        var movies = roost?.let { repository.movieChannelGroups(it.index, "vod") }.orEmpty().filter { allowed(it.categoryName) }
        var series = roost?.let { repository.movieChannelGroups(it.index, "series") }.orEmpty().filter { allowed(it.categoryName) }
        if (movies.isEmpty() && series.isEmpty()) {
            roost = null
            val (vodFilled, seriesFilled) = repository.movieChannelFilledCategories()
            movies = repository.getVodCategories().first().filter { it.categoryId in vodFilled && allowed(it.categoryName) }
            series = repository.getSeriesCategories().first().filter { it.categoryId in seriesFilled && allowed(it.categoryName) }
        }
        val server = roost?.index ?: -1
        // Another provider's group numbers mean other groups.
        val of = roost?.let { "x${it.key}:" }.orEmpty()
        val today = java.time.Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        // HD copies first: when a film is in both, the pooled channel keeps the first one.
        val hdFirst = movies.sortedBy { MovieGenres.is4k(it.categoryName) }
        val genres = MovieGenres.ALL.mapNotNull { genre ->
            val named = hdFirst.filter { genre.category.containsMatchIn(it.categoryName) }.map { it.categoryId }
            if (genre.id == MovieGenres.CHRISTMAS) {
                if (!MovieGenres.inHolidaySeason(today)) return@mapNotNull null
                val all = hdFirst.map { it.categoryId }
                val found = holidayTitles(all, server)
                val christmas = if (named.isEmpty() && !found.any) null
                    else Channel("g:${genre.id}", 0, genre.name, Kind.GENRE, genre.id, named, all)
                // Christmas Classics: the owner's groups of well-known films (MovieGenres.CLASSIC_GROUPS),
                // found by title in every category. A group's sister channels play its films on
                // different rotations; a group the provider has none of has no channel.
                var k = 0
                val classics = MovieGenres.CLASSIC_GROUPS.flatMapIndexed { g, group ->
                    val films = found.classics.getOrElse(g) { 0 }
                    // No more sisters than films, or two would show the same one.
                    val sisters = minOf(films, group.sisters)
                    (0 until sisters).map { i ->
                        val index = k++
                        Channel(
                            if (index == 0) MovieGenres.CHRISTMAS_CLASSICS_KEY else "${MovieGenres.CHRISTMAS_CLASSICS_KEY}-${index + 1}", 0,
                            if (index == 0) "Christmas Classics" else "Christmas Classics ${index + 1}", Kind.GENRE, genre.id, emptyList(), all,
                            classicGroup = g, shuffleKey = "${MovieGenres.CHRISTMAS_CLASSICS_KEY}/$g", rotation = i, rotations = sisters,
                        )
                    }
                }
                (classics + listOfNotNull(christmas)).ifEmpty { null }
            } else {
                if (named.isEmpty()) return@mapNotNull null
                listOf(Channel("g:${genre.id}", 0, genre.name, Kind.GENRE, genre.id, named))
            }
        }.flatten()
        val (christmas, regular) = genres.partition { it.categoryId == MovieGenres.CHRISTMAS }
        var n = 0
        val builtIn = regular.map { it.copy(number = ++n) } +
            movies.map { Channel("v:$of${it.categoryId}", ++n, it.categoryName.trim(), Kind.MOVIES, it.categoryId) } +
            series.map { Channel("s:$of${it.categoryId}", ++n, it.categoryName.trim(), Kind.SERIES, it.categoryId) } +
            christmas.map { it.copy(number = ++n) }
        val mine = customChannels(customDefinitions().filter { it.enabled }, builtIn.size)
        // My Channels come first. They keep their own numbers (1001 on), so the built-in channels' numbers never move.
        val decades = decadeChannels(movies, builtIn.size, server)
        val listed = mine + (decades + builtIn).let { own -> roost?.let { r -> own.map { it.copy(serverIndex = r.index, serverKey = r.key) } } ?: own }
        val delays = delays()
        if (delays.isEmpty()) listed else listed.map { c -> delays[c.key]?.let { c.copy(delayMs = it) } ?: c }
    }

    // ---- Start over: a channel's schedule pushed back so the title on now plays from its start ----

    /** Where this login and profile's delays are kept (in [settings]), one key per channel after it. */
    private suspend fun delayPrefix(): String? {
        val provider = repository.movieChannelProvider() ?: return null
        return "delay/${CustomChannelStore.hash(provider)}/${repository.movieChannelProfile()}/"
    }

    /**
     * Channel key → how far behind (+) or ahead (-) of its own schedule it runs, for this login and
     * profile. An out-of-range value (a damaged setting) counts as on schedule.
     */
    private suspend fun delays(): Map<String, Long> {
        val prefix = delayPrefix() ?: return emptyMap()
        return settings.all.mapNotNull { (k, v) ->
            if (!k.startsWith(prefix) || v !is Long || v == 0L || kotlin.math.abs(v) > MAX_SHIFT_MS) null else k.removePrefix(prefix) to v
        }.toMap()
    }

    private val shiftLock = Mutex()
    private var lastSeq = 0L

    /** A number larger than any given before (also across restarts: it follows the clock). */
    private fun nextSeq(): Long = synchronized(this) { maxOf(lastSeq + 1, System.currentTimeMillis() * 1000).also { lastSeq = it } }

    /**
     * Start from beginning (the title on now, [slotStartMs]) or Play now (a title coming up): that
     * title plays from 0 now, and everything after it moves by the same amount, so the rotation
     * carries on from it; titles skipped come round again in their turn. Nothing is saved here: the
     * [Tune]'s [Shift] is saved by [commitShift] once playback starts, so a title that won't play
     * leaves the schedule as it was. Null when the title isn't on [channel]'s schedule any more (it
     * changed), the login changed, or it's further off than a schedule change can reach.
     */
    suspend fun planShift(
        channel: Channel,
        slotStartMs: Long,
        clock: () -> Long = System::currentTimeMillis,
        expectId: String? = null,
        /** False (Start over): a title that hasn't begun yet (tuned in the last minute) keeps its time; the schedule never moves ahead. */
        ahead: Boolean = true,
    ): Tune? {
        val provider = repository.movieChannelProvider() ?: return null
        val prefix = delayPrefix() ?: return null
        val asked = clock()
        val slots = lineup(channel, if (slotStartMs > 0L) slotStartMs else asked)
        val slot = slots.firstOrNull { slotStartMs > 0L && it.startMs == slotStartMs }
            ?: (if (slotStartMs > 0L && expectId != null) null else MovieChannelSchedule.playingAt(slots, asked)) ?: return null
        if (expectId != null && slot.item.id != expectId) return null
        // Over: nothing to start. (Start from beginning and Play now are for now and later.)
        if (slot.endMs <= asked) return null
        val t = slot.item
        val url = urlOf(t) ?: return null
        if (repository.movieChannelProvider() != provider || delayPrefix() != prefix) return null
        // Everything is loaded: the title starts now.
        val at = clock()
        val delay = channel.delayMs + (at - slot.startMs).let { if (ahead) it else it.coerceAtLeast(0L) }
        if (kotlin.math.abs(delay) > MAX_SHIFT_MS) return null
        val moved = channel.copy(delayMs = delay)
        val start = slot.startMs + (delay - channel.delayMs)
        val shift = if (delay == channel.delayMs) null else Shift(channel.key, delay, nextSeq(), prefix)
        return Tune(moved, t, url, 0L, start, start + (slot.endMs - slot.startMs), shift)
    }

    /**
     * Saves [shift] (playback of its title started). False, and nothing changed, when a newer
     * change to that channel was saved meanwhile.
     */
    suspend fun commitShift(shift: Shift): Boolean = shiftLock.withLock {
        withContext(Dispatchers.IO) {
            val seqKey = SEQ_PREFIX + shift.scope + shift.channelKey
            if (settings.getLong(seqKey, 0L) >= shift.seq) return@withContext false
            settings.edit()
                .apply { if (shift.delayMs == 0L) remove(shift.scope + shift.channelKey) else putLong(shift.scope + shift.channelKey, shift.delayMs) }
                .putLong(seqKey, shift.seq)
                .commit()
            _generation.value++
            true
        }
    }

    /**
     * Start over: the title the player shows (the slot starting at [slotStartMs], as [tune] gave it;
     * the one on now when that's unknown) plays again from its start, and everything after it moves
     * back by the same amount, so the next title begins when this one ends. Kept (per login and
     * profile) until [backToSchedule]. The schedules are loaded first and the new start fixed after,
     * so a slow provider can't make the title begin part-way in. What to play, from 0; null when
     * there's nothing to restart.
     */
    suspend fun startOver(
        channel: Channel,
        slotStartMs: Long,
        clock: () -> Long = System::currentTimeMillis,
    ): Tune? {
        val tune = planShift(channel, slotStartMs, clock, ahead = false) ?: return null
        // Saved straight away (the v8.29 way); the screens use planShift and save once it plays.
        tune.shift?.let { commitShift(it) }
        return tune
    }

    /** When the schedule day after the one on at [nowMs] begins on [channel]'s clock (its delay included). */
    fun nextScheduleDayMs(channel: Channel, nowMs: Long): Long {
        val at = nowMs - channel.delayMs
        val next = MovieChannelSchedule.nextDayStartMs(MovieChannelSchedule.dayStartMs(at, zone), zone)
        return next + channel.delayMs
    }

    /** Back on the channel's own schedule (as every other device shows it). */
    suspend fun backToSchedule(channel: Channel): Channel {
        // Saved as a change of its own, so a Play now still starting can't undo it afterwards.
        delayPrefix()?.let { commitShift(Shift(channel.key, 0L, nextSeq(), it)) }
        _generation.value++
        return channel.copy(delayMs = 0L)
    }

    // ---- Smart Movie Channels: preferences, Not Interested and decade channels ----

    /**
     * What a channel's day follows: [prefs] (null = plays its pool as before: series, holiday and
     * classics channels, My Channels that didn't ask, days before Smart Movie Channels began) and
     * the Not Interested movies counting that day. [signature] goes in the line-up's cache key.
     */
    private class SmartPlan(val prefs: SmartPrefs?, val excluded: List<Excluded>, val signature: String) {
        fun withoutExcluded(movies: List<VodEntity>, server: Int): List<VodEntity> = withoutExcluded(movies, { it.streamId.takeIf { server < 0 } }, { it.name })

        /**
         * [movies] without the ones marked Not Interested. [id] is the main-provider movie id, or
         * null for an extra provider's movie: those are matched by film only (an id there is another movie).
         */
        fun <T> withoutExcluded(movies: List<T>, id: (T) -> Int?, name: (T) -> String): List<T> {
            if (excluded.isEmpty()) return movies
            val ids = excluded.mapTo(HashSet()) { it.streamId }
            val films = excluded.mapNotNullTo(HashSet()) { it.filmKey.takeIf { k -> k.isNotEmpty() } }
            return movies.filter { m -> id(m)?.let { it !in ids } != false && (films.isEmpty() || MovieGenres.sameFilmKey(name(m)) !in films) }
        }
    }

    private suspend fun smartPlan(channel: Channel, provider: String, day: Long): SmartPlan {
        if (channel.kind == Kind.SERIES) return SmartPlan(null, emptyList(), "")
        val profile = repository.movieChannelProfile()
        val excluded = smartStore.excluded(provider, profile).filter { it.on(day) }
        val prefs: SmartPrefs? = when {
            channel.kind == Kind.CUSTOM -> if (channel.custom?.usePrefs == true) smartStore.global(profile).on(day) else null
            usesPreferences(channel) && channel.kind == Kind.DECADE -> (smartStore.overrideOn(provider, profile, channel.key, day)
                ?: smartStore.global(profile).on(day)).copy(minYear = channel.decade, maxYear = channel.decade + 9, includeUnknownYear = false)
            !usesPreferences(channel) -> null
            // A channel's own preferences count from the day they were applied, even before Smart
            // Movie Channels as a whole starts (Apply now on one channel changes that channel only).
            else -> smartStore.overrideOn(provider, profile, channel.key, day)
                ?: if (day < smartStore.smartFromDay(today(), profile)) null else smartStore.global(profile).on(day)
        }
        val ex = if (excluded.isEmpty()) "" else "x" + excluded.map { it.streamId }.sorted().hashCode()
        // A Smart Channel's day follows the match list counting that day: a new list builds it again.
        val matches = channel.custom?.takeIf { it.isSmart }?.let { def -> "|" + (SmartMatches.on(heldMatches(def, provider, profile), day)?.token ?: "m-") }.orEmpty()
        return SmartPlan(prefs, excluded, (prefs?.signature?.hashCode()?.toString() ?: "-") + ex + matches)
    }

    /** Release year of movie [id]: the provider's own date if learned before [day], else the title's. */
    private fun knownYear(learned: Map<String, LongArray>, id: String, name: String, day: Long, currentYear: Int): Int? =
        learned[id]?.takeIf { it[1] < day }?.get(0)?.toInt() ?: MovieFacts.yearFromTitle(name, currentYear)

    /** [movies] (one copy per film) that [prefs] allow, in the day's weighted order. */
    private suspend fun smartOrder(channel: Channel, movies: List<VodEntity>, provider: String, day: Long, prefs: SmartPrefs): List<Title> {
        val currentYear = java.time.LocalDate.ofEpochDay(day).year
        val popular = if (prefs.preferPopular) popularFilmKeys(provider, channel) else emptySet()
        val learned = runtimesLock.withLock { HashMap(years) }
        val seen = HashSet<String>()
        val facts = HashMap<String, SmartSelection.Facts>()
        val titles = ArrayList<Title>()
        for (m in movies) {
            val film = MovieGenres.sameFilmKey(m.name)
            if (!seen.add(film.ifEmpty { "#${m.streamId}" })) continue
            val title = titleOf(m, channel)
            val id = title.id
            val f = SmartSelection.Facts(knownYear(learned, factsKey(title), m.name, day, currentYear), MovieFacts.rating10(m.rating), film.isNotEmpty() && film in popular)
            if (!prefs.allows(f.year, f.rating)) continue
            facts[id] = f
            titles += title
        }
        return SmartSelection.dayOrder(titles, { it.id }, { SmartSelection.weight(facts.getValue(it.id), prefs) }, channel.shuffleKey, day, prefs.reduceRepeats)
    }

    /** Films in the provider's own Popular / Trending / Top categories (bounded); empty when it has none. */
    private suspend fun popularFilmKeys(provider: String, channel: Channel): Set<String> {
        val key = "$provider|${channel.serverKey}|${repository.movieChannelKidsSafe()}|$catalogGen"
        synchronized(this) { popularCache?.takeIf { it.first == key }?.second }?.let { return it }
        val out = HashSet<String>()
        var rows = 0
        val groups = if (channel.serverIndex >= 0) repository.movieChannelGroups(channel.serverIndex, "vod") else repository.getVodCategories().first()
        for (c in groups.filter { MovieFacts.isPopularCategory(it.categoryName) }) {
            if (rows >= POPULAR_LIMIT) break
            val list = repository.movieChannelMovies(c.categoryId, channel.serverIndex)
            rows += list.size
            for (m in list) MovieGenres.sameFilmKey(m.name).takeIf { it.isNotEmpty() }?.let { out += it }
        }
        synchronized(this) { popularCache = key to out }
        return out
    }

    /** The decade channels switched on that have enough films, numbered apart so nothing else moves. */
    private suspend fun decadeChannels(categories: List<com.iptvapp.data.local.entities.CategoryEntity>, builtInCount: Int, server: Int): List<Channel> {
        val on = smartStore.decadeChannels(repository.movieChannelProfile())
        if (on.isEmpty()) return emptyList()
        // HD categories first, so a film in both plays its HD copy.
        val ids = categories.sortedBy { MovieGenres.is4k(it.categoryName) }.map { it.categoryId }
        val first = CustomChannel.firstNumber(builtInCount) + DECADE_NUMBER_OFFSET
        return DECADES.filter { it in on }.mapNotNull { d ->
            if (decadeMovies(ids, d, server).size < MIN_DECADE_FILMS) null
            else Channel("d:$d", first + DECADES.indexOf(d), decadeName(d), Kind.DECADE, "decade-$d", ids, decade = d)
        }
    }

    /**
     * A decade channel's films: titles that state a year of [decade] ("Heat (1995)"), one copy each
     * (HD first), from [categoryIds]. One bounded query, kept until the catalog or login changes.
     */
    private suspend fun decadeMovies(categoryIds: List<String>, decade: Int, server: Int): List<VodEntity> {
        val provider = repository.movieChannelProvider() ?: return emptyList()
        val key = "$provider|${repository.movieChannelKidsSafe()}|$catalogGen|$server|${categoryIds.hashCode()}|$decade"
        synchronized(decadePools) { decadePools[key] }?.let { return it }
        val currentYear = java.time.LocalDate.ofEpochDay(today()).year
        val position = HashMap<String, Int>()
        categoryIds.forEachIndexed { i, id -> position.putIfAbsent(id, i) }
        val seen = HashSet<String>()
        val list = repository.movieChannelMoviesOfDecade(decade, categoryIds, DECADE_QUERY_LIMIT, server)
            .filter { m -> MovieFacts.yearFromTitle(m.name, currentYear)?.let { MovieFacts.decadeOf(it) == decade } == true }
            .sortedBy { position[it.categoryId] ?: Int.MAX_VALUE }
            .filter { seen.add(MovieGenres.sameFilmKey(it.name).ifEmpty { "#${it.streamId}" }) }
        synchronized(decadePools) {
            if (decadePools.size > 24) decadePools.clear()
            decadePools[key] = list
        }
        return list
    }

    /** The preferences as last chosen (they may start tomorrow). */
    suspend fun smartPrefs(): SmartPrefs = smartStore.global(repository.movieChannelProfile()).current

    /** Saves the preferences: from tomorrow's schedule, or today's with [now] ("Apply now"). */
    /**
     * My Channels carry each day on from where the day before stopped. A change to the preferences or
     * Not Interested can change a day already built, so the days after it are built again (from the
     * progress the rebuilt day saves) rather than served from memory or saved progress. [fromDay] is the
     * first day the change counts.
     */
    private suspend fun forgetCustomLineups(fromDay: Long) {
        lineupLock.withLock { lineups.keys.removeAll { it.contains("|rev") } }
        // Kept progress too (it outlives a restart): days after the change are worked out again, on
        // every provider (preferences belong to the profile, not one login).
        val profile = repository.movieChannelProfile()
        withContext(Dispatchers.IO) { customStore.forgetProgressAfterEverywhere(profile, fromDay) }
    }

    suspend fun setSmartPrefs(value: SmartPrefs, now: Boolean = false) {
        smartStore.setGlobal(repository.movieChannelProfile(), value, today(), now)
        forgetCustomLineups(if (now) today() else today() + 1)
        _generation.value++
    }

    /** [channelKey]'s own preferences as last chosen, or null when it uses the global ones. */
    suspend fun channelPrefs(channelKey: String): SmartPrefs? {
        val provider = repository.movieChannelProvider() ?: return null
        return smartStore.overrideChosen(provider, repository.movieChannelProfile(), channelKey)
    }

    /** Gives [channelKey] its own preferences (null: back to the global ones), from tomorrow or [now]. */
    suspend fun setChannelPrefs(channelKey: String, value: SmartPrefs?, now: Boolean = false) {
        val provider = repository.movieChannelProvider() ?: return
        smartStore.setOverride(provider, repository.movieChannelProfile(), channelKey, value, today(), now)
        forgetCustomLineups(if (now) today() else today() + 1)
        _generation.value++
    }

    /** Whether a change waits for tomorrow's schedule. */
    suspend fun smartPending(): Boolean {
        val provider = repository.movieChannelProvider() ?: return false
        return smartStore.hasPending(provider, repository.movieChannelProfile(), today())
    }

    /** Apply now: changes waiting for tomorrow count from today. What's playing keeps playing. */
    suspend fun applySmartNow() {
        val provider = repository.movieChannelProvider() ?: return
        smartStore.applyNow(provider, repository.movieChannelProfile(), today())
        forgetCustomLineups(today())
        _generation.value++
    }

    /**
     * Not Interested: [title] (a movie) and its other copies of the same film stop being put on
     * automatic channels from tomorrow's schedule (today's stays as shown). Not removed from the
     * catalog, search or favorites; only this profile and provider. False for an episode.
     */
    suspend fun notInterested(title: Title): Boolean {
        if (title.vodStreamId < 0 || title.episodeId != null) return false
        val provider = repository.movieChannelProvider() ?: return false
        val profile = repository.movieChannelProfile()
        val today = today()
        val all = smartStore.excluded(provider, profile)
        val name = title.name.trim()
        // Earlier periods out stay as they were (days a schedule can still show keep them). Marked
        // again while one still counts today: that one simply goes on (today unchanged); otherwise
        // a new period starts tomorrow.
        val ongoing = all.firstOrNull { it.streamId == title.vodStreamId && it.on(today) }
        val list = if (ongoing != null) all.map { if (it === ongoing) it.copy(untilDay = Excluded.FOREVER) else it }
            .filterNot { it.streamId == title.vodStreamId && it.fromDay > today }
            else all.filterNot { it.streamId == title.vodStreamId && it.fromDay > today } +
                Excluded(title.vodStreamId, MovieGenres.sameFilmKey(name), name, today + 1)
        smartStore.setExcluded(provider, profile, list, today)
        forgetCustomLineups(today() + 1)
        _generation.value++
        return true
    }

    suspend fun excludedMovies(): List<Excluded> {
        val provider = repository.movieChannelProvider() ?: return emptyList()
        return smartStore.excluded(provider, repository.movieChannelProfile()).filter { it.listed }
    }

    /** Undo / restore: [streamId] may play on Movie Channels again. */
    suspend fun restoreExcluded(streamId: Int) {
        val provider = repository.movieChannelProvider() ?: return
        val profile = repository.movieChannelProfile()
        val today = today()
        smartStore.setExcluded(provider, profile, Excluded.restored(smartStore.excluded(provider, profile), setOf(streamId), today), today)
        forgetCustomLineups(today() + 1)
        _generation.value++
    }

    suspend fun clearExcluded() {
        val provider = repository.movieChannelProvider() ?: return
        val profile = repository.movieChannelProfile()
        val today = today()
        smartStore.setExcluded(provider, profile, Excluded.restored(smartStore.excluded(provider, profile), null, today), today)
        forgetCustomLineups(today() + 1)
        _generation.value++
    }

    suspend fun decadeChannelsOn(): Set<Int> = smartStore.decadeChannels(repository.movieChannelProfile())

    suspend fun setDecadeChannel(decade: Int, on: Boolean) {
        val profile = repository.movieChannelProfile()
        val now = smartStore.decadeChannels(profile)
        smartStore.setDecadeChannels(profile, if (on) now + decade else now - decade)
        _generation.value++
    }

    /** Whether [channel] has nothing to play because the preferences ruled out all its movies. */
    fun emptiedByPreferences(channel: Channel): Boolean = emptied[channel.key] == true

    // ---- My Channels: the user's own channels (CustomChannel), kept per provider login and profile ----

    /** Every one of My Channels for this login and profile, on or off, in the user's order. */
    suspend fun customDefinitions(): List<CustomChannel> = withContext(Dispatchers.IO) {
        val provider = repository.movieChannelProvider() ?: return@withContext emptyList()
        customStore.load(provider, repository.movieChannelProfile())
    }

    /**
     * Changes My Channels with [change] (made from the latest saved copy) and tells the screens to
     * list the channels again. Null when there's no main provider to keep them under.
     */
    suspend fun updateCustom(change: (List<CustomChannel>) -> List<CustomChannel>): List<CustomChannel>? = withContext(Dispatchers.IO) {
        val provider = repository.movieChannelProvider() ?: return@withContext null
        // Each extra-provider index a channel uses is tied to the provider it means now (by login
        // hash), the first time it's saved with it; one it no longer uses is let go.
        val servers = repository.movieChannelExtraServers().associate { it.index to it.key }
        val saved = customStore.update(provider, repository.movieChannelProfile()) { list -> change(list).map { bindServers(it, servers) } }
        _generation.value++
        saved
    }

    /**
     * [def] with its extra-provider picks and categories renumbered to today's provider list, as
     * the editor lists them (so a new pick and an old one on the same provider agree). Picks on a
     * provider that's gone stay, under a spare index still tied to that provider, so nothing new
     * lands on them; they play again if it comes back.
     */
    suspend fun withCurrentServers(def: CustomChannel): CustomChannel = withContext(Dispatchers.IO) {
        val used = def.extraServerIndexes
        if (used.isEmpty()) return@withContext def
        val servers = repository.movieChannelExtraServers()
        val taken = servers.mapTo(HashSet()) { it.index }
        val map = HashMap<Int, Int>()
        val bound = HashMap<Int, String>()
        var spare = CustomChannel.MAX_SERVER_INDEX
        for (i in used.sorted()) {
            val s = resolveServer(def, i, servers)
            if (s != null) { map[i] = s.index; bound[s.index] = s.key; continue }
            val key = def.servers[i]
            if (key == null) { map[i] = i; continue }
            while (spare in taken || spare in bound) spare--
            if (spare < 0) { map[i] = i; continue }
            map[i] = spare
            bound[spare] = key
            taken += spare
        }
        val picks = def.pickedEntries.map { e ->
            when (e) {
                is CustomChannel.Companion.Entry.Movie -> if (e.serverIndex < 0) e.sortKey else e.copy(serverIndex = map.getValue(e.serverIndex)).sortKey
                is CustomChannel.Companion.Entry.Show -> if (e.serverIndex < 0) e.sortKey else e.copy(serverIndex = map.getValue(e.serverIndex)).sortKey
            }
        }.distinct()
        val cats = def.categoryIds.map { k ->
            val c = CategoryKey.parse(k)
            if (c.serverIndex < 0) k else c.copy(serverIndex = map.getValue(c.serverIndex)).key
        }.distinct()
        def.copy(picks = picks, categoryIds = cats, servers = bound)
    }

    /** [c] with every extra-provider index it uses tied to a provider ([CustomChannel.servers]); ties kept as they are. */
    private fun bindServers(c: CustomChannel, servers: Map<Int, String>): CustomChannel {
        val used = c.extraServerIndexes
        val bound = c.servers.filterKeys { it in used } + used.filter { it !in c.servers }.mapNotNull { i -> servers[i]?.let { i to it } }
        return if (bound == c.servers) c else c.copy(servers = bound)
    }

    /** Saves [def] (a new channel, or a new revision of one); the saved copy, or null. */
    suspend fun saveCustom(def: CustomChannel): CustomChannel? =
        updateCustom { CustomChannelStore.upsert(it, def) }?.firstOrNull { it.id == def.id }

    suspend fun deleteCustom(id: String) {
        updateCustom { list -> list.filterNot { it.id == id } }
        matchCache.keys.removeAll { it.contains("|$id|") }
        withContext(Dispatchers.IO) { customStore.forgetProgress(id) }
    }

    /**
     * A copy of channel [id] with its own identity, placed right after it: the same content and
     * look, named "<name> 2", starting from today. Null when it's gone or the list is full.
     */
    suspend fun duplicateCustom(id: String): CustomChannel? {
        val src = customDefinitions().firstOrNull { it.id == id } ?: return null
        val copy = src.copy(id = CustomChannel.newId(), name = CustomChannel.cleanName(src.name.take(CustomChannel.MAX_NAME - 2) + " 2"),
            revision = 1, createdDay = today())
        val saved = updateCustom { list ->
            if (list.size >= CustomChannel.MAX_CHANNELS) list
            else list.toMutableList().apply { add((indexOfFirst { it.id == id } + 1).coerceIn(0, size), copy) }
        } ?: return null
        return saved.firstOrNull { it.id == copy.id }
    }

    suspend fun moveCustom(id: String, delta: Int) { updateCustom { CustomChannelStore.move(it, id, delta) } }

    suspend fun setCustomEnabled(id: String, enabled: Boolean) {
        updateCustom { list -> list.map { if (it.id == id && it.enabled != enabled) it.copy(enabled = enabled, revision = it.revision + 1) else it } }
    }

    /** What a channel would play: how many movies and series, and the first few titles in today's order. */
    data class Preview(val movies: Int, val series: Int, val sample: List<String>) {
        val isEmpty get() = movies == 0 && series == 0
    }

    /**
     * [def]'s content as it is now, without asking the provider anything: the editor shows it before
     * saving (and won't save a channel with nothing in it).
     */
    suspend fun previewCustom(def: CustomChannel, nowMs: Long = System.currentTimeMillis(), sampleSize: Int = 30): Preview = withContext(Dispatchers.IO) {
        val dayStart = MovieChannelSchedule.dayStartMs(nowMs, zone)
        val pool = customPool(def, MovieChannelSchedule.dayNumber(dayStart, zone))
        val ordered = CustomChannel.arrange(pool.entries, def, MovieChannelSchedule.dayNumber(dayStart, zone))
        val sample = ordered.asSequence().take(sampleSize).mapNotNull { e ->
            when (e) {
                is CustomChannel.Companion.Entry.Movie -> pool.films[e.sortKey]?.name?.trim()
                is CustomChannel.Companion.Entry.Show -> pool.shows[e.progressId]?.name?.trim()?.let { "$it (series)" }
            }
        }.toList()
        Preview(pool.films.size, pool.shows.size, sample)
    }

    /** A movie a custom channel plays, from the main provider ([serverIndex] -1) or an extra one. */
    private class PoolFilm(
        val serverIndex: Int,
        val serverKey: String,
        val streamId: Int,
        val name: String,
        val icon: String?,
        val ext: String,
        val rating: String?,
    ) {
        /** The entry it is: "v12" or "v0:12". */
        val sortKey: String get() = CustomChannel.Companion.Entry.Movie(streamId, serverIndex).sortKey
        /** Where its running time and year are kept: an extra provider's by its login hash, so ids never mix. */
        val factsKey: String get() = if (serverIndex < 0) "v$streamId" else "x$serverKey:$streamId"

        fun title() = Title(sortKey, name.trim(), icon, ext, null, vodStreamId = streamId, serverIndex = serverIndex, serverKey = serverKey)
    }

    /** A picked series, from the main provider or an extra one. */
    private class PoolShow(val serverIndex: Int, val serverKey: String, val seriesId: Int, val name: String, val cover: String?)

    /**
     * A custom channel's movies and series as they are in the catalog now: [films] by entry key
     * ("v12", "v0:12"), [shows] by [CustomChannel.Companion.Entry.Show.progressId].
     */
    private class CustomPool(
        val films: Map<String, PoolFilm>,
        val shows: Map<Int, PoolShow>,
        val entries: List<CustomChannel.Companion.Entry>,
    )

    private fun film(m: VodEntity) = PoolFilm(-1, "", m.streamId, m.name, m.streamIcon, m.containerExtension, m.rating)
    private fun film(m: com.iptvapp.data.local.entities.MergedVodEntity, key: String) =
        PoolFilm(m.serverIndex, key, m.streamId, m.name, m.streamIcon, m.containerExtension, m.rating)

    /**
     * Which enabled extra provider [def]'s index [stored] means now: the one whose login it was
     * chosen on (its hash is kept in [CustomChannel.servers]), wherever that is in the list today.
     * Null when that provider was removed or switched off. Index → login hash, both ways.
     */
    private fun resolveServer(def: CustomChannel, stored: Int, servers: List<XtreamRepository.MovieChannelServer>): XtreamRepository.MovieChannelServer? {
        val key = def.servers[stored] ?: return servers.firstOrNull { it.index == stored }
        return servers.firstOrNull { it.key == key }
    }

    /**
     * Everything [def] plays that's still in the catalog (and allowed for Kids-safe): the picks in
     * the user's order, then favorites, title matches and whole categories (HD copies before 4K),
     * from the main provider and then the enabled extra providers. Each film once (the main
     * provider's copy first). Removed titles and categories are simply not there.
     */
    private suspend fun customPool(def: CustomChannel, day: Long): CustomPool {

        val picks = def.pickedEntries
        val servers = if (def.extraServerIndexes.isEmpty() && !def.favorites && def.titleMatch.isBlank() && def.rules == null) emptyList()
            else repository.movieChannelExtraServers()
        // Picks: the main provider's by id; each extra provider's by its id there.
        val pickedFilms = HashMap<String, PoolFilm>()
        val pickedShows = HashMap<Int, PoolShow>()
        repository.movieChannelMoviesByIds(def.movieIds).forEach { pickedFilms["v${it.streamId}"] = film(it) }
        repository.movieChannelSeriesByIds(def.seriesIds).forEach { pickedShows[CustomChannel.Companion.Entry.Show(it.seriesId).progressId] = PoolShow(-1, "", it.seriesId, it.name, it.cover) }
        for ((stored, entries) in picks.filter { it.serverIndex >= 0 }.groupBy { it.serverIndex }) {
            val server = resolveServer(def, stored, servers) ?: continue
            val movies = entries.filterIsInstance<CustomChannel.Companion.Entry.Movie>().map { it.streamId }
            val shows = entries.filterIsInstance<CustomChannel.Companion.Entry.Show>().map { it.seriesId }
            repository.movieChannelMergedMoviesByIds(server.index, movies).forEach { pickedFilms[CustomChannel.Companion.Entry.Movie(it.streamId, stored).sortKey] = film(it, server.key) }
            repository.movieChannelMergedSeriesByIds(server.index, shows).forEach {
                pickedShows[CustomChannel.Companion.Entry.Show(it.seriesId, stored).progressId] = PoolShow(server.index, server.key, it.seriesId, it.name, it.cover)
            }
        }
        val keyOf = servers.associate { it.index to it.key }
        val extra = ArrayList<PoolFilm>()
        // A Smart Channel: the movies its rules matched on this device, as listed for [day].
        def.rules?.let { rules ->
            val provider = repository.movieChannelProvider() ?: return@let
            extra += smartFilms(def, rules, provider, repository.movieChannelProfile(), day, servers)
        }
        // US ONLY: favorites and title words bring in only US / EN films (picks and ticked categories
        // were chosen by hand, so they stay).
        val usOnly = usOnly
        if (def.favorites) {
            extra += repository.movieChannelFavoriteMovies(usOnly).sortedBy { it.name.lowercase() }.map(::film)
            extra += repository.movieChannelMergedFavoriteMovies(usOnly).sortedBy { it.name.lowercase() }.mapNotNull { m -> keyOf[m.serverIndex]?.let { film(m, it) } }
        }
        if (def.titleMatch.isNotBlank()) {
            val words = def.titleMatch.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
            fun has(name: String) = name.lowercase().let { n -> words.all { it in n } }
            extra += repository.movieChannelMoviesMatching(def.titleMatch, MATCH_LIMIT, usOnly).filter { has(it.name) }.sortedBy { it.name.lowercase() }.map(::film)
            extra += repository.movieChannelMergedMoviesMatching(def.titleMatch, MATCH_LIMIT, usOnly).filter { has(it.name) }
                .sortedBy { it.name.lowercase() }.mapNotNull { m -> keyOf[m.serverIndex]?.let { film(m, it) } }
        }
        if (def.categoryIds.isNotEmpty()) {
            // Kids-safe hides some categories: a channel made before keeps playing only the rest.
            val names = repository.getVodCategories().first().associate { it.categoryId to it.categoryName }
            val keys = def.categoryIds.map { CategoryKey.parse(it) }
            val mainCats = keys.filter { it.serverIndex < 0 && it.categoryId in names }.sortedBy { MovieGenres.is4k(names[it.categoryId].orEmpty()) }
            for (c in mainCats) {
                if (extra.size >= MAX_POOL) break
                extra += repository.movieChannelMovies(c.categoryId).sortedBy { it.name.lowercase() }.map(::film)
            }
            for (c in keys.filter { it.serverIndex >= 0 }) {
                if (extra.size >= MAX_POOL) break
                val server = resolveServer(def, c.serverIndex, servers) ?: continue
                extra += repository.movieChannelMergedMovies(server.index, c.categoryId).sortedBy { it.name.lowercase() }.map { film(it, server.key) }
            }
        }
        // Not Interested, and (when the channel asks) the preferences, choose among what categories,
        // favorites and title words bring in. Hand-picked movies always stay.
        val provider = repository.movieChannelProvider()
        if (provider != null) {
            val plan = smartPlan(Channel(def.id, 0, def.name, Kind.CUSTOM, "", emptyList(), custom = def), provider, day)
            val kept = plan.withoutExcluded(extra.toList(), { it.streamId.takeIf { _ -> it.serverIndex < 0 } }, { it.name })
            val prefs = plan.prefs
            val filtered = if (prefs == null) kept else {
                loadRuntimes(provider)
                val learned = runtimesLock.withLock { HashMap(years) }
                val year = java.time.LocalDate.ofEpochDay(day).year
                kept.filter { prefs.allows(knownYear(learned, it.factsKey, it.name, day, year), MovieFacts.rating10(it.rating)) }
            }
            extra.clear()
            extra += filtered
        }
        // One copy of each film: the picks first, then the rest; the main provider's copy wins.
        val pickedInOrder = picks.mapNotNull { e -> (e as? CustomChannel.Companion.Entry.Movie)?.let { pickedFilms[it.sortKey]?.let { f -> e.sortKey to f } } }
        val films = LinkedHashMap<String, PoolFilm>()
        val seenFilms = HashSet<String>()
        for ((key, f) in pickedInOrder.asSequence() + extra.asSequence().map { it.sortKey to it }) {
            if (films.size >= MAX_POOL) break
            if (key in films) continue
            if (!seenFilms.add(MovieGenres.sameFilmKey(f.name).ifEmpty { "#$key" })) continue
            films[key] = f
        }
        val entries = ArrayList<CustomChannel.Companion.Entry>()
        val listed = HashSet<String>()
        // The picks first, in their order (a picked film dropped as another's copy is left out)...
        for (e in picks) {
            val ok = when (e) {
                is CustomChannel.Companion.Entry.Movie -> e.sortKey in films
                is CustomChannel.Companion.Entry.Show -> e.progressId in pickedShows
            }
            if (ok && listed.add(e.sortKey)) entries += e
        }
        // ...then the rest of the films.
        for ((key, f) in films) {
            if (key in listed) continue
            listed.add(key)
            entries += CustomChannel.Companion.Entry.Movie(f.streamId, f.serverIndex)
        }
        val showIds = entries.filterIsInstance<CustomChannel.Companion.Entry.Show>().mapTo(HashSet()) { it.progressId }
        return CustomPool(films, pickedShows.filterKeys { it in showIds }, entries)
    }

    /**
     * A custom channel's day. Shuffled: the entries in the day's mix. In order: the user's order,
     * starting where yesterday stopped. Either way a film plays once and a series a run of up to
     * [MARATHON_EPISODES] episodes, each series carrying on from its last episode, and the entries
     * go round again until the day is full.
     *
     * Where a day starts ([CustomProgress]) comes from the day before as it actually played (real
     * running times), so nothing picked is skipped for good; it's kept on this device, as the
     * channel is.
     */
    private suspend fun customLineup(
        def: CustomChannel,
        provider: String,
        day: Long,
        start: Long,
        end: Long,
    ): Pair<List<MovieChannelSchedule.Slot<Title>>, Boolean> {
        val pool = customPool(def, day)
        if (pool.entries.isEmpty()) return emptyList<MovieChannelSchedule.Slot<Title>>() to true
        loadRuntimes(provider)
        // Each series' episodes: one request per series, kept. One that couldn't be asked makes
        // the day incomplete: shown for now, but neither kept nor used to move the channel on.
        val episodesOf = HashMap<Int, List<Title>>()
        var complete = true
        for ((id, show) in pool.shows) {
            val eps = episodesOrNull(provider, show.seriesId, show.name.trim(), show.cover, show.serverIndex, show.serverKey)
            if (eps == null) complete = false
            episodesOf[id] = eps.orEmpty()
        }
        val profile = repository.movieChannelProfile()
        val from = customProgress(def, pool, episodesOf, provider, profile, day, commit = complete)
        val (slots, next) = planCustomDay(def, pool, episodesOf, provider, day, start, end, from)
        // Tomorrow starts where today stops (only once today is worked out for real).
        if (complete && slots.isNotEmpty() && repository.movieChannelProvider() == provider) {
            customStore.saveProgress(provider, profile, def, day + 1, next)
        }
        return slots to complete
    }

    /** Where [def]'s [day] starts: kept from the day before, or worked out from the last day kept. */
    private suspend fun customProgress(
        def: CustomChannel,
        pool: CustomPool,
        episodesOf: Map<Int, List<Title>>,
        provider: String,
        profile: String,
        day: Long,
        commit: Boolean,
    ): CustomProgress {
        val kept = customStore.progress(provider, profile, def)
        // Kept progress points into the pool of the day before it; a day whose filter differs gets it moved over.
        kept[day]?.let { held ->
            if (def.order == CustomChannel.Order.SHUFFLE || replaySignature(def, provider, day - 1) == replaySignature(def, provider, day)) return held
            return CustomChannel.remapProgress(held, customPool(def, day - 1).entries, pool.entries)
        }
        val origin = kept.keys.filter { it < day }.maxOrNull()
        var d: Long
        var p: CustomProgress
        if (origin != null && day - origin <= MAX_CATCH_UP_DAYS) {
            d = origin
            p = kept.getValue(origin)
        } else {
            // Nothing kept close enough (new, edited, or MKTV not opened for a while): move on by
            // an estimate to a week before, then work the last week out for real.
            val startDay = origin ?: def.createdDay
            if (day <= startDay) return kept[startDay] ?: CustomProgress.START
            d = maxOf(startDay, day - MAX_CATCH_UP_DAYS)
            p = CustomChannel.estimateProgress(origin?.let { kept.getValue(it) } ?: CustomProgress.START, d - startDay, pool.entries,
                episodesOf.mapValues { (_, eps) -> eps.map { it.runtimeSec } }, MARATHON_EPISODES, def.order)
        }
        // Each day replayed with its own pool: Not Interested and preferences can differ by day, and
        // a day's schedule must not depend on which day was opened first. Built only when it differs.
        val wanted = replaySignature(def, provider, day)
        val pools = HashMap<String, CustomPool>().apply { put(wanted, pool) }
        // The pool [p] points into (the day before d's), when known: [p] is moved onto each day's own.
        var prevSig: String? = if (origin != null && d == origin) replaySignature(def, provider, d - 1) else null
        while (d < day) {
            val dayStart = dayStartOf(d)
            val sig = replaySignature(def, provider, d)
            val dayPool = pools[sig] ?: customPool(def, d).also { pools[sig] = it }
            prevSig?.let { ps ->
                if (ps != sig && def.order != CustomChannel.Order.SHUFFLE) {
                    val before = pools[ps] ?: customPool(def, d - 1).also { pools[ps] = it }
                    p = CustomChannel.remapProgress(p, before.entries, dayPool.entries)
                }
            }
            prevSig = sig
            // A day with nothing to play (all left out that day) leaves the channel where it was.
            val next = if (dayPool.entries.isEmpty()) p else planCustomDay(def, dayPool, episodesOf, provider, d, dayStart, MovieChannelSchedule.nextDayStartMs(dayStart, zone), p).second
            d++
            p = next
            if (commit && repository.movieChannelProvider() == provider) customStore.saveProgress(provider, profile, def, d, p)
        }
        // [p] points into the last replayed day's pool; [day] may filter differently.
        prevSig?.let { ps ->
            if (ps != wanted && def.order != CustomChannel.Order.SHUFFLE) p = CustomChannel.remapProgress(p, (pools[ps] ?: return p).entries, pool.entries)
        }
        return p
    }

    /** What [def]'s pool on [day] depends on beyond the definition: that day's Not Interested and preferences. */
    private suspend fun customSignature(def: CustomChannel, provider: String, day: Long): String =
        smartPlan(Channel(def.id, 0, def.name, Kind.CUSTOM, "", emptyList(), custom = def), provider, day).signature

    /**
     * [customSignature] plus, when the channel follows the preferences, how many release years the
     * provider had given by [day]: a learned year can move a movie in or out of the year filter, so
     * a replayed day must not borrow a pool from a day that knew different years.
     */
    private suspend fun replaySignature(def: CustomChannel, provider: String, day: Long): String {
        val sig = customSignature(def, provider, day)
        if (!def.usePrefs) return sig
        val known = runtimesLock.withLock { years.values.count { it[1] < day } }
        return "$sig|y$known"
    }

    private fun dayStartOf(day: Long): Long =
        MovieChannelSchedule.dateOf(day).atTime(MovieChannelSchedule.DAY_START_HOUR, 0).atZone(zone).toInstant().toEpochMilli()

    /**
     * Plays [def] from [from] between [start] and [end]: the day's slots, and where the next day
     * starts (at the title cut off at the end of the day, so it's seen from its start tomorrow).
     */
    private suspend fun planCustomDay(
        def: CustomChannel,
        pool: CustomPool,
        episodesOf: Map<Int, List<Title>>,
        provider: String,
        day: Long,
        start: Long,
        end: Long,
        from: CustomProgress,
    ): Pair<List<MovieChannelSchedule.Slot<Title>>, CustomProgress> {
        val ordered = CustomChannel.arrange(pool.entries, def, day)
        val size = ordered.size
        // Shuffled days start at the top of their own mix; in-order days where the last one stopped.
        var entry = if (def.order == CustomChannel.Order.SHUFFLE) 0 else from.entry.mod(size)
        val cursors = HashMap(from.cursors)
        // Enough titles for the day even if every film turned out as short as a film can be: the
        // schedule below only looks running times up as far as the day reaches, so extra titles
        // cost nothing, and the list doesn't depend on which running times are known yet.
        val titles = ArrayList<Title>()
        val startsHere = ArrayList<CustomProgress>()
        val needSec = (end - start) / 1000
        var sec = 0L
        var missed = 0
        // A series run the last day stopped in the middle of finishes first (only its episodes left).
        var runLeft = if (def.order == CustomChannel.Order.IN_ORDER) from.runLeft else 0
        while (sec < needSec && titles.size < MAX_DAY_TITLES && missed < size) {
            when (val e = ordered[entry]) {
                is CustomChannel.Companion.Entry.Movie -> {
                    val m = pool.films[e.sortKey]
                    if (m == null) missed++ else {
                        missed = 0
                        startsHere += CustomProgress(entry, HashMap(cursors))
                        titles += m.title()
                        sec += MovieChannelSchedule.MIN_SEC
                    }
                }
                is CustomChannel.Companion.Entry.Show -> {
                    val eps = episodesOf[e.progressId].orEmpty()
                    if (eps.isEmpty()) missed++ else {
                        missed = 0
                        val first = (cursors[e.progressId] ?: 0).mod(eps.size)
                        val run = if (runLeft > 0) minOf(runLeft, eps.size) else minOf(MARATHON_EPISODES, eps.size)
                        for (k in 0 until run) {
                            startsHere += CustomProgress(entry, HashMap(cursors).also { it[e.progressId] = (first + k) % eps.size }, runLeft = run - k)
                            val ep = eps[(first + k) % eps.size]
                            titles += ep
                            sec += MovieChannelSchedule.usableSec(ep.runtimeSec, MovieChannelSchedule.DEFAULT_EPISODE_SEC)
                        }
                        cursors[e.progressId] = (first + run) % eps.size
                    }
                }
            }
            runLeft = 0
            entry = (entry + 1) % size
        }
        if (titles.isEmpty()) return emptyList<MovieChannelSchedule.Slot<Title>>() to from
        val afterAll = CustomProgress(entry, HashMap(cursors))
        // Look the first few films' running times up together, as the built-in channels do.
        prefetchRuntimes(provider, titles.filter { it.episodeId == null }.distinctBy { it.id }.take(PREFETCH))
        suspend fun secOf(t: Title): Int? =
            // An episode without a usable running time is an episode's length, not a film's.
            if (t.episodeId != null) MovieChannelSchedule.usableSec(t.runtimeSec, MovieChannelSchedule.DEFAULT_EPISODE_SEC) else runtime(provider, t)
        val slots = MovieChannelSchedule.lineup(titles, start, end, MovieChannelSchedule.DEFAULT_MOVIE_SEC) { secOf(it) }
        if (slots.isEmpty()) return slots to from
        val last = slots.last()
        val cut = last.endMs - last.startMs < MovieChannelSchedule.usableSec(secOf(last.item), MovieChannelSchedule.DEFAULT_MOVIE_SEC) * 1000L
        val nextIndex = if (cut) slots.size - 1 else slots.size
        val next = if (nextIndex == titles.size) afterAll else startsHere[nextIndex % titles.size]
        return slots to (if (def.order == CustomChannel.Order.SHUFFLE) next.copy(entry = 0, runLeft = 0) else next)
    }

    /** Whether [categoryIds] hold any holiday film ([any]), and how many different films of each classics group. */
    private data class HolidayFinds(val any: Boolean, val classics: List<Int>)

    /** What holiday films [categoryIds] hold (checked again after a few minutes). */
    private suspend fun holidayTitles(categoryIds: List<String>, server: Int): HolidayFinds {
        val key = "$server|${repository.movieChannelProvider()}|${repository.movieChannelKidsSafe()}|${categoryIds.joinToString(",")}"
        synchronized(this) {
            val held = holidayCheck
            if (held != null && held.first == key && System.currentTimeMillis() - holidayCheckedAt < HOLIDAY_CHECK_MS) return held.second
        }
        val gen = catalogGen
        val names = repository.movieChannelHolidayCandidates(categoryIds, server).map { it.name }
        val found = HolidayFinds(
            names.any { MovieGenres.isHolidayTitle(it) },
            // HD and 4K copies of one film count once.
            MovieGenres.CLASSIC_GROUPS.indices.map { g ->
                names.filter { MovieGenres.inClassicGroup(it, g) }.map { MovieGenres.sameFilmKey(it) }.toSet().size
            },
        )
        synchronized(this) {
            if (gen == catalogGen) {
                holidayCheck = key to found
                holidayCheckedAt = System.currentTimeMillis()
            }
        }
        return found
    }

    /**
     * Whose schedules [lineup] builds right now: the provider login and the kids-safe setting, the
     * parts of its cache key that aren't the channel or the day. A screen holding line-ups compares
     * this to drop them when either changes. Null when there's no main provider.
     */
    suspend fun scheduleOwner(): String? {
        val provider = repository.movieChannelProvider() ?: return null
        // The profile too: each has its own My Channels (and favorites).
        return "$provider|${repository.movieChannelKidsSafe()}|${repository.movieChannelProfile()}"
    }

    /** What [channel] shows now and next, or null when it has nothing to play. */
    suspend fun airing(channel: Channel, nowMs: Long = System.currentTimeMillis()): Airing? {
        val slots = lineup(channel, nowMs)
        val now = MovieChannelSchedule.playingAt(slots, nowMs) ?: return null
        val next = MovieChannelSchedule.nextAfter(slots, nowMs)
            ?: lineup(channel, now.endMs).firstOrNull() // the next schedule day's first title
        return Airing(channel, now, next)
    }

    /**
     * Tuning [channel] in at [nowMs]: the title on now and how far into it. Inside its last minute
     * the next title is played from the start instead (joining for the end credits helps nobody).
     */
    suspend fun tune(channel: Channel, nowMs: Long = System.currentTimeMillis()): Tune? {
        val provider = repository.movieChannelProvider() ?: return null
        // A schedule not built yet can take a while to load (running times; tomorrow's too when
        // today's last title is ending). Whenever loading took a moment, the answer is worked out
        // again by the clock as it is now, from the schedules just loaded, so playback never
        // starts behind the channel. A time in the future (the end of the title playing) stays.
        var pick: Pair<MovieChannelSchedule.Slot<Title>, Long>? = null
        for (pass in 0 until 3) {
            val started = System.currentTimeMillis()
            pick = pickAt(channel, maxOf(nowMs, started)) ?: return null
            if (System.currentTimeMillis() - started < FRESH_MS) break
        }
        val (slot, offset) = pick ?: return null
        val t = slot.item
        val url = urlOf(t) ?: return null
        // The title's id belongs to the login the schedule was made with; the link uses the current
        // one. If they differ, the link would be to something else.
        if (repository.movieChannelProvider() != provider) return null
        return Tune(channel, t, url, offset, slot.startMs, slot.endMs)
    }

    /**
     * [t]'s link: on the main provider, or on its extra provider (with that provider's login). Null
     * when that provider is gone or isn't the one the title was found on any more.
     */
    private suspend fun urlOf(t: Title): String? = withContext(Dispatchers.IO) {
        try {
            if (t.serverIndex < 0) {
                if (t.episodeId != null) repository.getSeriesEpisodeUrl(t.episodeId, t.ext) else repository.getVodStreamUrl(t.vodStreamId, t.ext)
            } else {
                if (repository.movieChannelExtraServers().none { it.index == t.serverIndex && it.key == t.serverKey }) return@withContext null
                if (t.episodeId != null) repository.getMergedSeriesEpisodeUrl(t.serverIndex, t.episodeId, t.ext)
                else repository.getMergedVodStreamUrl(t.serverIndex, t.vodStreamId, t.ext)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /** The title to play at [at] and how far into it (the next one, from its start, in the last minute). */
    private suspend fun pickAt(channel: Channel, at: Long): Pair<MovieChannelSchedule.Slot<Title>, Long>? {
        val slots = lineup(channel, at)
        val now = MovieChannelSchedule.playingAt(slots, at) ?: return null
        if (now.endMs - at >= LAST_MINUTE_MS) return now to now.progressMs(at)
        val next = MovieChannelSchedule.nextAfter(slots, at)
            ?: lineup(channel, now.endMs).firstOrNull() // the next schedule day's first title
            ?: return null
        return next to 0L
    }

    /** The day's line-up [nowMs] falls in, built once per channel and day. */
    /**
     * Whether [channel]'s line-up for the schedule day holding [nowMs] is kept, so asking again gives
     * the same answer. False after a build that wasn't kept (a series that couldn't be looked up, a
     * refresh or login change part-way): the guide asks for that row again later.
     */
    /**
     * Whether [lineup] for [nowMs] had everything: false when a series the provider didn't answer
     * for was left out (search then says schedules are still loading, not "no match").
     */
    suspend fun lineupComplete(channel: Channel, nowMs: Long): Boolean {
        val at = nowMs - channel.delayMs
        val days = if (channel.delayMs == 0L) listOf(at) else listOf(at, MovieChannelSchedule.nextDayStartMs(MovieChannelSchedule.dayStartMs(at, zone), zone))
        return days.all { d -> lineupKey(channel, d)?.let { it !in incompleteLineups } ?: false }
    }

    suspend fun lineupKept(channel: Channel, nowMs: Long): Boolean {
        if (channel.delayMs == 0L) return dayKept(channel, nowMs)
        val at = nowMs - channel.delayMs
        return dayKept(channel, at) && dayKept(channel, MovieChannelSchedule.nextDayStartMs(MovieChannelSchedule.dayStartMs(at, zone), zone))
    }

    private suspend fun dayKept(channel: Channel, nowMs: Long): Boolean {
        val key = lineupKey(channel, nowMs) ?: return false
        return lineupLock.withLock { lineups.containsKey(key) }
    }

    private suspend fun lineupKey(channel: Channel, nowMs: Long): String? {
        val provider = repository.movieChannelProvider() ?: return null
        val day = MovieChannelSchedule.dayNumber(MovieChannelSchedule.dayStartMs(nowMs, zone), zone)
        return lineupKey(channel, provider, repository.movieChannelKidsSafe(), day, smartPlan(channel, provider, day).signature)
    }

    private fun lineupKey(channel: Channel, provider: String, kidsSafe: Boolean, day: Long, smart: String): String {
        val pool = when {
            // My Channels: an edit makes a new revision, so only that channel's line-ups are built again,
            // and one built for an older revision is never served as the new one.
            channel.custom != null -> "rev${channel.custom.revision}/us$usOnly"
            // A decade channel's categories follow US ONLY.
            channel.kind == Kind.DECADE -> channel.categoryIds.joinToString(",")
            channel.kind != Kind.GENRE -> ""
            else -> channel.categoryIds.joinToString(",") + "/" + channel.titleSearchIds.joinToString(",") +
                // A classics channel's key can move to another group when the provider's films change.
                "/${channel.classicGroup}:${channel.rotation}of${channel.rotations}"
        }
        // The whole login, not a hash of it: two logins can share a hash. [smart]: the preferences
        // and Not Interested list that day's schedule follows, so a change never serves an old day.
        return "$provider|$kidsSafe|${channel.serverKey}|${channel.key}|$pool|$day|$smart"
    }

    /**
     * What [channel] plays around [nowMs], on the clock. On schedule: the schedule day holding it.
     * Started over ([Channel.delayMs]): its own schedule as of that much earlier, that day and the
     * next, moved later by the delay, so every time from [nowMs] to the end of its day is covered.
     */
    suspend fun lineup(channel: Channel, nowMs: Long): List<MovieChannelSchedule.Slot<Title>> {
        val delay = channel.delayMs
        if (delay == 0L) return dayLineup(channel, nowMs)
        val at = nowMs - delay
        val first = dayLineup(channel, at)
        if (first.isEmpty()) return emptyList()
        val second = dayLineup(channel, MovieChannelSchedule.nextDayStartMs(MovieChannelSchedule.dayStartMs(at, zone), zone))
        return (first + second).map { it.copy(startMs = it.startMs + delay, endMs = it.endMs + delay) }
    }

    /** The schedule day's line-up [nowMs] falls in, built once per channel and day (no delay). */
    private suspend fun dayLineup(channel: Channel, nowMs: Long): List<MovieChannelSchedule.Slot<Title>> {
        val provider = repository.movieChannelProvider() ?: return emptyList()
        val dayStart = MovieChannelSchedule.dayStartMs(nowMs, zone)
        val day = MovieChannelSchedule.dayNumber(dayStart, zone)
        // Kids-safe is part of the key: switching it on must not keep serving a line-up built without it.
        val kidsSafe = repository.movieChannelKidsSafe()
        // A genre channel's movies depend on the categories it was made from (US only changes them).
        val plan = smartPlan(channel, provider, day)
        val cacheKey = lineupKey(channel, provider, kidsSafe, day, plan.signature)
        lineupLock.withLock { lineups[cacheKey] }?.let { return it }
        // One build per line-up: rows scrolling past and a tune can ask for the same one at once.
        val buildLock = lineupLock.withLock { buildLocks.getOrPut(cacheKey) { Mutex() } }
        return buildLock.withLock build@{
            val (held, gen) = lineupLock.withLock { lineups[cacheKey] to catalogGen }
            if (held != null) return@build held
            val dayEnd = MovieChannelSchedule.nextDayStartMs(dayStart, zone)
            // A custom day built while a series couldn't be looked up is shown, not kept: the next ask
            // builds it again with the series in.
            var complete = true
            val slots = withContext(Dispatchers.IO) {
                when (channel.kind) {
                    Kind.MOVIES -> movieLineup(channel, repository.movieChannelMovies(channel.categoryId, channel.serverIndex), provider, day, dayStart, dayEnd, plan)
                    Kind.GENRE -> movieLineup(channel, genreMovies(channel), provider, day, dayStart, dayEnd, plan)
                    Kind.DECADE -> movieLineup(channel, decadeMovies(channel.categoryIds, channel.decade, channel.serverIndex), provider, day, dayStart, dayEnd, plan)
                    Kind.SERIES -> seriesLineup(channel, provider, day, dayStart, dayEnd).also { complete = it.second }.first
                    Kind.CUSTOM -> channel.custom?.let { def ->
                        customLineup(def, provider, day, dayStart, dayEnd).also { complete = it.second }.first
                    } ?: emptyList()
                }
            }
            // Built while the login changed: it may mix two providers' answers, so it isn't kept.
            val sameLogin = repository.movieChannelProvider() == provider
            lineupLock.withLock {
                // An empty line-up may be a provider hiccup: build it again next time.
                // Begun before a refresh finished: may play removed films, so build it again next time.
                // A series day keeps what it found (asking again costs the provider); custom days don't.
                if (slots.isNotEmpty() && sameLogin && gen == catalogGen && (complete || channel.kind == Kind.SERIES)) lineups[cacheKey] = slots
                if (complete && sameLogin) incompleteLineups.remove(cacheKey) else incompleteLineups.add(cacheKey)
                buildLocks.remove(cacheKey)
            }
            if (sameLogin) slots else emptyList()
        }
    }

    /**
     * A genre channel's movies: every category it's made from, plus (Christmas) holiday films
     * found by title anywhere. A film that's in several of those categories plays once.
     */
    private suspend fun genreMovies(channel: Channel): List<VodEntity> {
        // Roost can join several providers' "Action" groups: more than a TV box should hold for one channel.
        val limit = if (repository.movieChannelRoost()?.index == channel.serverIndex) ROOST_GENRE_MOVIES else Int.MAX_VALUE
        val named = ArrayList<VodEntity>()
        for (id in channel.categoryIds) { if (named.size >= limit) break; named += repository.movieChannelMovies(id, channel.serverIndex) }
        val rows = named +
            if (channel.titleSearchIds.isEmpty()) emptyList()
            else repository.movieChannelHolidayCandidates(channel.titleSearchIds, channel.serverIndex).filter {
                if (channel.classicGroup >= 0) MovieGenres.inClassicGroup(it.name, channel.classicGroup)
                else MovieGenres.isHolidayTitle(it.name)
            }
        // [Channel.categoryIds] is in HD-first order already (see channels()), but the title search
        // comes back newest first. [Channel.titleSearchIds] holds every category, HD first: put all
        // rows in that order (a stable sort), so the copy kept is the HD one.
        val ordered = if (channel.titleSearchIds.isEmpty()) rows else {
            val position = HashMap<String, Int>()
            channel.titleSearchIds.forEachIndexed { i, id -> position.putIfAbsent(id, i) }
            rows.sortedBy { position[it.categoryId] ?: Int.MAX_VALUE }
        }
        val seen = HashSet<String>()
        return ordered.filter { seen.add(MovieGenres.sameFilmKey(it.name).ifEmpty { "#${it.streamId}" }) }
    }

    /** [m] as [channel] plays it: on the provider the channel is made from. */
    private fun titleOf(m: VodEntity, channel: Channel) = Title(
        CustomChannel.Companion.Entry.Movie(m.streamId, channel.serverIndex).sortKey, m.name.trim(), m.streamIcon, m.containerExtension, null,
        vodStreamId = m.streamId, serverIndex = channel.serverIndex, serverKey = channel.serverKey,
    )

    private suspend fun movieLineup(
        channel: Channel,
        movies: List<VodEntity>,
        provider: String,
        day: Long,
        start: Long,
        end: Long,
        plan: SmartPlan,
    ): List<MovieChannelSchedule.Slot<Title>> {
        val movies = plan.withoutExcluded(movies, channel.serverIndex)
        plan.prefs?.let { prefs ->
            loadRuntimes(provider)
            val order = smartOrder(channel, movies, provider, day, prefs)
            if (order.isEmpty()) {
                if (movies.isNotEmpty()) emptied[channel.key] = true
                return emptyList()
            }
            emptied.remove(channel.key)
            prefetchRuntimes(provider, order.take(PREFETCH))
            return MovieChannelSchedule.lineup(order, start, end, MovieChannelSchedule.DEFAULT_MOVIE_SEC) { runtime(provider, it) }
        }
        emptied.remove(channel.key)
        val titles = movies.map { titleOf(it, channel) }
        val shuffled = MovieChannelSchedule.order(titles, { it.id }, channel.shuffleKey, day)
        loadRuntimes(provider)
        val order = if (channel.rotations <= 1) shuffled else {
            // Sisters are spaced by time, not by count: every running time is needed (the
            // classics are a short list, and running times are kept once looked up).
            prefetchRuntimes(provider, shuffled)
            val secs = shuffled.map { MovieChannelSchedule.usableSec(runtime(provider, it), MovieChannelSchedule.DEFAULT_MOVIE_SEC) }
            rotated(shuffled, rotationStart(secs, channel.rotation, channel.rotations))
        }
        // Look the first few running times up together; most days need about this many.
        prefetchRuntimes(provider, order.take(PREFETCH))
        return MovieChannelSchedule.lineup(order, start, end, MovieChannelSchedule.DEFAULT_MOVIE_SEC) { runtime(provider, it) }
    }

    /** A series day's line-up, and whether every series it asked the provider about answered. */
    private suspend fun seriesLineup(channel: Channel, provider: String, day: Long, start: Long, end: Long): Pair<List<MovieChannelSchedule.Slot<Title>>, Boolean> {
        val shows = repository.movieChannelSeries(channel.categoryId, channel.serverIndex)
        val order = MovieChannelSchedule.order(shows, { it.seriesId.toString() }, channel.key, day)
        val needSec = (end - start) / 1000
        val titles = ArrayList<Title>()
        var sec = 0L
        var complete = true
        for (show in order) {
            if (sec >= needSec) break
            val episodes = episodesOrNull(provider, show.seriesId, show.name.trim(), show.cover, channel.serverIndex, channel.serverKey) ?: run { complete = false; emptyList() }
            if (episodes.isEmpty()) continue
            // Each day picks the marathon up at a different place in the series.
            val from = ((day * MARATHON_EPISODES) % episodes.size).toInt()
            val run = (0 until minOf(MARATHON_EPISODES, episodes.size)).map { episodes[(from + it) % episodes.size] }
            titles += run
            sec += run.sumOf { MovieChannelSchedule.usableSec(it.runtimeSec, MovieChannelSchedule.DEFAULT_EPISODE_SEC).toLong() }
        }
        return MovieChannelSchedule.lineup(titles, start, end, MovieChannelSchedule.DEFAULT_EPISODE_SEC) { it.runtimeSec } to complete
    }

    // Kept per provider login: two providers can use the same series id for different shows.
    private suspend fun episodes(provider: String, seriesId: Int, seriesName: String, cover: String?): List<Title> =
        episodesOrNull(provider, seriesId, seriesName, cover) ?: emptyList()

    // An extra provider's series are kept by that provider's login hash ([serverKey]), never mixed with the main one's.

    /** [episodes], or null when the provider couldn't be asked (not the same as a series with none). */
    private suspend fun episodesOrNull(
        provider: String,
        seriesId: Int,
        seriesName: String,
        cover: String?,
        serverIndex: Int = -1,
        serverKey: String = "",
    ): List<Title>? {
        val key = if (serverIndex < 0) "$provider|$seriesId" else "$provider|x$serverKey|$seriesId"
        synchronized(episodesBySeries) { episodesBySeries[key] }?.let { return it }
        val gen = catalogGen
        val info = network.withPermit {
            if (serverIndex < 0) repository.fetchSeriesInfo(seriesId) else repository.fetchMergedSeriesInfo(serverIndex, seriesId)
        }
        // The extra provider moved or changed while asking: the answer may be another provider's.
        if (serverIndex >= 0 && repository.movieChannelExtraServers().none { it.index == serverIndex && it.key == serverKey }) return null
        // Asked with whatever login is current: if that's no longer [provider], it isn't this one's.
        if (repository.movieChannelProvider() != provider) return null
        val data = (info as? Resource.Success)?.data ?: return null
        val list = data.episodes.orEmpty().values.flatten()
            .sortedWith(compareBy({ it.season }, { it.episodeNum }))
            .map { e ->
                val runtime = MovieChannelSchedule.parseSeconds(e.info?.durationSecs) ?: MovieChannelSchedule.parseDuration(e.info?.duration)
                Title(
                    if (serverIndex < 0) "e${e.id}" else "e$serverIndex:${e.id}", "S${e.season} E${e.episodeNum} · ${e.title.trim()}", cover, e.containerExtension, runtime,
                    episodeId = e.id, seriesName = seriesName, serverIndex = serverIndex, serverKey = serverKey,
                )
            }
        synchronized(episodesBySeries) {
            if (episodesBySeries.size > MAX_SERIES_CACHED) episodesBySeries.clear()
            if (gen == catalogGen) episodesBySeries[key] = list
        }
        return list
    }

    // ---- Running times: looked up once per movie and kept per provider login ----

    private fun runtimesFile(provider: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(provider.toByteArray())
            .take(8).joinToString("") { "%02x".format(it) }
        return File(context.filesDir, "movie_channels/runtimes-$hash.json")
    }

    private suspend fun loadRuntimes(provider: String) = runtimesLock.withLock {
        if (runtimesProvider == provider) return@withLock
        runtimes.clear()
        years.clear()
        runtimesProvider = provider
        try {
            val f = runtimesFile(provider)
            if (f.exists()) {
                val o = JSONObject(f.readText())
                for (k in o.keys()) runtimes[k] = o.optInt(k)
            }
        } catch (_: Exception) {
        }
        try {
            val f = yearsFile(provider)
            if (f.exists()) {
                val o = JSONObject(f.readText())
                for (k in o.keys()) o.optJSONArray(k)?.let { a -> years[k] = longArrayOf(a.optLong(0), a.optLong(1)) }
            }
        } catch (_: Exception) {
        }
    }

    private fun yearsFile(provider: String): File = File(runtimesFile(provider).path.replace("runtimes-", "years-"))

    private suspend fun saveRuntimes(provider: String) = runtimesLock.withLock {
        if (runtimesProvider != provider) return@withLock
        details.save()
        try {
            val f = runtimesFile(provider)
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            tmp.writeText(JSONObject(runtimes.filterValues { it >= 0 } as Map<*, *>).toString())
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        } catch (_: Exception) {
        }
        if (years.isNotEmpty()) try {
            val f = yearsFile(provider)
            val o = JSONObject()
            for ((k, v) in years) o.put(k, org.json.JSONArray().put(v[0]).put(v[1]))
            val tmp = File(f.path + ".tmp")
            tmp.writeText(o.toString())
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        } catch (_: Exception) {
        }
    }

    /** Where [t]'s running time and year are kept: an extra provider's by its login hash, so ids never mix. */
    private fun factsKey(t: Title): String = if (t.serverIndex < 0) t.id else "x${t.serverKey}:${t.vodStreamId}"

    private suspend fun prefetchRuntimes(provider: String, titles: List<Title>) = coroutineScope {
        val missing = runtimesLock.withLock { titles.filter { factsKey(it) !in runtimes } }
        if (missing.isEmpty()) return@coroutineScope
        missing.map { t -> async { fetchRuntime(provider, t) } }.awaitAll()
        saveRuntimes(provider)
    }

    /** A movie's running time in seconds, or null when the provider doesn't say. */
    private suspend fun runtime(provider: String, t: Title): Int? {
        val known = runtimesLock.withLock { runtimes[factsKey(t)] }
        val sec = known ?: fetchRuntime(provider, t).also { saveRuntimes(provider) }
        return sec.takeIf { it > 0 }
    }

    /**
     * Asks the provider once. A "don't know" answer is kept as 0 (a running time that turned up
     * later would move the rest of the day's schedule while people were watching it). A failed
     * call is kept as [FAILED] for this run only, so it's asked again after a restart.
     */
    private suspend fun fetchRuntime(provider: String, t: Title): Int {
        val info = network.withPermit {
            if (t.serverIndex < 0) repository.fetchVodInfo(t.vodStreamId) else repository.fetchMergedVodInfo(t.serverIndex, t.vodStreamId)
        }
        // The login changed while asking: the answer may be another provider's. Keep nothing.
        if (repository.movieChannelProvider() != provider) return FAILED
        if (t.serverIndex >= 0 && repository.movieChannelExtraServers().none { it.index == t.serverIndex && it.key == t.serverKey }) return FAILED
        val sec = if (info is Resource.Success) {
            val detail = info.data.info
            MovieChannelSchedule.parseSeconds(detail?.durationSecs) ?: MovieChannelSchedule.parseDuration(detail?.duration) ?: 0
        } else FAILED
        // The release date comes with it: kept for Smart Movie Channels (no extra request). It counts
        // only after the furthest day a schedule could have been shown for (the guide's days, and a
        // started-over channel's next one), so it never changes a day already worked out.
        val learnedDay = today() + MovieChannelGuide.DAY_COUNT
        val year = (info as? Resource.Success)?.data?.info?.releaseDate
            ?.let { MovieFacts.yearFromReleaseDate(it, java.time.LocalDate.ofEpochDay(learnedDay).year) }
        runtimesLock.withLock {
            if (runtimesProvider == provider) {
                runtimes[factsKey(t)] = sec
                if (year != null) years[factsKey(t)] = longArrayOf(year.toLong(), learnedDay)
            }
        }
        // The same answer carries the cast, director and genres Smart Channels match on: kept too, at no extra cost.
        if (t.episodeId == null) {
            val today = today()
            val d = (info as? Resource.Success)?.data?.info?.let { i ->
                MovieDetailsStore.fromInfo(i.actors, i.director, i.genre, i.releaseDate, i.rating, today, java.time.LocalDate.ofEpochDay(today).year)
            } ?: MovieDetailsStore.failed(today)
            details.use(provider)
            details.put(provider, factsKey(t), d)
        }
        return sec
    }

    // ---- Smart Channels (v8.36): rules matched against this device's own catalog ----

    /** Cast, director and genres per movie, kept per login (see [MovieDetailsStore]). */
    private val details by lazy { MovieDetailsStore(File(context.filesDir, "movie_channels")) }
    /** Match lists as read from storage, by login, profile, channel and content: the guide asks on every row. */
    private val matchCache = java.util.concurrent.ConcurrentHashMap<String, List<SmartMatches>>()
    /** One scan-and-save at a time: two can't save different lists for the same day. */
    private val smartLock = Mutex()
    private val learnPermits = Semaphore(LEARN_PARALLEL)
    @Volatile private var smartJob: kotlinx.coroutines.Job? = null
    @Volatile private var smartRanKey: String? = null
    @Volatile private var smartRanAt = 0L
    /** Channels already said to have no matches here (once per content, per run of the app). */
    private val toldEmpty = java.util.Collections.synchronizedSet(HashSet<String>())

    /** A movie a Smart Channel scan looked at. [key] is [SmartRules.movieKey]. */
    data class SmartMovie(
        val key: String,
        val serverIndex: Int,
        val serverKey: String,
        val providerName: String,
        val streamId: Int,
        val name: String,
        val icon: String?,
        val ext: String,
        val year: Int?,
        val rating: Double?,
        /** When the provider added it (seconds), 0 when it doesn't say. */
        val added: Long,
        val is4k: Boolean,
        val verdict: SmartRules.Verdict,
        /** Running time in seconds: null when never looked up, 0 when the provider doesn't say. */
        val runtimeSec: Int? = null,
    )

    /**
     * What a scan found: [matches] one copy per film (main provider and HD first), best first;
     * [excluded] left out of this channel by hand; [pending] might match once looked up; [missing]
     * can't be told (the provider says too little).
     */
    data class SmartScan(
        val matches: List<SmartMovie>,
        val excluded: List<SmartMovie>,
        val pending: Int,
        val missing: Int,
        val toLookUp: List<SmartMovie>,
        val needsPeople: Boolean,
    ) {
        companion object {
            val EMPTY = SmartScan(emptyList(), emptyList(), 0, 0, emptyList(), false)
        }
    }

    /**
     * Every movie of the providers [rules] allow (Kids-safe and US ONLY applied, as on every
     * automatic channel), judged by what's known now. Reads the catalog a page at a time; asks the
     * provider nothing. Cancelling the caller stops it between pages.
     *
     * [keep] drops matching copies before one copy per film is chosen, and [rank] (lower first)
     * picks among the copies left, ahead of the usual main-provider-and-HD order: the Concierge
     * uses them so a film starred, or short enough, on one provider isn't lost to another's copy.
     */
    suspend fun scanSmart(
        rules: SmartRules,
        keep: ((SmartMovie) -> Boolean)? = null,
        rank: ((SmartMovie) -> Int)? = null,
    ): SmartScan = withContext(Dispatchers.IO) {
        val provider = repository.movieChannelProvider() ?: return@withContext SmartScan.EMPTY
        details.use(provider)
        loadRuntimes(provider)
        val learned = runtimesLock.withLock { HashMap(years) }
        val lengths = runtimesLock.withLock { HashMap(runtimes) }
        val currentYear = java.time.LocalDate.ofEpochDay(today()).year
        val us = usOnly
        val genreCache = HashMap<String, Set<String>>()
        fun genresOf(cat: String) = genreCache.getOrPut(cat) {
            MovieGenres.genresOf(cat).map { it.id }.filter { it != MovieGenres.CHRISTMAS && it != "classics" }.toSet()
        }
        val best = HashMap<String, SmartMovie>()
        val unknown = HashMap<String, SmartMovie>()
        val excluded = ArrayList<SmartMovie>()
        var missing = 0
        fun better(a: SmartMovie, b: SmartMovie): Boolean {
            if (rank != null) { val ra = rank(a); val rb = rank(b); if (ra != rb) return ra < rb }
            // The main provider's copy first, then an HD one before 4K.
            return (a.serverIndex < 0 && b.serverIndex >= 0) || (a.serverIndex < 0 == b.serverIndex < 0 && !a.is4k && b.is4k)
        }
        fun judge(key: String, serverIndex: Int, serverKey: String, providerName: String, streamId: Int, name: String,
                  icon: String?, ext: String, ratingRaw: String?, addedRaw: String?, category: String) {
            val d = details.get(key)?.takeUnless { it.failed }
            val catGenres = genresOf(category)
            val year = d?.year ?: learned[key]?.get(0)?.toInt() ?: MovieFacts.yearFromTitle(name, currentYear)
            val rating = MovieFacts.rating10(ratingRaw) ?: d?.rating
            val facts = SmartRules.Facts(
                key = key, title = MovieGenres.withoutLanguageTag(name), providerKey = if (serverIndex < 0) SmartRules.MAIN else serverKey,
                year = year, rating = rating, categoryGenres = catGenres,
                // A category that names a genre is the provider's genre for it: details only matter when it names none,
                // or when a genre is left out (an Action movie may be a horror film too).
                detailGenres = d?.genres?.takeIf { it.isNotEmpty() }
                    ?: if (catGenres.isNotEmpty() && d == null && rules.excludeGenres.isEmpty()) emptySet() else null,
                actors = d?.actorKeys?.takeIf { it.isNotEmpty() }, directors = d?.directorKeys?.takeIf { it.isNotEmpty() },
                detailsChecked = d != null,
            )
            val v = rules.verdict(facts)
            if (v == SmartRules.Verdict.NO) return
            val m = SmartMovie(key, serverIndex, serverKey, providerName, streamId, name.trim(), icon, ext, year, rating,
                addedRaw?.trim()?.toLongOrNull() ?: 0L, MovieGenres.is4k(category), v, lengths[key]?.takeIf { it >= 0 })
            val film = MovieGenres.sameFilmKey(name).ifEmpty { "#$key" }
            when (v) {
                SmartRules.Verdict.MATCH -> if (keep == null || keep(m)) { val held = best[film]; if (held == null || better(m, held)) best[film] = m }
                // Unticked ones show in the preview (to tick again); after DESELECT ALL that can be every match.
                SmartRules.Verdict.EXCLUDED -> if (excluded.size < SmartRules.MAX_UNTICKED_SHOWN) excluded += m
                SmartRules.Verdict.PENDING -> { val held = unknown[film]; if (held == null || better(m, held)) unknown[film] = m }
                SmartRules.Verdict.MISSING -> missing++
                SmartRules.Verdict.NO -> Unit
            }
        }
        if (rules.providers.isEmpty() || SmartRules.MAIN in rules.providers) {
            val cats = repository.getVodCategories().first().associate { it.categoryId to it.categoryName }
            // US ONLY counts only when the provider tags any category US or EN at all (as elsewhere).
            val english = if (us) cats.filterValues { CategoryLanguage.isEnglish(it) }.keys.ifEmpty { null } else null
            var after = 0
            while (true) {
                kotlinx.coroutines.yield()
                val (rows, next) = repository.movieChannelMoviePage(after, SMART_PAGE)
                for (r in rows) {
                    // A category missing from the list (mid-refresh) only matters to genre rules; Kids-safe was applied by id above.
                    val cat = cats[r.categoryId].orEmpty()
                    if (english != null && r.categoryId !in english) continue
                    judge("v${r.streamId}", -1, "", "", r.streamId, r.name, r.streamIcon, r.containerExtension, r.rating, r.added, cat)
                }
                after = next ?: break
            }
        }
        for (s in repository.movieChannelExtraServers()) {
            if (rules.providers.isNotEmpty() && s.key !in rules.providers) continue
            var after = 0
            while (true) {
                kotlinx.coroutines.yield()
                val (rows, next) = repository.movieChannelMergedMoviePage(s.index, after, SMART_PAGE)
                for (r in rows) {
                    val cat = r.categoryName.orEmpty()
                    if (us && !CategoryLanguage.isEnglish(cat)) continue
                    judge(SmartRules.movieKey(s.key, r.streamId), s.index, s.key, s.nickname, r.streamId, r.name, r.streamIcon,
                        r.containerExtension, r.rating, r.added, cat)
                }
                after = next ?: break
            }
        }
        // A film that matched in one copy isn't also waiting to be looked up in another.
        best.keys.forEach { unknown.remove(it) }
        val order = compareByDescending<SmartMovie> { it.rating ?: -1.0 }.thenByDescending { it.year ?: 0 }.thenBy { it.name.lowercase() }
        val toLookUp = unknown.values.sortedWith(compareByDescending<SmartMovie> { it.rating ?: 5.0 }.thenByDescending { it.added }).take(MAX_TO_LOOK_UP)
        // Channels that can't play their unknown movies without details (people, left-out genres) learn them like actor channels.
        SmartScan(best.values.sortedWith(order), excluded.sortedBy { it.name.lowercase() }, unknown.size, missing, toLookUp,
            rules.needsPeople || rules.excludeGenres.isNotEmpty())
    }

    /** How many detail lookups today's allowance has left for this login. */
    private fun lookupsLeft(provider: String, today: Long): Int {
        val held = settings.getString("smartLookups/${CustomChannelStore.hash(provider)}", null)?.split(':')
        val used = if (held?.getOrNull(0)?.toLongOrNull() == today) held.getOrNull(1)?.toIntOrNull() ?: 0 else 0
        return (DAILY_LOOKUPS - used).coerceAtLeast(0)
    }

    /** Takes up to [n] of today's lookups at once (two passes can't both spend the same ones); returns how many. */
    private fun reserveLookups(provider: String, today: Long, n: Int): Int = synchronized(lookupLock) {
        val granted = minOf(n, lookupsLeft(provider, today))
        if (granted > 0) addLookups(provider, today, granted)
        granted
    }

    /** Gives back [n] reserved lookups that weren't made. */
    private fun returnLookups(provider: String, today: Long, n: Int) = synchronized(lookupLock) {
        if (n > 0) addLookups(provider, today, -n)
    }

    private fun addLookups(provider: String, today: Long, n: Int) {
        val key = "smartLookups/${CustomChannelStore.hash(provider)}"
        val used = DAILY_LOOKUPS - lookupsLeft(provider, today)
        settings.edit().putString(key, "$today:${(used + n).coerceAtLeast(0)}").apply()
    }
    private val lookupLock = Any()
    /** Movies being looked up right now (by any pass): another pass skips them. */
    private val lookingUp = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** Lookups left today (the editor says when they've run out). */
    suspend fun smartLookupsLeft(): Int {
        val provider = repository.movieChannelProvider() ?: return 0
        return lookupsLeft(provider, today())
    }

    /**
     * Looks up the details of up to [max] of [scan]'s unknown movies, most promising first: never
     * more than today's allowance, a few at a time beside the schedules' own requests, stopping
     * when the provider keeps failing. A failed one is tried again tomorrow, not now. Returns how
     * many were looked up. [runtimes]: a movie whose details are known but whose running time
     * isn't kept is looked up too (the Concierge's running-time filter needs it); one whose running
     * time already failed this run isn't asked again until the app restarts, like the schedules.
     */
    suspend fun learnSmart(scan: SmartScan, max: Int, runtimes: Boolean = false): Int = withContext(Dispatchers.IO) {
        val provider = repository.movieChannelProvider() ?: return@withContext 0
        details.use(provider)
        loadRuntimes(provider)
        val today = today()
        if (max <= 0 || lookupsLeft(provider, today) <= 0) return@withContext 0
        // Asked already (known, "don't know" or failed this run): not asked again.
        val timed = if (runtimes) runtimesLock.withLock { this@MovieChannels.runtimes.keys.toHashSet() } else emptySet()
        val todo = scan.toLookUp.asSequence()
            .filter { (details.needsLookup(it.key, today) || (runtimes && it.key !in timed)) && lookingUp.add(it.key) }.take(max).toList()
        val allowed = reserveLookups(provider, today, todo.size)
        // Over the allowance (another pass took some meanwhile): the rest are let go for later.
        todo.drop(allowed).forEach { lookingUp.remove(it.key) }
        val mine = todo.take(allowed)
        if (mine.isEmpty()) return@withContext 0
        var done = 0
        var failedInARow = 0
        try {
            for (chunk in mine.chunked(LEARN_PARALLEL * 2)) {
                if (failedInARow >= MAX_FAILURES_IN_A_ROW) break
                kotlinx.coroutines.yield()
                val ok = coroutineScope {
                    chunk.map { m ->
                        async {
                            learnPermits.withPermit {
                                val t = Title(CustomChannel.Companion.Entry.Movie(m.streamId, m.serverIndex).sortKey, m.name, m.icon, m.ext, null,
                                    vodStreamId = m.streamId, serverIndex = m.serverIndex, serverKey = m.serverKey)
                                fetchRuntime(provider, t) != FAILED
                            }
                        }
                    }.awaitAll()
                }
                done += ok.size
                failedInARow = if (ok.any { it }) 0 else failedInARow + ok.size
                if (repository.movieChannelProvider() != provider) break
            }
        } finally {
            returnLookups(provider, today, allowed - done)
            mine.forEach { lookingUp.remove(it.key) }
            saveRuntimes(provider)
        }
        done
    }

    /** People whose names have every word of [query], from movies looked up so far (actors or directors). */
    suspend fun searchPeople(query: String, actors: Boolean, limit: Int = 60): List<MovieDetailsStore.NameCount> = withContext(Dispatchers.IO) {
        val provider = repository.movieChannelProvider() ?: return@withContext emptyList()
        details.use(provider)
        details.searchNames(query, actors, limit)
    }

    /**
     * The cast of each of [keys] ([SmartRules.movieKey]) as already looked up on this login; a movie
     * not looked up yet is missing from the answer. Asks the provider nothing.
     */
    suspend fun castOf(keys: Collection<String>): Map<String, List<String>> = withContext(Dispatchers.IO) {
        val provider = repository.movieChannelProvider() ?: return@withContext emptyMap()
        details.use(provider)
        keys.mapNotNull { k -> details.get(k)?.takeUnless { it.failed }?.let { k to it.actors } }.toMap()
    }

    /** Whether [nameKey] is known as an actor or a director (null: not seen yet). */
    suspend fun personRole(nameKey: String): MovieDetailsStore.Role? = withContext(Dispatchers.IO) {
        val provider = repository.movieChannelProvider() ?: return@withContext null
        details.use(provider)
        details.roleOf(nameKey)
    }

    /** How many movies' details are known on this login (the editor's "checked so far"). */
    suspend fun detailsKnown(): Int = withContext(Dispatchers.IO) {
        val provider = repository.movieChannelProvider() ?: return@withContext 0
        details.use(provider)
        details.size()
    }

    private fun matchKey(provider: String, profile: String, def: CustomChannel) = "${CustomChannelStore.hash(provider)}|$profile|${def.id}|${def.contentKey}"

    /** [def]'s match lists as saved (read once, then from memory). */
    private fun heldMatches(def: CustomChannel, provider: String, profile: String): List<SmartMatches> =
        matchCache.getOrPut(matchKey(provider, profile, def)) { customStore.smartMatches(provider, profile, def) }

    /** [def]'s matches as last saved here: counts for the channel list. Null before any were worked out. */
    suspend fun smartStatus(def: CustomChannel): SmartMatches? = withContext(Dispatchers.IO) {
        val provider = repository.movieChannelProvider() ?: return@withContext null
        heldMatches(def, provider, repository.movieChannelProfile()).lastOrNull()
    }

    /**
     * Saves [scan] as [def]'s matches. A channel with none counting today (new, edited, or nothing
     * matched yet) gets them from today; otherwise from tomorrow, so today's schedule (what may be
     * playing now) stays as it is. The same movies again only update the counts.
     */
    private suspend fun keepMatches(def: CustomChannel, scan: SmartScan, provider: String, profile: String): SmartMatches {
        val today = today()
        var versions = customStore.smartMatches(provider, profile, def)
        // Picked by hand: ticked movies join today's list at once (ticking is the viewer's own choice),
        // even when today's list was capped before they were ticked.
        if (def.rules?.picked != null) SmartMatches.on(versions, today)?.let { on ->
            val held = on.keys.toHashSet()
            val add = scan.matches.map { it.key }.filter { it !in held }
            if (add.isNotEmpty()) {
                customStore.saveSmartMatches(provider, profile, def, on.copy(keys = (add + on.keys).take(SmartMatches.MAX_KEYS)), today)
                versions = customStore.smartMatches(provider, profile, def)
            }
        }
        // Unticked matches are kept too (they're filtered out when it plays), so ticking one plays it at once.
        val keys = (scan.matches.asSequence() + scan.excluded.asSequence()).take(SmartMatches.MAX_KEYS).map { it.key }.toList()
        val latest = versions.lastOrNull()
        val counting = SmartMatches.on(versions, today)
        val now = System.currentTimeMillis()
        val next = when {
            latest != null && latest.keys == keys -> latest.copy(total = scan.matches.size, pending = scan.pending, missing = scan.missing, checkedAt = now)
            else -> SmartMatches(if (counting == null || counting.keys.isEmpty()) today else today + 1, def.contentKey, keys,
                scan.matches.size, scan.pending, scan.missing, now)
        }
        customStore.saveSmartMatches(provider, profile, def, next, today)
        matchCache.remove(matchKey(provider, profile, def))
        return next
    }

    /**
     * The films [def] plays on [day]: its match list counting that day, without the movies left
     * out of it by hand, found in the catalog now (gone or Kids-safe-hidden ones are simply not
     * there; an extra provider's only while that provider is set up). A channel with no list yet
     * (just received from another device) has one worked out now, from what's known.
     */
    private suspend fun smartFilms(def: CustomChannel, rules: SmartRules, provider: String, profile: String, day: Long,
                                   servers: List<XtreamRepository.MovieChannelServer>): List<PoolFilm> {
        var versions = heldMatches(def, provider, profile)
        if (versions.isEmpty() && !rules.unsupported) {
            smartLock.withLock {
                versions = customStore.smartMatches(provider, profile, def)
                if (versions.isEmpty()) {
                    keepMatches(def, scanSmart(rules), provider, profile)
                    versions = heldMatches(def, provider, profile)
                    refreshSmartSoon(force = true)
                }
            }
        }
        val list = SmartMatches.on(versions, day) ?: return emptyList()
        val out = rules.excluded.toHashSet()
        val picked = rules.picked?.toHashSet()
        val keys = list.keys.filter { it !in out && (picked == null || it in picked) }
        val found = HashMap<String, PoolFilm>()
        // US ONLY applies at once, even to a list saved before it was switched on (as in the scan).
        val us = usOnly
        val english = if (us) repository.getVodCategories().first().filter { CategoryLanguage.isEnglish(it.categoryName) }
            .map { it.categoryId }.toHashSet().ifEmpty { null } else null
        repository.movieChannelMoviesByIds(keys.filter { it.startsWith("v") }.mapNotNull { it.drop(1).toIntOrNull() })
            .filter { english == null || it.categoryId in english }
            .forEach { found["v${it.streamId}"] = film(it) }
        for ((serverKey, group) in keys.filter { it.startsWith("x") && ':' in it }.groupBy { it.substring(1, it.indexOf(':')) }) {
            val server = servers.firstOrNull { it.key == serverKey } ?: continue
            repository.movieChannelMergedMoviesByIds(server.index, group.mapNotNull { it.substringAfter(':').toIntOrNull() })
                .filter { !us || CategoryLanguage.isEnglish(it.categoryName.orEmpty()) }
                .forEach { found[SmartRules.movieKey(serverKey, it.streamId)] = film(it, serverKey) }
        }
        return keys.mapNotNull { found[it] }
    }

    /**
     * Saves a Smart Channel the editor made (or changed): the channel, then its matches from the
     * scan the editor showed, so it plays at once. Null when there's no login to keep it under.
     */
    suspend fun saveSmart(def: CustomChannel, scan: SmartScan?): CustomChannel? {
        val saved = saveCustom(def) ?: return null
        val provider = repository.movieChannelProvider() ?: return saved
        if (scan != null && saved.rules != null) withContext(Dispatchers.IO) {
            smartLock.withLock { keepMatches(saved, scan, provider, repository.movieChannelProfile()) }
        }
        forgetCustomLineups(today())
        _generation.value++
        refreshSmartSoon(force = true)
        return saved
    }

    /**
     * Brings every Smart Channel's matches up to date in the background: looks up a bounded number
     * of unknown movies (for actor and director channels, or when only a few are unknown), then
     * saves the new list. Runs after a catalog refresh and when Movie Channels or My Channels open,
     * at most every half hour unless the catalog, login, profile or filters changed.
     */
    fun refreshSmartSoon(force: Boolean = false) {
        synchronized(smartLaunch) {
            if (smartJob?.isActive == true) {
                // Asked again mid-pass (a refresh or a save landed): one more pass follows this one.
                if (force) smartAgain = true
                return
            }
            smartJob = refreshScope.launch {
                var forced = force
                while (true) {
                    try {
                        refreshAllSmart(forced)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                    }
                    synchronized(smartLaunch) {
                        if (!smartAgain) { smartJob = null; return@launch }
                        smartAgain = false
                    }
                    forced = true
                }
            }
        }
    }
    private val smartLaunch = Any()
    @Volatile private var smartAgain = false

    /** Whether a background pass is running (tests wait for it). */
    internal fun refreshSmartRunning(): Boolean = smartJob?.isActive == true

    /** Tests: drop the line-ups worked out from the catalog, as a refresh does. */
    internal suspend fun forgetCatalogForTest() = forgetCatalog()

    private suspend fun refreshAllSmart(force: Boolean) {
        val provider = repository.movieChannelProvider() ?: return
        val profile = repository.movieChannelProfile()
        val runKey = "$provider|$profile|$catalogGen|$usOnly|${repository.movieChannelKidsSafe()}"
        if (!force && smartRanKey == runKey && System.currentTimeMillis() - smartRanAt < SMART_EVERY_MS) return
        // Switched-off ones too: one saved off because nothing matched says when something does.
        val smart = customDefinitions().filter { it.rules?.unsupported == false }
        if (smart.isEmpty()) return
        var changed = false
        for (def in smart) {
            val rules = def.rules ?: continue
            if (repository.movieChannelProvider() != provider) return
            var scan = scanSmart(rules)
            // Bounded by the pass and the daily allowance, however many are waiting.
            if (scan.pending > 0) {
                if (learnSmart(scan, BACKGROUND_LOOKUPS) > 0) scan = scanSmart(rules)
            }
            val before = customStore.smartMatches(provider, profile, def).lastOrNull()
            val kept = smartLock.withLock { keepMatches(def, scan, provider, profile) }
            if (before?.keys != kept.keys) changed = true
            if (!def.enabled) {
                if ((before?.total ?: 0) == 0 && kept.total > 0)
                    _refreshed.tryEmit("\u201c${def.name}\u201d now has %,d movies. Switch it on in My Channels.".format(kept.total))
                continue
            }
            if (kept.total == 0 && scan.excluded.isEmpty() && toldEmpty.add(matchKey(provider, profile, def))) {
                _refreshed.tryEmit(if (scan.pending > 0) "“${def.name}”: no movies match yet. MKTV is still checking ${"%,d".format(scan.pending)} movies."
                    else "“${def.name}”: no movies on this device match its rules. Edit it to widen them.")
            }
        }
        smartRanKey = runKey
        smartRanAt = System.currentTimeMillis()
        if (changed) _generation.value++
    }


    companion object {
        const val EXTRA_CHANNEL = "movie_channel"
        const val EXTRA_SLOT_START = "movie_channel_slot_start"
        const val EXTRA_SLOT_END = "movie_channel_slot_end"
        /** The title the player was tuned to (a Bundle, no URL): what Not Interested acts on. */
        const val EXTRA_TITLE = "movie_channel_title"

        fun titleBundle(t: Title): android.os.Bundle = android.os.Bundle().apply {
            putString("id", t.id); putString("name", t.name); putString("ext", t.ext)
            putInt("runtime", t.runtimeSec ?: -1); putInt("vod", t.vodStreamId)
            putString("episode", t.episodeId); putString("series", t.seriesName)
            putInt("server", t.serverIndex); putString("serverKey", t.serverKey)
        }

        fun titleOf(b: android.os.Bundle?): Title? {
            val id = b?.getString("id") ?: return null
            return Title(id, b.getString("name") ?: return null, null, b.getString("ext") ?: "",
                b.getInt("runtime", -1).takeIf { it > 0 }, b.getInt("vod", -1), b.getString("episode"), b.getString("series"),
                b.getInt("server", -1), b.getString("serverKey").orEmpty())
        }
        /** Set when the player changes channel itself: no controls pop up, so Up/Down keeps surfing. */
        const val EXTRA_ZAP = "movie_channel_zap"
        /** A sleep timer's bedtime (wall clock), carried to the next title's player. */
        const val EXTRA_SLEEP_AT = "movie_channel_sleep_at"
        /** A schedule change ([Shift]) the player saves once its title starts playing. */
        const val EXTRA_SHIFT_DELAY = "movie_channel_shift_delay"
        const val EXTRA_SHIFT_SEQ = "movie_channel_shift_seq"
        const val EXTRA_SHIFT_SCOPE = "movie_channel_shift_scope"
        /** How far a channel's schedule can be moved either way (a week): beyond that it's back on schedule. */
        const val MAX_SHIFT_MS = 7 * 24 * 3600_000L
        private const val SEQ_PREFIX = "shiftseq/"
        /** The genre tab the channel was picked from: Up/Down in the player stays inside it. */
        const val EXTRA_TAB = "movie_channel_tab"
        const val MARATHON_EPISODES = 6

        /** The genre tabs [channels] has, in order: one per genre channel. */
        /** The message after a refresh: "Refreshed: 12,345 movies · 2,000 series". */
        fun refreshMessage(movies: String, series: String): String = "Refreshed: $movies · $series"

        /** One line per extra provider: what downloaded and what didn't. Empty with none. */
        fun extrasMessage(r: XtreamRepository.ExtraCatalogResult): String =
            (r.movies.keys + r.series.keys + r.failed.keys).distinct().joinToString("\n") { name ->
                val parts = listOfNotNull(
                    r.movies[name]?.let { "%,d movies".format(it) },
                    r.series[name]?.let { "%,d series".format(it) },
                    r.failed[name],
                )
                "$name: " + parts.joinToString(" · ")
            }

        fun tabs(channels: List<Channel>): List<MovieGenres.Genre> =
            (if (channels.any { it.kind == Kind.CUSTOM }) listOf(MY_CHANNELS_TAB) else emptyList()) +
                (if (channels.any { it.kind == Kind.DECADE }) listOf(DECADES_TAB) else emptyList()) +
                channels.filter { it.kind == Kind.GENRE }.mapNotNull { MovieGenres.byId(it.categoryId) }.distinctBy { it.id }

        /** The Decades tab: the decade channels switched on. */
        const val DECADES_TAB_ID = "decades"
        val DECADES_TAB = MovieGenres.Genre(DECADES_TAB_ID, "Decades", Regex("(?!)"))
        /** The decade channels on offer, in the order they're numbered. */
        val DECADES = listOf(1980, 1990, 2000, 2010, 2020)

        fun decadeName(decade: Int): String = if (decade < 2000) "${decade % 100}s Movies" else "${decade}s Movies"

        /**
         * Whether Smart Movie Channels' preferences choose what [channel] plays: regular movie and
         * genre channels and decade channels. Not series, My Channels (they opt in themselves),
         * Christmas, Christmas Classics or any other hand-curated rotation.
         */
        fun usesPreferences(channel: Channel): Boolean = when (channel.kind) {
            Kind.SERIES, Kind.CUSTOM -> false
            Kind.DECADE -> true
            Kind.GENRE -> channel.categoryId != MovieGenres.CHRISTMAS && channel.classicGroup < 0 && channel.rotations <= 1
            Kind.MOVIES -> MovieGenres.byId(MovieGenres.CHRISTMAS)?.category?.containsMatchIn(channel.name) != true
        }

        /** The My Channels tab: the user's own channels, first after All. */
        const val MY_CHANNELS = "mine"
        val MY_CHANNELS_TAB = MovieGenres.Genre(MY_CHANNELS, "My Channels", Regex("(?!)"))

        /** My Channels' channel list starts at a thousand (see [CustomChannel.firstNumber]). */
        fun customChannels(defs: List<CustomChannel>, builtInCount: Int): List<Channel> {
            val first = CustomChannel.firstNumber(builtInCount)
            return defs.mapIndexed { i, d -> Channel(d.id, first + i, d.name, Kind.CUSTOM, "", emptyList(), custom = d) }
        }

        /**
         * Whether [channel] shows under genre tab [tabId] (null: All): the genre channel itself, and
         * every movie or series category whose name says that genre.
         */
        fun inTab(channel: Channel, tabId: String?): Boolean {
            if (tabId == null) return true
            // My Channels only under its own tab, whatever their names say.
            if (tabId == MY_CHANNELS || channel.kind == Kind.CUSTOM) return tabId == MY_CHANNELS && channel.kind == Kind.CUSTOM
            if (tabId == DECADES_TAB_ID || channel.kind == Kind.DECADE) return tabId == DECADES_TAB_ID && channel.kind == Kind.DECADE
            if (channel.kind == Kind.GENRE) return channel.categoryId == tabId
            return MovieGenres.byId(tabId)?.category?.containsMatchIn(channel.name) == true
        }

        /**
         * Where sister channel [rotation] of [rotations] starts in a line-up whose titles run
         * [secs] long: the title that begins nearest [rotation] / [rotations] of the way through
         * one pass, by time. Each sister then plays the same loop that much later, so two show the
         * same film at once only when that film is longer than the gap between them.
         */
        fun rotationStart(secs: List<Int>, rotation: Int, rotations: Int): Int {
            if (rotations <= 1 || rotation <= 0 || secs.size < 2) return 0
            val total = secs.sumOf { it.toLong() }
            val target = total * rotation / rotations
            var start = 0L
            var best = 1
            var bestGap = Long.MAX_VALUE
            for (i in secs.indices) {
                if (i > 0 && kotlin.math.abs(start - target) < bestGap) {
                    best = i
                    bestGap = kotlin.math.abs(start - target)
                }
                start += secs[i]
            }
            return best
        }

        /** [order] starting at index [shift] and wrapping round. */
        fun <T> rotated(order: List<T>, shift: Int): List<T> {
            if (order.isEmpty()) return order
            val s = shift.mod(order.size)
            return order.drop(s) + order.take(s)
        }

        /** [channels] under tab [tabId]; every channel when that tab is gone or has none. */
        fun channelsInTab(channels: List<Channel>, tabId: String?): List<Channel> =
            channels.filter { inTab(it, tabId) }.ifEmpty { channels }
        const val PREFS = "movie_channels"
        private const val KEY_US_ONLY = "us_only"
        private const val HOLIDAY_CHECK_MS = 10 * 60_000L
        private const val PREFETCH = 14
        /** Most rows read to find the provider's popular films. */
        private const val POPULAR_LIMIT = 5000
        /** Most titles one decade channel's lookup reads. */
        private const val DECADE_QUERY_LIMIT = 4000
        /** A decade channel needs at least this many films (about two days' worth). */
        const val MIN_DECADE_FILMS = 20
        /** Decade channels sit 900 above My Channels' numbers (1901 = 80s), whatever is switched on. */
        private const val DECADE_NUMBER_OFFSET = 900
        /** A custom channel's films at most (whole categories can be huge): enough for weeks without a repeat. */
        private const val MAX_POOL = 5000
        private const val MATCH_LIMIT = 300
        private const val MAX_DAY_TITLES = 400
        /** A custom channel works out at most this many missed days for real (older ones are estimated). */
        private const val MAX_CATCH_UP_DAYS = 7L
        private const val MAX_REQUESTS = 6
        private const val MAX_LINEUPS = 160
        private const val MAX_SERIES_CACHED = 200
        private const val ROOST_GENRE_MOVIES = 8000
        /** While the main provider's Roost library loads the first time: how often the channels so far are listed. */
        private const val LIST_AGAIN_MS = 30_000L
        private const val LAST_MINUTE_MS = 60_000L
        private const val FAILED = -1
        /** Smart Channels: rows read per catalog page, and how many detail lookups run at once (of [MAX_REQUESTS]). */
        private const val SMART_PAGE = 2000
        private const val LEARN_PARALLEL = 3
        /** Detail lookups per provider and day, at most, across every Smart Channel and preview. */
        const val DAILY_LOOKUPS = 1500
        /** Lookups one background pass makes for one channel. */
        private const val BACKGROUND_LOOKUPS = 150
        /** A pass stops after this many lookups fail in a row (the provider is down or refusing). */
        private const val MAX_FAILURES_IN_A_ROW = 8
        /** Background passes at most this often unless the catalog changed. */
        private const val SMART_EVERY_MS = 30 * 60_000L
        /** Unknowns kept to look up, most promising first. */
        private const val MAX_TO_LOOK_UP = 3000
        /** A pick that took longer than this (loading a schedule) is worked out again. */
        private const val FRESH_MS = 1_000L
    }
}
