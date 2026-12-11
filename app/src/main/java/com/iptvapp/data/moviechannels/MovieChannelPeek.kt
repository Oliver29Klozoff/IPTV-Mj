package com.iptvapp.data.moviechannels

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Movie Channels Quick Peek: the mini guide over a Movie Channel in the player. What it lists, what
 * a row shows, and which row a pick tunes. Nothing here touches the player or views; what's on
 * comes from [MovieChannels.airing], the one schedule engine.
 *
 * Rows are keyed by [MovieChannels.Channel.key] ("g:action", "v:10", "s:20"), never by a movie or
 * stream id: a channel plays many titles, and none of them is the channel.
 */
object MovieChannelPeek {

    /** One list to browse: every channel ([id] null), or a genre tab ([MovieGenres.Genre.id]). */
    data class Tab(val id: String?, val label: String)

    /** All channels first, then one tab per genre channel, as the Movie Channels screen has them. */
    fun tabs(channels: List<MovieChannels.Channel>): List<Tab> =
        listOf(Tab(null, ALL_LABEL)) + MovieChannels.tabs(channels).map { Tab(it.id, it.name) }

    /**
     * The tab to open on. [remembered] (the tab browsed last time it was open) when it still exists;
     * otherwise the tab CH +/- walks ([playerTab]) when the playing channel is in it, as the player's
     * own channel change decides; otherwise All.
     */
    fun startTab(
        tabs: List<Tab>,
        channels: List<MovieChannels.Channel>,
        remembered: Tab?,
        playerTab: String?,
        playingKey: String?,
    ): Int {
        if (tabs.isEmpty()) return 0
        if (remembered != null) tabs.indexOfFirst { it.id == remembered.id }.takeIf { it >= 0 }?.let { return it }
        val i = tabs.indexOfFirst { it.id == playerTab }
        if (i < 0) return 0
        return if (MovieChannels.channelsInTab(channels, playerTab).any { it.key == playingKey }) i else 0
    }

    /** The channels under [tab], in channel-number order (every channel when the tab has none). */
    fun rows(channels: List<MovieChannels.Channel>, tab: Tab): List<MovieChannels.Channel> =
        MovieChannels.channelsInTab(channels, tab.id)

    /**
     * Where focus lands: the first of [prefer] (channel keys, most wanted first) that's listed, else
     * the top. Opening prefers the playing channel; a tab change, the row highlighted.
     */
    fun focusIndex(rows: List<MovieChannels.Channel>, vararg prefer: String?): Int {
        if (rows.isEmpty()) return -1
        for (k in prefer) {
            if (k == null) continue
            rows.indexOfFirst { it.key == k }.takeIf { it >= 0 }?.let { return it }
        }
        return 0
    }

    /** A title as the guide names it: "Series · S1 E2 · Pilot" for an episode, the film's name otherwise. */
    fun titleOf(t: MovieChannels.Title): String = t.seriesName?.let { "$it · ${t.name}" } ?: t.name

    data class Show(val title: String, val startMs: Long, val endMs: Long)

    data class NowNext(val now: Show, val next: Show?)

    fun nowNext(airing: MovieChannels.Airing): NowNext = NowNext(
        Show(titleOf(airing.now.item), airing.now.startMs, airing.now.endMs),
        airing.next?.let { Show(titleOf(it.item), it.startMs, it.endMs) },
    )

    /** What a row has: what's on, or nothing to show (looked at [atMs]). */
    sealed class Entry {
        data class On(val shows: NowNext) : Entry()
        data class Unavailable(val atMs: Long) : Entry()
    }

    /**
     * True when [entry] needs asking for again: its title has ended (the schedule has moved on, a
     * new day may have started at 5 a.m.), or it had nothing [RETRY_UNAVAILABLE_MS] ago.
     */
    fun stale(entry: Entry, nowMs: Long): Boolean = when (entry) {
        is Entry.On -> nowMs >= entry.shows.now.endMs
        is Entry.Unavailable -> nowMs - entry.atMs >= RETRY_UNAVAILABLE_MS
    }

    /** The rows on screen plus [pad] either side: the only ones whose schedule is asked for. */
    fun window(size: Int, first: Int, last: Int, pad: Int): IntRange {
        if (size <= 0 || first < 0 || last < first) return IntRange.EMPTY
        return (first - pad).coerceAtLeast(0)..(last + pad).coerceAtMost(size - 1)
    }

    /** What TalkBack reads for a row. */
    fun describe(channel: MovieChannels.Channel, entry: Entry?, playing: Boolean, nowMs: Long): String {
        val parts = ArrayList<String>(5)
        parts += "Channel ${channel.number}, ${channel.name}"
        if (playing) parts += "playing now"
        when (entry) {
            is Entry.On -> {
                parts += "On now: ${entry.shows.now.title}"
                parts += com.iptvapp.util.QuickPeek.remainingLabel(com.iptvapp.util.QuickPeek.minutesLeft(entry.shows.now.endMs, nowMs))
                entry.shows.next?.let { parts += "Next: ${it.title}" }
            }
            is Entry.Unavailable -> parts += "Nothing to show right now"
            null -> parts += "Loading what's on"
        }
        return parts.joinToString(", ")
    }

    /**
     * RecyclerView ids for channel keys: one number per key for as long as the panel lives, so a
     * row keeps its id when a tab change or a refresh moves it.
     */
    class StableIds {
        private val ids = HashMap<String, Long>()
        fun of(key: String): Long = ids.getOrPut(key) { ids.size.toLong() + 1 }
    }

    /**
     * The playing channel, the highlighted row and the one pick on its way to the player. Moving
     * the highlight never tunes. A pick of the playing channel just closes; a second pick while
     * the first is still tuning does nothing.
     */
    class Selection(val playing: String?) {
        var highlighted: String? = null
            private set
        var pending: String? = null
            private set

        sealed class Decision {
            object Close : Decision()
            object Ignore : Decision()
            data class Tune(val key: String) : Decision()
        }

        fun highlight(key: String?) { highlighted = key }

        fun select(key: String): Decision {
            if (pending != null) return Decision.Ignore
            if (key == playing) return Decision.Close
            pending = key
            return Decision.Tune(key)
        }

        /** The pick didn't reach a new player (nothing on, cancelled, or another change was under way). */
        fun clearPending() { pending = null }
    }

    const val ALL_LABEL = "All channels"
    /** A channel with nothing to show is asked again after this long, not on every scroll. */
    const val RETRY_UNAVAILABLE_MS = 5 * 60_000L
}

/**
 * Loads what's on for the rows on screen, a few at a time. Each answer comes from
 * [MovieChannels.airing] (its line-up cache first; a line-up not built yet asks the provider for
 * running times, behind MovieChannels' own request limit).
 *
 * - At most [maxConcurrent] channels load at once, and a channel already loading isn't asked twice.
 * - [cancel] (tab change, close) cancels what is loading; an answer that still arrives afterwards
 *   is thrown away, so a row never shows a schedule from a list it has left.
 * - A channel with nothing to show is remembered as such for [MovieChannelPeek.RETRY_UNAVAILABLE_MS].
 *
 * Main-thread only: [scope] is the player's lifecycle scope, so a destroyed screen gets nothing.
 */
class MovieChannelAiringLoader(
    private val scope: CoroutineScope,
    private val fetch: suspend (MovieChannels.Channel) -> MovieChannels.Airing?,
    private val clock: () -> Long = System::currentTimeMillis,
    maxConcurrent: Int = MAX_CONCURRENT,
    private val cacheLimit: Int = CACHE_LIMIT,
) {
    private val permits = Semaphore(maxConcurrent)
    private val cache = HashMap<MovieChannels.Channel, MovieChannelPeek.Entry>()
    private val loading = HashMap<MovieChannels.Channel, Job>()
    private var generation = 0
    /** The rows last asked for (the window around the screen). */
    private var window: Set<MovieChannels.Channel> = emptySet()

    fun entry(channel: MovieChannels.Channel): MovieChannelPeek.Entry? = cache[channel]

    /** Channels asked for and not answered yet. */
    val inFlight: Int get() = loading.size

    /** Drops [channels]' answers that have gone [MovieChannelPeek.stale]; true when any did. */
    fun dropStale(channels: List<MovieChannels.Channel>): Boolean {
        val now = clock()
        var dropped = false
        for (c in channels) {
            val e = cache[c] ?: continue
            if (MovieChannelPeek.stale(e, now)) { cache.remove(c); dropped = true }
        }
        return dropped
    }

    /**
     * Asks for each of [channels] with no current answer, in order; [onLoaded] runs for each answer
     * kept. [channels] is the whole window wanted now: anything still loading for a row outside it
     * (scrolled away) is cancelled, so the rows on screen aren't kept waiting behind it.
     */
    fun request(channels: List<MovieChannels.Channel>, onLoaded: (MovieChannels.Channel) -> Unit) {
        val wanted = channels.toHashSet()
        window = wanted
        loading.keys.filter { it !in wanted }.forEach { loading.remove(it)?.cancel() }
        val now = clock()
        val gen = generation
        for (c in channels) {
            val held = cache[c]
            if (held != null && !MovieChannelPeek.stale(held, now)) continue
            if (loading[c]?.isActive == true) continue
            loading[c] = scope.launch {
                val airing = try {
                    permits.withPermit { if (gen == generation) fetch(c) else null }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (gen != generation) return@launch
                // Only this request's entry: a newer one for the same row may have replaced it.
                if (loading[c] === coroutineContext[Job]) loading.remove(c)
                // Too many kept: drop the rows away from the screen, never the ones on it.
                if (cache.size >= cacheLimit) cache.keys.retainAll(window)
                cache[c] = airing?.let { MovieChannelPeek.Entry.On(MovieChannelPeek.nowNext(it)) }
                    ?: MovieChannelPeek.Entry.Unavailable(clock())
                onLoaded(c)
            }
        }
    }

    /** Stops what is loading; answers arriving later are not kept. What's already loaded stays. */
    fun cancel() {
        generation++
        loading.values.forEach { it.cancel() }
        loading.clear()
    }

    /** [cancel], and forgets every answer (closed, or the catalog was refreshed). */
    fun forget() {
        cancel()
        cache.clear()
    }

    companion object {
        const val MAX_CONCURRENT = 2
        private const val CACHE_LIMIT = 400
    }
}
