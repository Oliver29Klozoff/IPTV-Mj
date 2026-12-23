package com.iptvapp.data.watch

import androidx.room.withTransaction
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.handoff.AppHandoffCatalog
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest

/** Whose progress this is and what time it is. Tests give each simulated device its own. */
interface WatchOwner {
    suspend fun profileId(): String

    /** The account in each provider slot now ("address\nuser"): -1 is the main provider. */
    suspend fun accounts(): Map<Int, String>
    fun deviceId(): String
    fun now(): Long = System.currentTimeMillis()

    /** The episode of a series to carry on with changed (the TV home screen's Watch Next). */
    suspend fun carryOnWith(seriesId: Int, season: Int, episode: Int) {}
}

class PrefsWatchOwner(private val prefs: PreferencesManager) : WatchOwner {
    override suspend fun profileId() = prefs.activeProfileId.first()
    override suspend fun accounts(): Map<Int, String> {
        val main = prefs.credentials.first()
        return mapOf(-1 to AppHandoffCatalog.identity(main.serverUrl, main.username)) +
            prefs.getExtraServersWithNick().mapIndexedNotNull { i, s ->
                val url = s.getOrNull(0).orEmpty()
                if (url.isBlank()) null else i to AppHandoffCatalog.identity(url, s.getOrNull(1).orEmpty())
            }
    }
    override fun deviceId() = prefs.watchDeviceId()
    override suspend fun carryOnWith(seriesId: Int, season: Int, episode: Int) {
        runCatching { prefs.rememberLauncherEpisode(prefs.credentials.first(), seriesId, season, episode) }
    }
}

sealed class WatchTarget {
    /** [server] -1 is the main provider. */
    data class Movie(val server: Int, val id: Int) : WatchTarget()

    /** Episodes keep progress on the main provider only. */
    data class Episode(val seriesId: Int, val season: Int, val episode: Int) : WatchTarget()
    data class Series(val seriesId: Int) : WatchTarget()
}

/** What this device knew about a title, for one profile, when a viewing began. */
data class WatchBase(val profileId: String, val key: WatchKey, val state: WatchState)

/**
 * The only writer of watch progress. Each change updates the title's [WatchState] and, for the
 * profile watching now, the row the app reads, in one transaction.
 */
class WatchStore(private val db: IptvDatabase, val owner: WatchOwner) {
    constructor(db: IptvDatabase, prefs: PreferencesManager) : this(db, PrefsWatchOwner(prefs))

    private val dao get() = db.watchStateDao()

    // ── This device's own viewing and choices ────────────────────────────────────

    suspend fun begin(target: WatchTarget): WatchBase = lock.withLock {
        val profile = owner.profileId()
        val accounts = owner.accounts()
        val key = keyOf(target, accounts)
        val state = load(profile, key, accounts, active = true)
        // Watching an episode also outlives an earlier removal of its series from the row.
        val series = if (key.kind == WatchKind.EPISODE) load(profile, key.copy(kind = WatchKind.SERIES, season = 0, episode = 0), accounts, true).hiddenStamp else 0L
        WatchBase(profile, key, if (series > state.hiddenStamp) state.copy(hiddenStamp = series) else state)
    }

    /**
     * Saves a viewing that began at [base] and was at [positionMs] at [atMs]. If a newer choice was
     * made meanwhile it stays. If the profile was switched meanwhile, it is kept for the profile
     * that was watching and shown when that profile is back. Returns the base for carrying on.
     */
    suspend fun saveViewing(base: WatchBase, positionMs: Long, durationMs: Long, atMs: Long): WatchBase {
        val mine = WatchMerge.viewed(base.state, positionMs, durationMs, atMs, owner.deviceId())
            .let { if (base.key.kind == WatchKind.EPISODE) it.copy(hiddenStamp = 0L) else it }
        change(base.profileId, base.key) { WatchMerge.merge(it, mine) }
        if (base.key.kind == WatchKind.EPISODE) owner.carryOnWith(base.key.id, base.key.season, base.key.episode)
        return base.copy(state = mine)
    }

    /** Clear progress / mark unwatched. Only this title: other episodes keep theirs. */
    suspend fun clear(target: WatchTarget) = choose(target) { WatchMerge.cleared(it, owner.now(), owner.deviceId()) }

    /** Remove from Continue Watching. The place is kept. */
    suspend fun removeFromRow(target: WatchTarget) = choose(target) { s ->
        val newest = (target as? WatchTarget.Series)?.let { dao.newestEpisode(owner.profileId(), keyOf(it, owner.accounts()).provider, it.seriesId) } ?: 0L
        WatchMerge.removed(if (newest > s.stamp) s.copy(stamp = newest) else s, owner.now()).copy(stamp = s.stamp)
    }

    private suspend fun choose(target: WatchTarget, how: suspend (WatchState) -> WatchState) =
        change(owner.profileId(), keyOf(target, owner.accounts()), how)

    private suspend fun change(profile: String, key: WatchKey, how: suspend (WatchState) -> WatchState) = lock.withLock {
        val active = owner.profileId() == profile
        val accounts = owner.accounts()
        db.withTransaction {
            val now = load(profile, key, accounts, active)
            val next = how(now)
            if (next != now) {
                dao.upsert(WatchStateEntity.of(profile, key, next))
                if (active) show(profile, key, next, accounts)
            }
        }
    }

    // ── Other devices ────────────────────────────────────────────────────────────

    /** [changed]: titles whose place or row changed. [waiting]: kept for titles not in the catalog yet. */
    data class Merged(val changed: Int, val waiting: Int)

    /**
     * Combines what another device, a backup of history (Trakt) or the cloud says with what is
     * known here, for [profile]. Repeating it, or getting it late or out of order, changes nothing more.
     */
    suspend fun mergeAll(profile: String, incoming: List<Pair<WatchKey, WatchState>>): Merged {
        var changed = 0
        var waiting = 0
        // Oldest first: the row order of episodes is the order they were last watched.
        for (chunk in incoming.sortedBy { it.second.stamp }.chunked(200)) lock.withLock {
            val active = owner.profileId() == profile
            val accounts = owner.accounts()
            val lastEpisodes = LinkedHashMap<Int, WatchKey>()
            db.withTransaction {
                for ((key, theirs) in chunk) {
                    val now = load(profile, key, accounts, active)
                    val next = WatchMerge.merge(now, theirs)
                    if (next == now) continue
                    val looksNew = next.place != now.place || next.length != now.length || next.hidden != now.hidden || next.markedWatchedAt != now.markedWatchedAt
                    // Recorded first: whether a series is out of the row depends on its newest episode.
                    dao.upsert(WatchStateEntity.of(profile, key, next))
                    val shown = active && (looksNew || next.stamp != now.stamp) && show(profile, key, next, accounts)
                    // Plain old progress needs no record of its own once its row shows it.
                    if (shown && next.stamp == 0L && next.hiddenStamp <= WatchState.HIDDEN_BEFORE_STAMPS) {
                        dao.delete(profile, key.provider, key.kind.code, key.id, key.season, key.episode)
                    }
                    if (!looksNew) continue
                    if (shown) changed++ else waiting++
                    if (shown && key.kind == WatchKind.EPISODE && next.stamp > 0L && next.stamp >= dao.newestEpisode(profile, key.provider, key.id)) lastEpisodes[key.id] = key
                }
            }
            lastEpisodes.values.forEach { owner.carryOnWith(it.id, it.season, it.episode) }
        }
        if (dao.count(profile) > KEEP + KEEP / 10) dao.prune(profile, KEEP)
        return Merged(changed, waiting)
    }

    data class Known(val key: WatchKey, val state: WatchState, val name: String)

    /** Everything known for [profile] on the providers set up now, most recent first. */
    suspend fun known(profile: String): List<Known> = lock.withLock {
        val accounts = owner.accounts()
        val here = accounts.values.map { providerId(it) }.toSet()
        val out = LinkedHashMap<WatchKey, WatchState>()
        dao.forProfile(profile).forEach { r -> r.key()?.takeIf { it.provider in here }?.let { out[it] = r.state() } }
        val names = HashMap<Pair<WatchKind, Int>, String>()
        val main = providerId(accounts[-1].orEmpty())
        if (owner.profileId() == profile) {
            dao.startedMovies().forEach { r ->
                names[WatchKind.MOVIE to r.id] = r.name
                out.getOrPut(WatchKey(main, WatchKind.MOVIE, r.id)) { WatchState.unstamped(r.watchedMs, r.durationMs) }
            }
            dao.startedEpisodes().forEach { r ->
                names[WatchKind.SERIES to r.id] = r.name
                out.getOrPut(WatchKey(main, WatchKind.EPISODE, r.id, r.season, r.episode)) { WatchState.unstamped(r.watchedMs, r.durationMs, r.watchedAt) }
            }
            accounts.filterKeys { it >= 0 }.forEach { (slot, account) ->
                dao.startedExtraMovies(slot).forEach { r ->
                    out.getOrPut(WatchKey(providerId(account), WatchKind.MOVIE, r.id)) { WatchState.unstamped(r.watchedMs, r.durationMs) }
                }
            }
            out.keys.filter { it.provider == main && it.kind == WatchKind.MOVIE && it.kind to it.id !in names }.map { it.id }.chunked(500)
                .forEach { ids -> dao.movieNames(ids).forEach { names[WatchKind.MOVIE to it.id] = it.name } }
            out.keys.filter { it.provider == main && it.kind != WatchKind.MOVIE && WatchKind.SERIES to it.id !in names }.map { it.id }.distinct().chunked(500)
                .forEach { ids -> dao.seriesNames(ids).forEach { names[WatchKind.SERIES to it.id] = it.name } }
        }
        out.entries.sortedByDescending { maxOf(it.value.stamp, it.value.hiddenStamp) }.map { (k, s) ->
            Known(k, s, if (k.provider == main) names[(if (k.kind == WatchKind.MOVIE) k.kind else WatchKind.SERIES) to k.id].orEmpty() else "")
        }
    }

    /** Names of main-provider titles by id, for checking that an id means the same title. */
    suspend fun names(kind: WatchKind, ids: List<Int>): Map<Int, String> = ids.distinct().chunked(500)
        .flatMap { if (kind == WatchKind.MOVIE) dao.movieNames(it) else dao.seriesNames(it) }.associate { it.id to it.name }

    /** One title from a backup or an undo: put back exactly as it was then. [state] null: plain progress. */
    data class Restored(val target: WatchTarget, val state: WatchState?, val positionMs: Long, val durationMs: Long, val watchedAt: Long = 0L)

    suspend fun restore(items: List<Restored>) {
        for (chunk in items.chunked(200)) lock.withLock {
            val profile = owner.profileId()
            val accounts = owner.accounts()
            db.withTransaction {
                for (r in chunk) {
                    val key = keyOf(r.target, accounts)
                    val s = r.state ?: WatchState.unstamped(r.positionMs, r.durationMs, r.watchedAt)
                    dao.upsert(WatchStateEntity.of(profile, key, s))
                    val shown = show(profile, key, s, accounts)
                    if (r.state == null && shown) dao.delete(profile, key.provider, key.kind.code, key.id, key.season, key.episode)
                }
            }
        }
    }

    /** The stored states of the main provider's movies and episodes, encoded. A title whose row says it all isn't in it. */
    suspend fun marks(): Map<WatchTarget, String> {
        val main = providerId(owner.accounts()[-1].orEmpty())
        val out = HashMap<WatchTarget, String>()
        for (r in dao.forProfile(owner.profileId())) {
            if (r.provider != main) continue
            val target = when (WatchKind.of(r.kind)) {
                WatchKind.MOVIE -> WatchTarget.Movie(-1, r.id)
                WatchKind.EPISODE -> WatchTarget.Episode(r.id, r.season, r.episode)
                else -> continue
            }
            WatchCodec.encode(r.state())?.let { out[target] = it }
        }
        return out
    }

    /**
     * Puts known progress into rows that don't show it yet: titles that arrived with a catalog
     * refresh after their progress did, and a viewing saved while another profile was in.
     */
    suspend fun showWaiting() = lock.withLock {
        val profile = owner.profileId()
        val accounts = owner.accounts()
        db.withTransaction {
            for (r in dao.forProfile(profile)) {
                val key = r.key() ?: continue
                val s = r.state()
                if (key.kind == WatchKind.SERIES) {
                    // Only ever hides: a row the automatic clean-up put away here stays away.
                    if (-1 in slotsOf(key, accounts) && s.hiddenStamp > dao.newestEpisode(profile, key.provider, key.id)) dao.hideSeries(key.id, true)
                    continue
                }
                val rows = rowsOf(key, accounts)
                // An episode has no row until it is started; a movie without one isn't in the catalog.
                val main = -1 in slotsOf(key, accounts)
                val stale = when {
                    // Cleared while another profile was in: the old place is still in the row.
                    key.kind == WatchKind.EPISODE && s.blank -> rows.isNotEmpty()
                    key.kind == WatchKind.EPISODE -> main && rows.none { it.watchedMs == s.place && it.watchedAt == s.markedWatchedAt }
                    rows.any { it.watchedMs != s.place } -> true
                    !main -> false
                    s.hidden -> dao.movieRow(key.id)?.hidden == false
                    // Watched again since the row was hidden. One the automatic clean-up put away has
                    // no viewing after it, and stays away.
                    else -> s.stamp > 0L && dao.movieRow(key.id)?.hidden == true && minOf(s.stamp, owner.now()) > (dao.movieSeenAt(key.id) ?: 0L)
                }
                if (stale) show(profile, key, s, accounts)
            }
        }
    }

    suspend fun forgetProfile(profileId: String) = lock.withLock { dao.deleteProfile(profileId) }

    /** An account whose address was edited is still the same account: its progress goes with it. */
    suspend fun accountMoved(from: String, to: String) = lock.withLock {
        if (from != to) dao.renameProvider(providerId(from), providerId(to))
    }

    // ── Rows ─────────────────────────────────────────────────────────────────────

    private suspend fun load(profile: String, key: WatchKey, accounts: Map<Int, String>, active: Boolean): WatchState {
        dao.get(profile, key.provider, key.kind.code, key.id, key.season, key.episode)?.let { return it.state() }
        if (!active) return WatchState()
        return rowsOf(key, accounts).fold(WatchState()) { s, r -> WatchMerge.merge(s, WatchState.unstamped(r.watchedMs, r.durationMs, r.watchedAt, r.hidden)) }
    }

    private fun slotsOf(key: WatchKey, accounts: Map<Int, String>) = accounts.filterValues { providerId(it) == key.provider }.keys

    // A movie of the main provider can also be in the Providers list, as slot -1 there.
    private suspend fun rowsOf(key: WatchKey, accounts: Map<Int, String>): List<ProgressRow> = slotsOf(key, accounts).flatMap { slot ->
        when (key.kind) {
            WatchKind.MOVIE -> listOfNotNull(if (slot == -1) dao.movieRow(key.id) else null, dao.extraMovieRow(slot, key.id))
            WatchKind.EPISODE -> listOfNotNull(if (slot == -1) dao.episodeRow(key.id, key.season, key.episode) else null)
            WatchKind.SERIES -> listOfNotNull(if (slot == -1) dao.seriesRow(key.id) else null)
        }
    }

    /** Makes the rows the app reads say [s]. False when the title has no row here. */
    private suspend fun show(profile: String, key: WatchKey, s: WatchState, accounts: Map<Int, String>): Boolean {
        // When it was watched; an unstamped entry never said, so now, as before v8.61.
        val at = if (s.stamp > 0L) minOf(s.stamp, owner.now()) else owner.now()
        var shown = false
        for (slot in slotsOf(key, accounts)) when (key.kind) {
            WatchKind.MOVIE -> {
                if (slot == -1 && dao.showMovie(key.id, s.place, s.length, s.hidden, at) > 0) shown = true
                if (dao.showExtraMovie(slot, key.id, s.place, s.length) > 0) shown = true
            }
            WatchKind.EPISODE -> if (slot == -1) {
                // Re-added so it counts as the series' latest (row order is viewing order there).
                dao.dropEpisode(key.id, key.season, key.episode)
                if (!s.blank) {
                    dao.addEpisode(key.id, key.season, key.episode, s.markedWatchedAt, s.place, s.length)
                    dao.touchSeries(key.id, at)
                }
                showSeries(profile, key.copy(kind = WatchKind.SERIES, season = 0, episode = 0), accounts)
                shown = true
            }
            WatchKind.SERIES -> if (slot == -1 && showSeries(profile, key, accounts, s)) shown = true
        }
        return shown
    }

    /** A series is out of the row while its removal is newer than the last viewing of any episode. */
    private suspend fun showSeries(profile: String, key: WatchKey, accounts: Map<Int, String>, known: WatchState? = null): Boolean {
        if (-1 !in slotsOf(key, accounts)) return false
        val removed = (known ?: load(profile, key, accounts, active = true)).hiddenStamp
        return dao.hideSeries(key.id, removed > dao.newestEpisode(profile, key.provider, key.id)) > 0
    }

    companion object {
        /** Titles remembered per profile. Far more than anyone resumes, and small. */
        const val KEEP = 4_000

        /**
         * Held while progress is written and while a profile switch swaps the rows, so a save can't
         * land in rows that already belong to someone else.
         */
        val lock = Mutex()

        /** An account's name in this device's own table. Never leaves the device. */
        fun providerId(account: String): String =
            MessageDigest.getInstance("SHA-256").digest(account.toByteArray(Charsets.UTF_8)).take(12).joinToString("") { "%02x".format(it) }

        fun keyOf(target: WatchTarget, accounts: Map<Int, String>): WatchKey = when (target) {
            is WatchTarget.Movie -> WatchKey(providerId(accounts[target.server].orEmpty()), WatchKind.MOVIE, target.id)
            is WatchTarget.Episode -> WatchKey(providerId(accounts[-1].orEmpty()), WatchKind.EPISODE, target.seriesId, target.season, target.episode)
            is WatchTarget.Series -> WatchKey(providerId(accounts[-1].orEmpty()), WatchKind.SERIES, target.seriesId)
        }
    }
}
