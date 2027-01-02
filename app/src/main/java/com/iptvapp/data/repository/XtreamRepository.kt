package com.iptvapp.data.repository

import android.util.Base64
import androidx.room.withTransaction
import com.iptvapp.data.api.*
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.local.XmltvGuideWriter
import com.iptvapp.data.local.dao.ChannelUserData
import com.iptvapp.data.local.entities.*
import com.iptvapp.util.M3uParser
import com.iptvapp.util.Resource
import com.iptvapp.util.XmltvFetcher
import com.iptvapp.util.safeApiCall
import kotlinx.coroutines.Dispatchers
import com.google.firebase.crashlytics.FirebaseCrashlytics
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import androidx.room.withTransaction
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class XtreamRepository @Inject constructor(
    private val api: XtreamApiService,
    private val db: IptvDatabase,
    private val prefs: PreferencesManager,
    private val okHttpClient: OkHttpClient
) {
    private val xmltvGuideWriter = XmltvGuideWriter(db)
    private val xmltvEpgRefresh = XmltvEpgRefresh(xmltvGuideWriter)
    private val primaryCatalog = PrimaryCatalogRefresh(db)
    /** Every change to watch progress goes through here, so linked devices can agree on it. */
    val watch = com.iptvapp.data.watch.WatchStore(db, prefs)

    private suspend fun creds() = prefs.credentials.first()

    /** Which login currently owns the primary guide slot. Null when nobody is logged in. */
    private suspend fun primaryGuideIdentity(): String? {
        val c = creds()
        if (!c.isLoggedIn || c.serverUrl.isEmpty()) return null
        return "${c.serverUrl}\u0000${c.username}"
    }

    /** True when [identity] is still the login a catalog refresh started with. */
    private suspend fun samePrimary(identity: String?): Boolean =
        identity != null && primaryGuideIdentity() == identity

    /** Converts a raw live-search query into FTS4 MATCH syntax: strips characters FTS4's query
     * parser treats as syntax (quotes, *, -, parens) so a user typing e.g. `"news` or `a-team`
     * doesn't throw a MATCH syntax error, then appends `*` to the last token for prefix-as-you-
     * type matching (so "bat" matches "Batman" while it's still being typed, same live-search
     * feel the old LIKE '%query%' had — see ChannelDao.searchChannels kdoc for the one real
     * behavior change: FTS4 prefix matching is per-token, not a true substring match). */
    private fun ftsQuery(raw: String): String {
        val sanitized = raw.trim().replace(Regex("[\"*()\\-]"), " ")
        val tokens = sanitized.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return "\"\""
        // Appending '*' only once to the whole string (not per-token) made FTS4 treat every
        // earlier word as a required EXACT match with only the last word prefix-matched —
        // "walk" alone found nothing, and even "walking dea" found nothing, since only a
        // fully-typed final word got the '*'. Prefixing every token keeps live search-as-you-
        // type working per-word, the same way LIKE '%query%' effectively did.
        return tokens.joinToString(" ") { "$it*" }
    }

    private suspend fun urlBuilder(): XtreamUrlBuilder {
        val c = creds()
        return XtreamUrlBuilder(c.serverUrl, c.username, c.password)
    }

    /**
     * Signs in and, only when the provider accepts the login, saves it as the main login. A
     * refusal is a [com.iptvapp.util.ProviderLoginException] saying why (see
     * [com.iptvapp.util.LoginProblem.classify] for network failures); nothing is saved then.
     * [onResponse] runs once the server has answered, before the answer is checked.
     */
    suspend fun authenticate(
        serverUrl: String,
        username: String,
        password: String,
        onResponse: () -> Unit = {},
    ): Resource<XtreamAuthResponse> {
        val builder = XtreamUrlBuilder(serverUrl, username, password)
        return safeApiCall {
            val response = api.authenticate(builder.apiUrl(), username, password)
            onResponse()
            if (!response.isSuccessful) {
                throw com.iptvapp.util.ProviderLoginException(com.iptvapp.util.LoginProblem.forHttpStatus(response.code()), "HTTP ${response.code()}")
            }
            val body = response.body()
                ?: throw com.iptvapp.util.ProviderLoginException(com.iptvapp.util.LoginProblem.UNEXPECTED_RESPONSE)
            com.iptvapp.util.checkLoginAnswer(body)
            val old = creds()
            prefs.saveCredentials(serverUrl, username, password)
            // The same account signed in at another address keeps what is known about its titles.
            if (old.username.isNotBlank() && old.username == username) watch.accountMoved(accountOf(old.serverUrl, username), accountOf(serverUrl, username))
            body
        }
    }

    suspend fun logout() {
        // A provider-edit reload still downloading would refill the tables cleared below.
        stopProviderEditReload()
        prefs.clearCredentials()
        withContext(Dispatchers.IO) { db.clearAllTables() }
    }

    /** Called right before switching primary TO a server that was previously configured as a
     * secondary/"other" provider — captures whatever favorites/folder assignments it already
     * had under merged_channels (keyed by streamId, since that server's channel ids don't
     * change just because its role did) so they can be re-applied as PRIMARY favorites once
     * fetchLiveStreams() populates the channels table for it. Without this, a provider's
     * favorites would silently reset to none the moment it became primary, even though it had
     * favorites a moment earlier as a secondary provider. */
    suspend fun capturePendingPrimaryFavoritesFrom(serverIndex: Int) {
        // Movie / series favorites too: the switch now clears this slot's merged catalog
        // (clearMergedProviderData), so they'd otherwise be lost. Applied after fetchVodStreams /
        // fetchSeries load the new primary's catalog (applyPendingPrimaryVod/SeriesFavorites).
        // Every set is replaced, empty ones included: leftovers from an earlier switch (a catalog
        // fetch that failed, or IDs the new catalog lacked) would otherwise be applied to whatever
        // unrelated titles share those IDs in the next primary's catalog.
        // Tagged with the promoted provider's login so they never land on a different provider if the
        // primary login changes (edit / logout) before its catalog loads.
        val promoted = prefs.getExtraServersWithNick().getOrNull(serverIndex)
        prefs.setPendingFavoriteVodSeriesOwner(promoted?.let { "${it[0]}|${it[1]}" } ?: "")
        val vodFavs = db.mergedVodDao().getUserData().filter { it.serverIndex == serverIndex && it.isFavorite }.map { it.streamId }
        prefs.setPendingFavoriteVodIds(vodFavs.toSet())
        val seriesFavs = db.mergedSeriesDao().getUserData().filter { it.serverIndex == serverIndex && it.isFavorite }.map { it.seriesId }
        prefs.setPendingFavoriteSeriesIds(seriesFavs.toSet())

        val favorites = db.mergedChannelDao().getUserData().filter { it.serverIndex == serverIndex && it.isFavorite }
        prefs.setPendingFavoriteChannelIds(favorites.map { it.streamId }.toSet())

        val folderNameById = db.favoriteFolderDao().getAll().first().associate { it.id to it.name }
        prefs.setPendingPrimaryChannelFolders(favorites.mapNotNull { fav ->
            fav.favoriteFolderId?.let { fid -> folderNameById[fid]?.let { name -> "${fav.streamId}|$name" } }
        }.toSet())
    }

    /** Applies any pending primary-favorite carryover captured by
     * capturePendingPrimaryFavoritesFrom, once this provider's channels actually exist in the
     * channels table to apply them to. Called from fetchLiveStreams() right after upserting. */
    private suspend fun pendingVodSeriesOwnerIsPrimary(): Boolean {
        val c = creds()
        return prefs.pendingFavoriteVodSeriesOwner.first() == "${c.serverUrl}|${c.username}"
    }

    private suspend fun applyPendingPrimaryVodFavorites() {
        val pending = prefs.pendingFavoriteVodIds.first().mapNotNull { it.toIntOrNull() }
        if (pending.isEmpty()) return
        if (!pendingVodSeriesOwnerIsPrimary()) { prefs.setPendingFavoriteVodIds(emptySet()); return }
        val existing = db.vodDao().getUserData().map { it.streamId }.toSet()
        pending.filter { it in existing }.forEach { db.vodDao().setFavorite(it, true) }
        prefs.setPendingFavoriteVodIds(pending.filter { it !in existing }.toSet())
    }

    private suspend fun applyPendingPrimarySeriesFavorites() {
        val pending = prefs.pendingFavoriteSeriesIds.first().mapNotNull { it.toIntOrNull() }
        if (pending.isEmpty()) return
        if (!pendingVodSeriesOwnerIsPrimary()) { prefs.setPendingFavoriteSeriesIds(emptySet()); return }
        val existing = db.seriesDao().getUserData().map { it.seriesId }.toSet()
        pending.filter { it in existing }.forEach { db.seriesDao().setFavorite(it, true) }
        prefs.setPendingFavoriteSeriesIds(pending.filter { it !in existing }.toSet())
    }

    /**
     * Restore: custom channel numbers ([numbers], streamId to number) for channels this provider
     * hasn't loaded yet. Kept for this login only, and given out once the channels arrive
     * ([applyPendingCustomChannelNumbers]); an empty list drops any left from before.
     */
    suspend fun setPendingCustomChannelNumbers(numbers: List<Pair<Int, Int>>) {
        if (numbers.isEmpty()) { prefs.setPendingCustomChannelNumbers(emptySet()); return }
        val c = creds()
        prefs.setPendingCustomChannelNumbers(
            setOf("owner:${c.serverUrl}|${c.username}") + numbers.map { (id, n) -> "$id|$n" }
        )
    }

    /** Restored numbers still waiting, for this login (none for another login's). */
    private suspend fun pendingCustomNumbers(): List<Pair<Int, Int>>? {
        val pending = prefs.pendingCustomChannelNumbers.first()
        if (pending.isEmpty()) return emptyList()
        val c = creds()
        // Another login now: those streamIds mean other channels there.
        if ("owner:${c.serverUrl}|${c.username}" !in pending) return null
        return pending.filterNot { it.startsWith("owner:") }.mapNotNull { entry ->
            val (id, n) = entry.split('|').takeIf { it.size == 2 } ?: return@mapNotNull null
            val streamId = id.toIntOrNull() ?: return@mapNotNull null
            val num = n.toIntOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            streamId to num
        }
    }

    /** Channels with a restored number still waiting: kept through the USA-only filter. */
    private suspend fun pendingCustomNumberIds(): Set<Int> =
        pendingCustomNumbers().orEmpty().map { it.first }.toSet()

    /** Gives restored numbers to the channels now loaded; the rest keep waiting. */
    private suspend fun applyPendingCustomChannelNumbers() {
        if (prefs.pendingCustomChannelNumbers.first().isEmpty()) return
        val numbers = pendingCustomNumbers() ?: run { prefs.setPendingCustomChannelNumbers(emptySet()); return }
        val existingIds = db.channelDao().getAllChannelIds().toSet()
        val (ready, waiting) = numbers.partition { it.first in existingIds }
        ready.forEach { (id, n) -> assignCustomChannelNumber(id, n) }
        setPendingCustomChannelNumbers(waiting)
    }

    private suspend fun applyPendingPrimaryFavorites() {
        applyPendingCustomChannelNumbers()
        val pendingIds = prefs.pendingFavoriteChannelIds.first()
        if (pendingIds.isNotEmpty()) {
            val existingIds = db.channelDao().getAllChannelIds().toSet()
            val ids = pendingIds.mapNotNull { it.toIntOrNull() }
            val remaining = ids.filter { it !in existingIds }
            ids.filter { it in existingIds }.forEach { db.channelDao().setFavorite(it, true) }
            prefs.setPendingFavoriteChannelIds(remaining.toSet())
        }

        val pendingFolders = prefs.pendingPrimaryChannelFolders.first()
        if (pendingFolders.isNotEmpty()) {
            val existingIds = db.channelDao().getAllChannelIds().toSet()
            val existingFolders = db.favoriteFolderDao().getAll().first()
            val idByName = existingFolders.associate { it.name to it.id }.toMutableMap()
            var nextOrder = existingFolders.size
            val remaining = pendingFolders.filter { key ->
                val parts = key.split("|")
                val streamId = parts.getOrNull(0)?.toIntOrNull()
                val folderName = parts.getOrNull(1)
                if (streamId != null && folderName != null && streamId in existingIds) {
                    var folderId = idByName[folderName]
                    if (folderId == null) {
                        folderId = db.favoriteFolderDao().insert(
                            com.iptvapp.data.local.entities.FavoriteFolderEntity(name = folderName, sortOrder = nextOrder++)
                        ).toInt()
                        idByName[folderName] = folderId
                    }
                    db.channelDao().setFavoriteFolder(streamId, folderId)
                    false
                } else true
            }.toSet()
            if (remaining != pendingFolders) prefs.setPendingPrimaryChannelFolders(remaining)
        }
    }

    /** Used when switching which configured server is the PRIMARY provider — clears only data
     * scoped to the old primary (its channels/categories/VOD/series/EPG/reliability/
     * recordings), never merged_channels or favorite_folders. Switching used to call
     * db.clearAllTables() unconditionally, silently wiping every OTHER provider's favorites/
     * folder assignments/pinned categories too, even though those have nothing to do with
     * which server is currently "primary" — merged-provider data is scoped by its own
     * serverIndex and stays valid across a primary-provider switch. Series/VOD/reliability
     * history for the OLD primary is still cleared here since those ids aren't portable to
     * whatever the new primary provider is anyway. */
    /** Primary favorites and the login they belong to, read as one pair. A provider switch clears
     * the primary channels and saves the new login under this same lock (clearPrimaryProviderData),
     * so the two always match — a TV home-screen card is never signed for the wrong account. */
    suspend fun <T> withLauncherCatalog(block: suspend (com.iptvapp.data.local.ServerCredentials) -> T): T =
        primaryChannelsMutex.withLock { block(creds()) }

    suspend fun primaryFavoritesWithLogin(): Pair<List<ChannelEntity>, com.iptvapp.data.local.ServerCredentials> =
        primaryChannelsMutex.withLock { getFavoriteChannels().first() to creds() }

    /**
     * Runs [block] while no catalog refresh can write favorites, history or progress (a profile
     * switch swaps them). Every refresh copies those from the rows it is about to replace, so one
     * spanning the switch would put the old profile's back. Channel and other-provider refreshes
     * finish first; movie and series downloads are dropped, as on a provider switch, and run
     * again at their next refresh.
     */
    suspend fun <T> withPersonalDataExclusive(block: suspend () -> T): T {
        primaryCatalog.supersede()
        primaryChannelsFetch?.cancel()
        return primaryChannelsMutex.withLock {
            mergedChannelsRefreshMutex.withLock {
                mergedVodRefreshMutex.withLock {
                    mergedSeriesRefreshMutex.withLock {
                        primaryCatalog.afterIdle { block() }
                    }
                }
            }
        }
    }

    /** A provider as the Move favorites screen needs it. [login] only tells whether it is still the same one. */
    class ChannelServer internal constructor(
        val index: Int,
        val name: String,
        /** Group id to the provider it's from, for a server that joins several (Roost). */
        val providers: Map<String?, String>,
        internal val login: String,
        /** Every provider at that moment: removing one renumbers the rest. */
        internal val all: List<Pair<Int, String>>,
    )

    suspend fun channelServers(): List<ChannelServer> = withContext(Dispatchers.IO) {
        val servers = allConfiguredServers().filter { it.serverUrl.isNotBlank() || it.type == "m3u" }
        fun login(s: ConfiguredServer) = "${s.serverUrl}\n${s.username}"
        // Without a nickname, not the login's name.
        fun name(s: ConfiguredServer) = s.nickname.takeIf { it.isNotBlank() && it != s.username } ?: if (s.serverIndex == -1) "Main provider" else "Provider ${s.serverIndex + 2}"
        val all = servers.map { it.serverIndex to login(it) }
        servers.map { s -> ChannelServer(s.serverIndex, name(s), prefs.groupProviders(s.login(), "live").map { (id, from) -> id to from.name }.toMap(), login(s), all) }
    }

    /**
     * Runs [block] while no channel list is being replaced: a refresh copies favorites from the
     * rows it read before, so one under way would undo changes made meanwhile.
     */
    suspend fun <T> withChannelListsStill(block: suspend () -> T): T =
        primaryChannelsMutex.withLock { mergedChannelsRefreshMutex.withLock { block() } }

    // supersede() cancels movie and series downloads so a switch does not wait on the old
    // provider, and the channel-list download is cancelled for the same reason. A write that has
    // already started finishes or stops, then the tables are cleared.
    suspend fun clearPrimaryProviderData(beforeRelease: suspend () -> Unit = {}) {
        primaryCatalog.supersede()
        primaryChannelsFetch?.cancel()
        primaryChannelsMutex.withLock {
            primaryCatalog.afterIdle {
                liveCategoriesWrite.withLock {
                    clearPrimaryProviderDataLocked()
                    // The new login is saved before any waiting refresh can write, so a download
                    // that started against the old provider cannot land in the new one's catalog.
                    beforeRelease()
                }
            }
        }
    }

    /** Saves an edited main-provider login and returns true when its lists must be downloaded again.
     * Only a different username is a different account: its channels, favorites and history are
     * cleared, here and in the All Providers lists. A new address or password for the same account
     * keeps everything — the account's channel ids don't change when it moves, and the next download
     * keeps favorites by id. Wiping on an address change lost every favorite and recent channel. */
    suspend fun applyPrimaryProviderEdit(url: String, user: String, pass: String): Boolean {
        stopProviderEditReload()
        val old = creds()
        val otherAccount = user != old.username
        com.iptvapp.data.roost.ServerRoutes.moved(old.serverUrl, url, stillUsed = prefs.getExtraServersWithNick().any { com.iptvapp.data.roost.ServerRoutes.sameServer(it[0], old.serverUrl) })
        if (otherAccount) {
            clearPrimaryProviderData { prefs.saveCredentials(url, user, pass) }
            clearMergedProviderData(-1)
        } else {
            prefs.saveCredentials(url, user, pass)
            watch.accountMoved(accountOf(old.serverUrl, old.username), accountOf(url, user))
        }
        return otherAccount || url != old.serverUrl
    }

    /** Saves an edited extra provider. Its saved on/off switch, type and playlist address are kept.
     * Only a different username clears that one provider's lists and favorites; every other
     * provider's favorites stay (an edit used to clear the All Providers lists of every provider). */
    suspend fun applyExtraProviderEdit(index: Int, url: String, user: String, pass: String, nick: String, epgUrl: String) {
        stopProviderEditReload()
        val servers = prefs.getExtraServersWithNick().toMutableList()
        val old = servers.getOrNull(index) ?: return
        servers[index] = listOf(url, user, pass, nick, epgUrl) + old.drop(5)
        prefs.saveExtraServersWithNick(servers)
        com.iptvapp.data.roost.ServerRoutes.moved(old[0], url, stillUsed = (servers.map { it[0] } + creds().serverUrl).any { com.iptvapp.data.roost.ServerRoutes.sameServer(it, old[0]) })
        if (user != old[1]) clearMergedProviderData(index)
        else watch.accountMoved(accountOf(old[0], old[1]), accountOf(url, user))
    }

    private fun accountOf(url: String, user: String) = com.iptvapp.handoff.AppHandoffCatalog.identity(url, user)

    /** Held while live categories are written and while a provider switch clears and saves the
     * new login, so categories downloaded for the old login can't land after the switch. */
    private val liveCategoriesWrite = Mutex()

    private suspend fun clearPrimaryProviderDataLocked() = withContext(Dispatchers.IO) {
        val sql = db.openHelper.writableDatabase
        sql.execSQL("DELETE FROM channels")
        sql.execSQL("DELETE FROM categories")
        sql.execSQL("DELETE FROM vod_streams")
        sql.execSQL("DELETE FROM series")
        xmltvGuideWriter.clear(-1)
        // The old login's guide sources and their channel lists. Its EPG corrections stay, keyed to
        // that provider, and are not applied to a different one (EPG Health lists them as unused).
        db.epgRepairDao().deleteGuideChannelsForServer(-1)
        db.epgRepairDao().deleteSourcesForServer(-1)
        sql.execSQL("DELETE FROM channel_reliability")
        // Feed scores belong to the old login's stream ids, which the new one reuses for other channels.
        feedStatsLock.withLock {
            db.feedStatsDao().clearForServer(-1)
            db.watchLogDao().retire(-1)
        }
        sql.execSQL("DELETE FROM recordings WHERE serverIndex = -1")
        sql.execSQL("DELETE FROM episode_watched")
    }

    /** A primary switch hands extra-provider slot [serverIndex] to a different login (the old primary
     * moves into the promoted provider's place), so everything cached for that slot belongs to the
     * provider that just became primary. Left in place, its channels — and guide — showed under the
     * old primary's name in Live and Providers. Called after capturePendingPrimaryFavoritesFrom has
     * taken the slot's favorites; the slot refetches as the provider it now really is.
     * Known gap: the slot's other per-title data (movie progress, VOD/series folders, hidden flags)
     * isn't carried into the new primary. Before this it wasn't usable either — the next merged
     * refresh re-applied it by streamId to the old primary's unrelated titles in the same slot. */
    suspend fun clearMergedProviderData(serverIndex: Int) = withContext(Dispatchers.IO) {
        mergedChannelsRefreshMutex.withLock { db.mergedChannelDao().clearForServer(serverIndex) }
        mergedVodRefreshMutex.withLock { db.mergedVodDao().clearForServer(serverIndex) }
        mergedSeriesRefreshMutex.withLock { db.mergedSeriesDao().clearForServer(serverIndex) }
        feedStatsLock.withLock {
            db.feedStatsDao().clearForServer(serverIndex)
            db.watchLogDao().retire(serverIndex)
        }
        xmltvGuideWriter.clear(serverIndex)
        db.epgRepairDao().deleteGuideChannelsForServer(serverIndex)
        db.epgRepairDao().deleteSourcesForServer(serverIndex)
    }

    suspend fun fetchLiveCategories(): Resource<List<Category>> {
        val b = urlBuilder(); val c = creds()
        val identity = primaryGuideIdentity()
        return safeApiCall {
            keepWhileAway(c.serverUrl, "groups") { db.categoryDao().countByType("live") }
            val response = api.getLiveCategories(b.apiUrl(), c.username, c.password)
            if (!response.isSuccessful) throw Exception("Server returned ${response.code()}")
            val list = response.body() ?: emptyList()
            val unnamed = list.count { it.categoryName.isNullOrBlank() }
            if (com.iptvapp.BuildConfig.DEBUG) android.util.Log.d("VodDiag", "Live category count: ${list.size}, unnamed: $unnamed")
            liveCategoriesWrite.withLock {
                // The provider changed while this downloaded: these belong to the old login.
                if (!samePrimary(identity)) throw Exception(PROVIDER_CHANGED)
                prefs.saveGroupOrder(c, "live", list)
                db.categoryDao().deleteCategoriesByType("live")
                db.categoryDao().upsertCategories(list.map {
                    CategoryEntity(it.categoryId, it.categoryName, it.parentId, "live")
                })
            }
            list
        }
    }

    // ── Kids profiles: the lists below leave out what KidsFilter calls adult ──────────────────
    // Categories by their own name; titles by theirs and by the category they're filed in (ids
    // are per type: a movie category can share a live category's id).

    private fun adultCategoryIds(type: String): Flow<Set<String>> =
        db.categoryDao().getCategoriesByType(type).combine(prefs.kidsSafeMode) { cats, kids ->
            if (!kids) emptySet() else cats.filter { com.iptvapp.util.KidsFilter.isAdult(it.categoryName) }.map { it.categoryId }.toSet()
        }

    private fun <T> Flow<List<T>>.kidsSafe(name: (T) -> String?, categoryName: (T) -> String? = { null }): Flow<List<T>> =
        combine(prefs.kidsSafeMode) { list, kids ->
            if (!kids) list
            else list.filterNot { com.iptvapp.util.KidsFilter.isAdult(name(it)) || com.iptvapp.util.KidsFilter.isAdult(categoryName(it)) }
        }

    private fun <T> Flow<List<T>>.kidsSafeIn(type: String, name: (T) -> String?, categoryId: (T) -> String?): Flow<List<T>> =
        kotlinx.coroutines.flow.combine(this, prefs.kidsSafeMode, adultCategoryIds(type)) { list, kids, adult ->
            if (!kids) list else list.filterNot { com.iptvapp.util.KidsFilter.isAdult(name(it)) || categoryId(it) in adult }
        }

    fun getLiveCategories(): Flow<List<CategoryEntity>> =
        db.categoryDao().getCategoriesByType("live").kidsSafe({ it.categoryName })

    // ── Group order: A to Z, or as the provider sends them ──
    // For screens only: Movie Channels builds its line-ups from the lists above, which stay A to Z.

    /** These groups of provider [serverIndex] (-1: the main one) in the order chosen in Settings. [kind]: live, vod or series. */
    fun <T> inGroupOrder(groups: Flow<List<T>>, serverIndex: Int, kind: String, id: (T) -> String?): Flow<List<T>> =
        combine(groups, prefs.providerGroupOrder.distinctUntilChanged(), prefs.groupOrderChanged) { list, asSent, _ ->
            if (!asSent) return@combine list
            val login = if (serverIndex == -1) creds() else allConfiguredServers().firstOrNull { it.serverIndex == serverIndex }?.login()
            val place = login?.let { prefs.groupOrder(it, kind) }.orEmpty().withIndex().associate { (i, v) -> v to i }
            // One that isn't in the saved order comes last, A to Z.
            if (place.isEmpty()) list else list.sortedBy { place[id(it)] ?: Int.MAX_VALUE }
        }

    private fun noteGroupOrder(server: ConfiguredServer, kind: String, response: retrofit2.Response<List<Category>>) {
        if (!response.isSuccessful) return
        val list = response.body() ?: return
        prefs.saveGroupOrder(server.login(), kind, list)
        // The main provider's groups have a table; an extra one's are otherwise only known from its stored titles.
        if (kind != "live" && server.serverIndex >= 0 && prefs.loadsByGroup(server.login())) prefs.saveGroupNames(server.login(), kind, list)
    }

    // ── Movies and series from Roost, one group at a time ──
    // Roost joins several providers: over a million titles, more than a TV box can hold or should
    // download. Its groups are listed as always, and a group's titles load when it is opened.

    /** When each group was last loaded (login, kind, group), while MKTV runs: opened again soon after, it isn't asked again. */
    private val groupsLoaded = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Whether the main provider's movies and series load one group at a time. */
    fun loadsByGroup(): Flow<Boolean> = combine(prefs.credentials.distinctUntilChanged(), prefs.groupOrderChanged) { c, _ -> prefs.loadsByGroup(c) }
        .distinctUntilChanged().flowOn(Dispatchers.IO)

    /** Whether opening this group loads it: for a screen to say it's loading. */
    suspend fun opensByGroup(serverIndex: Int): Boolean =
        withContext(Dispatchers.IO) { allConfiguredServers().firstOrNull { it.serverIndex == serverIndex }?.let { it.type != "m3u" && prefs.loadsByGroup(it.login()) } == true }

    /**
     * Loads one group's movies ("vod") or shows ("series") from a server that loads by group. Does nothing for
     * any other. What is stored is shown meanwhile, and stays when the server doesn't answer. Returns what to
     * tell the viewer when the group couldn't be loaded and nothing of it is stored; null otherwise.
     */
    suspend fun openGroup(serverIndex: Int, kind: String, categoryId: String, failed: (Exception) -> Unit = {}): String? = withContext(Dispatchers.Default) {
        val server = allConfiguredServers().firstOrNull { it.serverIndex == serverIndex } ?: return@withContext null
        if (server.type == "m3u" || !prefs.loadsByGroup(server.login())) return@withContext null
        val movies = kind == "vod"
        val stored = when {
            serverIndex == -1 -> if (movies) db.vodDao().countInCategory(categoryId) else db.seriesDao().countInCategory(categoryId)
            movies -> db.mergedVodDao().countInCategory(serverIndex, categoryId)
            else -> db.mergedSeriesDao().countInCategory(serverIndex, categoryId)
        }
        val key = listOf(server.serverUrl, server.username, server.password, kind, categoryId).joinToString("\u0000")
        val now = android.os.SystemClock.elapsedRealtime()
        if (stored > 0 && groupsLoaded[key]?.let { now - it < GROUP_FRESH_MS } == true) return@withContext null
        val url = XtreamUrlBuilder(server.serverUrl, server.username, server.password).apiUrl()
        // Away from home some may be missing from the list: what it has is added, and nothing taken out.
        val short = withContext(Dispatchers.IO) { com.iptvapp.data.roost.ServerRoutes.listsAreShort(server.serverUrl) }
        var added = 0
        try {
            val keep = HashSet<Int>()
            var whole = true
            if ("parts" in roostLibrary(server)) {
                var at = 0; var total = -1
                do {
                    val (now, ids, there) = if (movies) roostMovies(server, url, null, categoryId, PART, at).let { (n, list) -> Triple(n, list.filter { it.categoryId == categoryId }.also { if (!addMovies(server, it)) return@withContext null }.map { it.streamId }, list.size) }
                        else roostSeries(server, url, null, categoryId, PART, at).let { (n, list) -> Triple(n, list.filter { it.categoryId == categoryId }.also { if (!addSeries(server, it)) return@withContext null }.map { it.seriesId }, list.size) }
                    // The provider was read again meanwhile: the parts may have shifted, so nothing is known to be gone.
                    if (total >= 0 && now != total) whole = false
                    total = now; at += there; keep += ids; added = keep.size
                } while (there > 0 && at < total)
                if (at != total) whole = false
            } else if (movies) {
                val list = titles(api.getVodStreams(url, server.username, server.password, categoryId = categoryId)).filter { it.categoryId == categoryId }
                if (!addMovies(server, list)) return@withContext null
                list.mapTo(keep) { it.streamId }
            } else {
                val list = titles(api.getSeries(url, server.username, server.password, categoryId = categoryId)).filter { it.categoryId == categoryId }
                if (!addSeries(server, list)) return@withContext null
                list.mapTo(keep) { it.seriesId }
            }
            // An empty answer while titles are stored is a hiccup, as in a whole refresh.
            if (keep.isNotEmpty() && whole && !short && !keepInGroup(server, movies, categoryId, keep)) return@withContext null
            if (keep.isNotEmpty()) titlesCame(server, movies)
            // Only a complete one needn't be asked for again soon.
            if (whole && !short) groupsLoaded[key] = now
            null
        } catch (e: Exception) {
            com.iptvapp.util.rethrowIfCancelled(e)
            // Never the address: it holds the login.
            android.util.Log.w("RoostGroup", "$kind group didn't load: ${e.javaClass.simpleName}")
            failed(e)
            when {
                stored > 0 -> null
                added > 0 -> { titlesCame(server, movies); "Only part of this group loaded. Open it again for the rest." }
                else -> (e as? com.iptvapp.data.api.CatalogTooBig)?.message ?: "Couldn't load this group. Check that Roost is running, then open it again."
            }
        }
    }

    // ── What a newer Roost can do with its library: search it, give a group in parts, count titles ──

    private suspend fun roostLibrary(server: ConfiguredServer): Set<String> =
        if (server.type == "m3u" || !withContext(Dispatchers.IO) { prefs.loadsByGroup(server.login()) }) emptySet()
        else com.iptvapp.data.roost.RoostReports.library(server.serverUrl, server.username, server.password)

    private suspend fun roostMovies(server: ConfiguredServer, url: String, text: String?, group: String?, limit: Int, offset: Int): Pair<Int, List<VodStream>> {
        val r = api.roostMovies(url, server.username, server.password, text, group, limit, offset)
        if (!r.isSuccessful) throw Exception("Server returned ${r.code()}")
        val body = r.body()
        val items = body?.items ?: throw Exception("Not an answer")
        return (body.total ?: items.size) to items
    }

    private suspend fun roostSeries(server: ConfiguredServer, url: String, text: String?, group: String?, limit: Int, offset: Int): Pair<Int, List<Series>> {
        val r = api.roostSeries(url, server.username, server.password, text, group, limit, offset)
        if (!r.isSuccessful) throw Exception("Server returned ${r.code()}")
        val body = r.body()
        val items = body?.items ?: throw Exception("Not an answer")
        return (body.total ?: items.size) to items
    }

    /** What Roost found: ids by provider. [failed]: one that can search didn't answer. */
    data class RoostFound(val movies: Map<Int, List<Int>> = emptyMap(), val series: Map<Int, List<Int>> = emptyMap(), val failed: Boolean = false) {
        val isEmpty get() = movies.values.all { it.isEmpty() } && series.values.all { it.isEmpty() }
    }

    private val roostSearch = Mutex()
    private var lastFound: Triple<List<Any>, Long, RoostFound>? = null

    /** Whether some provider is a Roost that can search titles not on this device. */
    suspend fun canFindOnRoost(): Boolean = allConfiguredServers().any { "search" in roostLibrary(it) }

    /**
     * Asks Roost for movies and shows by title, and stores what it finds beside the rest, so the usual searches
     * find it and it opens, plays and can be a favorite like any other. Nothing is taken out: this is only a part of
     * the list. Does nothing when no provider can. One search at a time; cancelling the caller ends it.
     */
    suspend fun findOnRoost(raw: String, movies: Boolean = true, series: Boolean = true): RoostFound = withContext(Dispatchers.Default) {
        val text = raw.trim().take(200)
        if (text.count { it.isLetterOrDigit() } < 2) return@withContext RoostFound()
        val able = allConfiguredServers().filter { "search" in roostLibrary(it) }
        if (able.isEmpty()) return@withContext RoostFound()
        roostSearch.withLock {
            // A screen that lists again because of what was just stored asks for the same once more.
            val asked = listOf(text.lowercase(), movies, series, able.map { listOf(it.serverIndex, it.serverUrl, it.username, it.password) })
            val now = android.os.SystemClock.elapsedRealtime()
            lastFound?.let { (what, at, found) -> if (what == asked && now - at < FOUND_FRESH_MS) return@withLock found }
            val m = HashMap<Int, List<Int>>(); val s = HashMap<Int, List<Int>>()
            var failed = false
            for (server in able) try {
                withTimeout(FIND_TIMEOUT_MS) {
                    val url = XtreamUrlBuilder(server.serverUrl, server.username, server.password).apiUrl()
                    if (movies) {
                        val list = roostMovies(server, url, text, null, FIND_LIMIT, 0).second
                        if (list.isNotEmpty() && addMovies(server, list)) { titlesCame(server, movies = true); m[server.serverIndex] = list.map { it.streamId } }
                    }
                    if (series) {
                        val list = roostSeries(server, url, text, null, FIND_LIMIT, 0).second
                        if (list.isNotEmpty() && addSeries(server, list)) { titlesCame(server, movies = false); s[server.serverIndex] = list.map { it.seriesId } }
                    }
                }
            } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                coroutineContext.ensureActive()
                failed = true
            } catch (e: Exception) {
                com.iptvapp.util.rethrowIfCancelled(e)
                android.util.Log.w("RoostSearch", "didn't answer: ${e.javaClass.simpleName}")
                failed = true
            }
            RoostFound(m, s, failed).also { if (!failed) lastFound = Triple(asked, now, it) }
        }
    }

    /** How many titles each group has, for the lists of groups. Kept as it was when Roost doesn't say. */
    private suspend fun noteGroupTitles(server: ConfiguredServer, kind: String) {
        try {
            withTimeout(COUNT_TIMEOUT_MS) {
                if ("titles" !in roostLibrary(server)) return@withTimeout
                val url = XtreamUrlBuilder(server.serverUrl, server.username, server.password).apiUrl()
                val groups = titles(api.roostGroups(url, server.username, server.password, if (kind == "vod") "movie" else "series"))
                prefs.saveGroupTitles(server.login(), kind, groups.mapNotNull { g -> g.categoryId?.let { id -> g.titles?.let { id to it } } }.toMap())
            }
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            kotlin.coroutines.coroutineContext.ensureActive()
        } catch (e: Exception) {
            com.iptvapp.util.rethrowIfCancelled(e)
        }
    }

    private suspend fun noteMainGroupTitles(kind: String) {
        allConfiguredServers().firstOrNull { it.serverIndex == -1 }?.let { noteGroupTitles(it, kind) }
    }

    /** The main provider's titles per group, for choosing one. */
    fun groupTitles(kind: String): Flow<Map<String, Int>> = combine(prefs.credentials.distinctUntilChanged(), prefs.groupOrderChanged) { c, _ ->
        if (prefs.loadsByGroup(c)) prefs.groupTitles(c, kind) else emptyMap()
    }.distinctUntilChanged().flowOn(Dispatchers.IO)

    private fun <T> titles(response: retrofit2.Response<List<T>>): List<T> {
        if (!response.isSuccessful) throw Exception("Server returned ${response.code()}")
        return response.body() ?: throw Exception("Empty response")
    }

    /** Whether [server] is still the provider at its place: a switch or a removal while a group loaded makes it write nothing. */
    private suspend fun stillThere(server: ConfiguredServer): Boolean =
        allConfiguredServers().any { it.serverIndex == server.serverIndex && it.serverUrl == server.serverUrl && it.username == server.username && it.password == server.password }

    /** Stores these beside the rest. False when the provider was switched meanwhile. */
    private suspend fun addMovies(server: ConfiguredServer, list: List<VodStream>): Boolean {
        if (server.serverIndex == -1) return primaryCatalog.addVod(list, { stillThere(server) }, { it.streamId }, ::movieRowOf)
        return mergedVodRefreshMutex.withLock {
            val names = prefs.groupNames(server.login(), "vod")
            for (chunk in list.chunked(500)) {
                if (!stillThere(server)) return false
                db.withTransaction {
                    val had = db.mergedVodDao().getUserDataByIds(server.serverIndex, chunk.map { it.streamId }).associateBy { it.streamId }
                    db.mergedVodDao().upsertAll(chunk.map { mergedMovieOf(server, it, names[it.categoryId]?.ifBlank { null } ?: "Uncategorized", had[it.streamId]) })
                }
            }
            true
        }
    }

    private suspend fun addSeries(server: ConfiguredServer, list: List<Series>): Boolean {
        if (server.serverIndex == -1) return primaryCatalog.addSeries(list, { stillThere(server) }, { it.seriesId }, ::seriesRowOf)
        return mergedSeriesRefreshMutex.withLock {
            val names = prefs.groupNames(server.login(), "series")
            for (chunk in list.chunked(500)) {
                if (!stillThere(server)) return false
                db.withTransaction {
                    val had = db.mergedSeriesDao().getUserDataByIds(server.serverIndex, chunk.map { it.seriesId }).associateBy { it.seriesId }
                    db.mergedSeriesDao().upsertAll(chunk.map { mergedSeriesOf(server, it, names[it.categoryId]?.ifBlank { null } ?: "Uncategorized", had[it.seriesId]) })
                }
            }
            true
        }
    }

    /** Takes out of a group what its whole list no longer has. */
    private suspend fun keepInGroup(server: ConfiguredServer, movies: Boolean, categoryId: String, keep: Set<Int>): Boolean {
        val i = server.serverIndex
        if (i == -1) return if (movies) primaryCatalog.keepInVodGroup(categoryId, keep) { stillThere(server) } else primaryCatalog.keepInSeriesGroup(categoryId, keep) { stillThere(server) }
        return (if (movies) mergedVodRefreshMutex else mergedSeriesRefreshMutex).withLock {
            if (!stillThere(server)) return false
            if (movies) db.mergedVodDao().idsInCategory(i, categoryId).filter { it !in keep }.chunked(500).forEach { db.mergedVodDao().deleteStaleByIds(i, it) }
            else db.mergedSeriesDao().idsInCategory(i, categoryId).filter { it !in keep }.chunked(500).forEach { db.mergedSeriesDao().deleteStaleByIds(i, it) }
            true
        }
    }

    /** Favorites and progress that came before their titles did. */
    private suspend fun titlesCame(server: ConfiguredServer, movies: Boolean) {
        when {
            server.serverIndex == -1 -> if (movies) applyPendingPrimaryVodFavorites() else applyPendingPrimarySeriesFavorites()
            movies -> mergedVodRefreshMutex.withLock { applyPendingMergedVodRestoreData(listOf(server)) }
            else -> mergedSeriesRefreshMutex.withLock { applyPendingMergedSeriesRestoreData(listOf(server)) }
        }
        if (movies || server.serverIndex == -1) watch.showWaiting()
    }

    private fun movieRowOf(item: VodStream, prev: com.iptvapp.data.local.dao.VodUserData?) = VodEntity(
        streamId = item.streamId,
        name = item.name,
        streamIcon = item.streamIcon,
        categoryId = item.categoryId,
        rating = item.rating,
        containerExtension = item.containerExtension,
        added = item.added,
        isFavorite = prev?.isFavorite ?: false,
        watchedMs = prev?.watchedMs ?: 0L,
        durationMs = prev?.durationMs ?: 0L,
        dismissedFromContinueWatching = prev?.dismissedFromContinueWatching ?: false,
        lastWatchedAt = prev?.lastWatchedAt ?: 0L
    )

    private fun seriesRowOf(item: Series, prev: com.iptvapp.data.local.dao.SeriesUserData?) = SeriesEntity(
        seriesId = item.seriesId,
        name = item.name,
        cover = item.cover,
        // Some providers return a corrupted/duplicated `plot` field that's
        // absurdly long (megabytes) — one such row is enough to blow past
        // SQLite's CursorWindow limit and crash the whole series list query
        // with SQLiteBlobTooBigException. A plot summary has no legitimate
        // reason to exceed a few thousand characters.
        plot = item.plot?.take(4000),
        genre = item.genre,
        rating = item.rating,
        categoryId = item.categoryId,
        isFavorite = prev?.isFavorite ?: false,
        watchedMs = prev?.watchedMs ?: 0L,
        durationMs = prev?.durationMs ?: 0L,
        isHidden = prev?.isHidden ?: false,
        dismissedFromContinueWatching = prev?.dismissedFromContinueWatching ?: false,
        lastWatchedAt = prev?.lastWatchedAt ?: 0L
    )

    private fun mergedMovieOf(server: ConfiguredServer, item: VodStream, group: String, prev: com.iptvapp.data.local.dao.MergedVodUserData?) = MergedVodEntity(
        serverIndex = server.serverIndex,
        streamId = item.streamId,
        name = item.name,
        streamIcon = item.streamIcon,
        serverNickname = server.nickname,
        categoryId = item.categoryId,
        categoryName = group,
        rating = item.rating,
        containerExtension = item.containerExtension,
        added = item.added,
        isFavorite = prev?.isFavorite ?: false,
        favoriteFolderId = prev?.favoriteFolderId,
        watchedMs = prev?.watchedMs ?: 0L,
        durationMs = prev?.durationMs ?: 0L,
        isHidden = prev?.isHidden ?: false
    )

    private fun mergedSeriesOf(server: ConfiguredServer, item: Series, group: String, prev: com.iptvapp.data.local.dao.MergedSeriesUserData?) = MergedSeriesEntity(
        serverIndex = server.serverIndex,
        seriesId = item.seriesId,
        name = item.name,
        cover = item.cover,
        // Same corrupted-oversized-plot guard as the main provider's.
        plot = item.plot?.take(4000),
        genre = item.genre,
        rating = item.rating,
        serverNickname = server.nickname,
        categoryId = item.categoryId,
        categoryName = group,
        isFavorite = prev?.isFavorite ?: false,
        favoriteFolderId = prev?.favoriteFolderId,
        isHidden = prev?.isHidden ?: false
    )

    /** An extra provider's groups with those not opened yet, which have no titles stored to be known by. */
    private fun <T> withUnopened(stored: Flow<List<T>>, serverIndex: Int, kind: String, id: (T) -> String?, name: (T) -> String?, holds: (T, Int) -> T, unopened: (String, String) -> T): Flow<List<T>> =
        combine(stored, prefs.groupOrderChanged) { rows, _ ->
            val login = allConfiguredServers().firstOrNull { it.serverIndex == serverIndex && serverIndex >= 0 }?.login() ?: return@combine rows
            if (!prefs.loadsByGroup(login)) return@combine rows
            val have = rows.mapTo(HashSet(), id)
            val titles = prefs.groupTitles(login, kind)
            (rows + prefs.groupNames(login, kind).filterKeys { it !in have }.map { (i, n) -> unopened(i, n) })
                .map { row -> titles[id(row)]?.let { holds(row, it) } ?: row }.sortedBy { name(it).orEmpty() }
        }.flowOn(Dispatchers.IO)

    /** The extra providers of a list, with those whose groups are known but none opened yet. */
    private fun <T> withUnopenedServers(stored: Flow<List<T>>, kind: String, index: (T) -> Int, unopened: (Int, String) -> T): Flow<List<T>> =
        combine(stored, prefs.groupOrderChanged) { rows, _ ->
            val have = rows.mapTo(HashSet(), index)
            (rows + allConfiguredServers().filter { it.serverIndex >= 0 && it.serverIndex !in have && prefs.loadsByGroup(it.login()) && prefs.groupNames(it.login(), kind).isNotEmpty() }
                .map { unopened(it.serverIndex, it.nickname) }).sortedBy(index)
        }.flowOn(Dispatchers.IO)

    /** Whose each group is, for the headings between them; empty while groups are A to Z. */
    fun groupHeadings(): Flow<GroupHeadings> =
        combine(prefs.providerGroupOrder.distinctUntilChanged(), prefs.groupOrderChanged, prefs.credentials.distinctUntilChanged(),
            prefs.serverNickname.distinctUntilChanged(), prefs.extraServersChanged) { asSent, _, _, _, _ ->
            if (!asSent) return@combine GroupHeadings()
            val servers = allConfiguredServers()
            GroupHeadings(
                servers.flatMap { s -> listOf("live", "vod", "series").map { (s.serverIndex to it) to prefs.groupProviders(s.login(), it) } }
                    .filter { it.second.isNotEmpty() }.toMap(),
                servers.associate { it.serverIndex to it.nickname },
            )
        }.flowOn(Dispatchers.IO)

    /** Asks every provider for its groups, only to learn their order. False when one didn't answer. */
    suspend fun loadGroupOrder(): Boolean = withContext(Dispatchers.IO) {
        var all = true
        for (s in allConfiguredServers().filter { it.type != "m3u" && it.serverUrl.isNotBlank() }) {
            val url = XtreamUrlBuilder(s.serverUrl, s.username, s.password).apiUrl()
            for (kind in listOf("live", "vod", "series")) try {
                val response = when (kind) {
                    "live" -> api.getLiveCategories(url, s.username, s.password)
                    "vod" -> api.getVodCategories(url, s.username, s.password)
                    else -> api.getSeriesCategories(url, s.username, s.password)
                }
                noteGroupOrder(s, kind, response)
                if (!response.isSuccessful || response.body() == null) all = false
            } catch (e: Exception) {
                com.iptvapp.util.rethrowIfCancelled(e)
                all = false
            }
        }
        all
    }

    // One primary channel-list write at a time: a refresh started by a USA Only change must not be
    // overwritten by an older one finishing after it.
    private val primaryChannelsMutex = kotlinx.coroutines.sync.Mutex()

    /** The channel-list download holding [primaryChannelsMutex]. It holds the lock for the whole
     * download, and a server that has gone dead or crawls can keep that going for many minutes;
     * a provider switch ([clearPrimaryProviderData]) cancels it rather than wait behind it, which
     * left an edited provider URL apparently not saving. */
    @Volatile private var primaryChannelsFetch: kotlinx.coroutines.Job? = null

    // On Dispatchers.Default (v7.21): the response is parsed on OkHttp's threads, but everything
    // after it — matching every channel against saved user data, the USA Only filter, building tens
    // of thousands of entities, the stale-row sweep — ran on the caller's thread, which was Main
    // from the home screens. Room and DataStore calls inside dispatch themselves as before.
    suspend fun fetchLiveStreams(progress: com.iptvapp.util.RefreshProgress? = null): Resource<List<LiveStream>> = withContext(Dispatchers.Default) { primaryChannelsMutex.withLock {
        // Its own child job, so a switch stops only the download: the caller gets an ordinary
        // error back (and can put its buttons right) instead of being cancelled itself.
        kotlinx.coroutines.coroutineScope {
            val fetch = async { fetchLiveStreamsLocked(progress) }
            primaryChannelsFetch = fetch
            try {
                fetch.await()
            } catch (e: kotlinx.coroutines.CancellationException) {
                if (!fetch.isCancelled || !kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]!!.isActive) throw e
                Resource.Error(PROVIDER_CHANGED, e)
            } finally {
                if (primaryChannelsFetch === fetch) primaryChannelsFetch = null
            }
        }
    } }

    private suspend fun fetchLiveStreamsLocked(progress: com.iptvapp.util.RefreshProgress?): Resource<List<LiveStream>> = run {
        val b = urlBuilder(); val c = creds()
        // Read once: the list is filtered and tagged with the same value even if it changes meanwhile.
        val usaOnly = prefs.usaOnlyChannels.first()
        return@run safeApiCall {
            val startMs = android.os.SystemClock.elapsedRealtime()
            keepWhileAway(c.serverUrl, "channels") { db.channelDao().getCount() }
            val response = api.getLiveStreams(b.apiUrl(), c.username, c.password, count = progress?.count)
            if (!response.isSuccessful) throw Exception("Server returned ${response.code()}")
            val fetchedMs = android.os.SystemClock.elapsedRealtime()
            val userData = db.channelDao().getUserData().associateBy { it.streamId }
            // Favorites / folders still waiting to be applied (a backup restore, or a provider switched to
            // primary) must survive the filter too, or they'd never find their channel.
            // So must restored channel numbers waiting for their channels (this login's only).
            val pendingPrimary = prefs.pendingFavoriteChannelIds.first().mapNotNull { it.toIntOrNull() }.toSet() +
                prefs.pendingPrimaryChannelFolders.first().mapNotNull { it.substringBefore("|").toIntOrNull() } +
                pendingCustomNumberIds()
            val list = keepUsaOnlyIfSet(
                response.body() ?: emptyList(), usaOnly,
                customized = { s ->
                    val u = userData[s.streamId]
                    s.streamId in pendingPrimary ||
                        u != null && (u.isFavorite || u.isHidden || u.favoriteFolderId != null || u.manualGenre != null ||
                            u.customNum != null || u.lastWatched != null || u.viewCount > 0)
                }
            ) {
                val cats = api.getLiveCategories(b.apiUrl(), c.username, c.password)
                if (cats.isSuccessful) (cats.body() ?: emptyList()).associate { it.categoryId to it.categoryName } else emptyMap()
            }
            // The main provider changed while this was downloading (a switch, a new login): these
            // channels belong to the old one — don't write them over the new provider's.
            if (creds().let { it.serverUrl != c.serverUrl || it.username != c.username }) {
                throw Exception("The provider changed during the refresh")
            }
            // A refresh cancelled by now (its screen or job gone) writes nothing.
            checkActive()
            val rows = list.map {
                val prev = userData[it.streamId]
                ChannelEntity(
                    streamId = it.streamId,
                    name = it.name,
                    streamIcon = it.streamIcon,
                    categoryId = it.categoryId,
                    epgChannelId = it.epgChannelId,
                    tvArchive = it.tvArchive,
                    tvArchiveDuration = it.tvArchiveDuration?.trim()?.toIntOrNull() ?: 0,
                    num = it.num,
                    isFavorite = prev?.isFavorite ?: false,
                    lastWatched = prev?.lastWatched,
                    viewCount = prev?.viewCount ?: 0,
                    favOrder = prev?.favOrder ?: 0,
                    isHidden = prev?.isHidden ?: false,
                    favoriteFolderId = prev?.favoriteFolderId,
                    manualGenre = prev?.manualGenre,
                    // Your own number survives the refresh (it used to be wiped by every one).
                    customNum = prev?.customNum
                )
            }
            // In parts, so the one waiting can be told how far it is, but still one transaction: the
            // lists on screen change once, and a refresh that fails half way leaves the old channels.
            db.withTransaction {
                var saved = 0
                rows.chunked(SAVE_CHUNK).forEach { part ->
                    db.channelDao().upsertChannels(part)
                    saved += part.size
                    progress?.saved(saved, rows.size)
                }
            }
            // Rows whose streamId the server no longer returns (channel removed upstream, or —
            // before clearPrimaryProviderData() was wired into every credential-change path — a
            // leftover from a DIFFERENT provider that used to be primary) never get touched by
            // the upsert above and stick around forever, still marked isFavorite with a stale
            // cached streamUrl that silently fails to play. Sweep them out on every sync so
            // Favorites can never show a channel this provider doesn't actually have.
            val freshIds = list.map { it.streamId }.toSet()
            val staleIds = userData.keys - freshIds
            // SQLite caps bound variables per statement (~999) — a single IN (...) with
            // thousands of stale ids (exactly the case this sweep exists for: hundreds/
            // thousands of leftover channels from an old primary provider) threw
            // "too many SQL variables", which surfaced as a false "server timeout" failure on
            // an otherwise-successful sync (the HTTP call and upsert above had already
            // succeeded). Chunk well under the limit so this scales to any leftover count.
            if (staleIds.isNotEmpty()) {
                staleIds.chunked(500).forEach { db.channelDao().deleteChannelsByIds(it) }
            }
            prefs.setLastChannelsFetchTime(System.currentTimeMillis())
            applyPendingPrimaryFavorites()
            prefs.setListsUsaOnlyPrimary(if (usaOnly) "on" else "off")
            logCatalogTiming("live", list.size, startMs, fetchedMs)
            list
        }
    }

    private val SAVE_CHUNK = 2_000

    // A refresh cancelled by now writes nothing (the safeApiCall blocks aren't CoroutineScopes).
    private suspend fun checkActive() = kotlinx.coroutines.currentCoroutineContext().ensureActive()

    /** Debug builds: how long a catalog refresh spent waiting for the provider and then processing
     * and storing — counts and times only. */
    private fun logCatalogTiming(kind: String, items: Int, startMs: Long, fetchedMs: Long) {
        if (!com.iptvapp.BuildConfig.DEBUG) return
        val now = android.os.SystemClock.elapsedRealtime()
        android.util.Log.d("CatalogTiming", "$kind: $items items, request ${fetchedMs - startMs} ms, process+store ${now - fetchedMs} ms, on ${Thread.currentThread().name}")
    }

    /** USA Only (Settings): with it on, only US categories' channels are kept (plus any you've customized) — not just hidden —
     * so cold boot, memory, guide matching and search work on a few thousand channels instead of a
     * provider's whole worldwide catalog. Everything is kept when it's off, or when the category
     * names couldn't be had ([categoryNames] empty) and there's nothing to judge by. */
    private suspend fun keepUsaOnlyIfSet(
        all: List<LiveStream>,
        usaOnly: Boolean,
        customized: (LiveStream) -> Boolean,
        categoryNames: suspend () -> Map<String, String>
    ): List<LiveStream> = usaOnlyList(all, usaOnly, customized, categoryNames).also {
        if (it.size > com.iptvapp.data.api.CatalogConverterFactory.MAX_CHANNELS) throw com.iptvapp.data.api.CatalogTooBig("channels", com.iptvapp.data.api.CatalogConverterFactory.MAX_CHANNELS)
    }

    /**
     * Whether the main provider's movies ("movie") or shows ("series") were too many for this device
     * lately. Loading on its own then waits: each try downloads a lot before it stops. Refresh always tries.
     * Also true for one that loads by group, which has no whole list to load.
     */
    suspend fun catalogWasTooBig(kind: String): Boolean = creds().let { prefs.catalogWasTooBig(it, kind) || prefs.loadsByGroup(it) }

    private fun noteCatalogSize(login: com.iptvapp.data.local.ServerCredentials, kind: String, result: Resource<*>?) {
        if (result is Resource.Success) prefs.noteCatalogSize(login, kind, null)
        else (result as? Resource.Error)?.cause?.let { prefs.noteCatalogSize(login, kind, it) }
    }

    private fun ConfiguredServer.login() = com.iptvapp.data.local.ServerCredentials(serverUrl, username, password, true)

    private suspend fun usaOnlyList(
        all: List<LiveStream>,
        usaOnly: Boolean,
        customized: (LiveStream) -> Boolean,
        categoryNames: suspend () -> Map<String, String>
    ): List<LiveStream> {
        if (!usaOnly) return all
        val names = try { categoryNames() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { emptyMap() }
        if (names.isEmpty()) return all
        // A channel you favorited, foldered, hid, re-genred or watched (custom numbers go with favorites) stays whatever its category —
        // dropping it would lose that for good (it'd come back blank if USA Only were turned off).
        return all.filter { s ->
            customized(s) || s.categoryId?.let { names[it] }.let { com.iptvapp.util.CategoryFilters.isUsCategory(it) }
        }
    }

    /** Away from home Roost leaves its own channels out of its lists, and a refresh drops what's missing, favorites too. */
    private suspend fun keepWhileAway(serverUrl: String, what: String, stored: suspend () -> Int) {
        if (stored() > 0 && withContext(Dispatchers.IO) { com.iptvapp.data.roost.ServerRoutes.listsAreShort(serverUrl) }) throw com.iptvapp.data.roost.AwayFromHome(what)
    }

    suspend fun isChannelCacheStale(maxAgeMs: Long = 4 * 60 * 60 * 1000L): Boolean {
        // Nothing is refreshed away from home (keepWhileAway); it's due as soon as you're back.
        if (withContext(Dispatchers.IO) { com.iptvapp.data.roost.ServerRoutes.listsAreShort(creds().serverUrl) }) return false
        val lastFetch = prefs.lastChannelsFetchTime.first()
        // Downloaded under a different USA Only setting (or before it filtered at all): reload.
        if (prefs.listsUsaOnlyPrimary() != usaOnlyTag()) return true
        return lastFetch == 0L || System.currentTimeMillis() - lastFetch > maxAgeMs
    }

    private suspend fun usaOnlyTag() = if (prefs.usaOnlyChannels.first()) "on" else "off"

    /** Whether the other providers' stored lists were downloaded under a different USA Only setting. */
    suspend fun mergedListsUsaOnlyChanged(): Boolean = prefs.listsUsaOnlyMerged() != usaOnlyTag()


    fun getAllChannels(): Flow<List<ChannelEntity>> = db.channelDao().getAllChannels().kidsSafeIn("live", { it.name }, { it.categoryId })

    suspend fun getChannelCount(): Int = db.channelDao().getCount()

    suspend fun getLiveCategoryCount(): Int = db.categoryDao().countByType("live")

    suspend fun getMergedChannelCount(): Int = db.mergedChannelDao().count()

    /** A note attached to the next crash report; skipped where Firebase isn't running (unit tests). */
    private fun crashBreadcrumb(message: String) { runCatching { FirebaseCrashlytics.getInstance().log(message) } }

    @Volatile private var providerEditReload: kotlinx.coroutines.Job? = null

    /** Stops an earlier edit's [reloadAfterProviderEdit] and waits for it, so it can't save the
     * old provider's lists after the next edit clears them. Call before an edit clears anything. */
    suspend fun stopProviderEditReload() {
        providerEditReload?.let { it.cancel(); it.join() }
    }

    /**
     * After a provider is edited in Settings. Saving clears that provider's lists (and every other
     * provider's channel cache), but their "last downloaded" times stayed recent, so nothing
     * fetched them again for hours: Live, categories, Providers and home all stayed empty. This
     * marks them stale and downloads them now. [primaryChanged]: the main login was replaced.
     * Whatever the edit, the main provider's lists are also fetched when any is missing: a later
     * edit stops this reload ([stopProviderEditReload]) and its own reload finishes that work.
     */
    suspend fun reloadAfterProviderEdit(primaryChanged: Boolean) = coroutineScope {
        providerEditReload = coroutineContext[kotlinx.coroutines.Job]
        prefs.setLastMergedChannelsRefresh(0L)
        launch {
            // Each list on its own: an earlier reload may have been stopped with some done.
            val categories = db.categoryDao()
            coroutineScope {
                if (primaryChanged || getChannelCount() == 0) {
                    prefs.setLastChannelsFetchTime(0L)
                    launch { fetchLiveStreams() }
                }
                if (primaryChanged || categories.countByType("live") == 0) launch { fetchLiveCategories() }
                if (primaryChanged || categories.countByType("vod") == 0) launch { fetchVodCategories() }
                if (primaryChanged || categories.countByType("series") == 0) launch { fetchSeriesCategories() }
            }
            // A switch empties Movies and Series too. Home only reloads them on a stale channel
            // list, which this reload has just made fresh, so fetch them here.
            // One at a time, after the rest: two large catalogs at once can run out of memory.
            if (getVodCount() == 0) fetchVodStreams()
            if (getSeriesCount() == 0) fetchSeries()
        }
        launch {
            if (refreshMergedChannels().isEmpty()) prefs.setLastMergedChannelsRefresh(System.currentTimeMillis())
        }
    }

    suspend fun getVodCount(): Int = db.vodDao().getCount()

    suspend fun getSeriesCount(): Int = db.seriesDao().getCount()

    suspend fun getNewestEpgStop(): Long? = db.epgDao().getNewestEpgStopTimestamp()

    fun getChannelsByCategory(categoryId: String): Flow<List<ChannelEntity>> =
        db.channelDao().getChannelsByCategory(categoryId)

    /**
     * Channels on the main provider whose name matches [query]. Digits ("206") also find the
     * channels whose shown number starts with them (Settings → Channel Numbers decides which
     * number that is): the exact number first, then the other numbers in order, then names.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun searchChannels(query: String): Flow<List<ChannelEntity>> {
        val byName = db.channelDao().searchChannels(ftsQuery(query))
        val number = com.iptvapp.data.channel.ChannelNumbering.numberQuery(query)
            ?: return byName.kidsSafeIn("live", { it.name }, { it.categoryId })
        return prefs.lcnMode.distinctUntilChanged().flatMapLatest { mode ->
            val byNumber = when (mode) {
                com.iptvapp.data.channel.LcnMode.CUSTOM_FIRST -> db.channelDao().searchByShownNumber("$number%")
                com.iptvapp.data.channel.LcnMode.PROVIDER_RAW -> db.channelDao().searchByProviderNumber("$number%")
                else -> null
            }
            if (byNumber == null) byName else combine(byNumber, byName) { numbered, named ->
                com.iptvapp.data.channel.ChannelNumbering.searchOrder(numbered, named, number) {
                    com.iptvapp.data.channel.ChannelNumbering.searchableNumber(mode, it)
                }
            }
        }.kidsSafeIn("live", { it.name }, { it.categoryId })
    }

    fun getFavoriteChannels(): Flow<List<ChannelEntity>> =
        db.channelDao().getFavoriteChannels()

    fun getFavoriteLiveCategoryIds(): Flow<Set<String>> =
        prefs.favoriteLiveCategoryIds

    fun getRecentChannels(): Flow<List<ChannelEntity>> =
        db.channelDao().getRecentChannels()

    suspend fun getChannelById(streamId: Int) = db.channelDao().getChannelById(streamId)

    suspend fun getMergedChannelsByStreamId(streamId: Int) = db.mergedChannelDao().getByStreamId(streamId)

    // Custom number takes priority — if the digits typed match someone's user-assigned number,
    // that's what they meant; only falls back to the provider's raw num when no custom number
    // matches (the common case for every channel that hasn't been given one).
    suspend fun getChannelByNumber(num: Int) =
        db.channelDao().getChannelByCustomNumber(num) ?: db.channelDao().getChannelByNumber(num)

    suspend fun setCustomChannelNumber(streamId: Int, customNum: Int?) {
        assignCustomChannelNumber(streamId, customNum)
    }

    /**
     * Gives channel [streamId] its own number [customNum] (null: back to the provider's). A
     * number belongs to one channel: any other channel holding it loses it, and is returned so
     * the screen can say so.
     */
    suspend fun assignCustomChannelNumber(streamId: Int, customNum: Int?): List<ChannelEntity> =
        db.withTransaction {
            val displaced = if (customNum != null) db.channelDao().getOthersWithCustomNum(customNum, streamId) else emptyList()
            displaced.forEach { db.channelDao().setCustomNum(it.streamId, null) }
            db.channelDao().setCustomNum(streamId, customNum)
            displaced
        }

    /**
     * Channel [num] typed on the remote. Provider numbering looks only at the provider's numbers;
     * every other mode tries your own numbers first (see [getChannelByNumber]). Numbering by
     * position (Sequential) is the caller's: only it knows which list is on screen.
     */
    suspend fun findChannelByNumber(num: Int, mode: com.iptvapp.data.channel.LcnMode): ChannelEntity? =
        if (mode == com.iptvapp.data.channel.LcnMode.PROVIDER_RAW) db.channelDao().getChannelByNumber(num)
        else getChannelByNumber(num)

    /**
     * Settings → Auto-Number Favorites: the favorites (main provider, in Favorites order) become
     * channels 1..N. Any other channel holding one of those numbers gives it up. Returns N.
     */
    suspend fun backfillSequentialFavoriteNumbers(): Int = withContext(Dispatchers.IO) {
        val numbers = com.iptvapp.data.channel.ChannelNumbering.favoriteNumbers(db.channelDao().getFavoriteChannels().first())
        if (numbers.isEmpty()) return@withContext 0
        db.withTransaction {
            db.channelDao().clearCustomNumsUpTo(numbers.size)
            numbers.forEach { (streamId, n) -> db.channelDao().setCustomNum(streamId, n) }
        }
        numbers.size
    }

    suspend fun isChannelFavorite(streamId: Int): Boolean {
        return db.channelDao().getChannelById(streamId)?.isFavorite ?: false
    }

    suspend fun toggleChannelFavorite(streamId: Int) {
        val ch = db.channelDao().getChannelById(streamId) ?: return
        val nowFavorite = !ch.isFavorite
        db.channelDao().setFavorite(streamId, nowFavorite)
        // Auto-assign a cable-style number to newly-favorited US channels — see
        // genreNumberBlockStart's kdoc for the block layout — and clear it again on unfavorite so
        // the number is free for reuse by the next favorite in that genre instead of climbing
        // forever. Scoped to US only: the vast majority of non-US categories already have small,
        // usable provider numbers.
        // Channel numbers are the household's (every profile sees them): only Primary's favorites
        // hand them out or take them back, so a Kids profile un-favoriting a channel can't wipe
        // the number Primary gave it.
        if (prefs.activeProfileId.first() != com.iptvapp.data.profile.Profile.PRIMARY_ID) return
        if (ch.customNum == null && nowFavorite && isUsCategory(ch.categoryId)) {
            val categoryName = db.categoryDao().getCategoryById(ch.categoryId ?: "")?.categoryName
            val blockStart = genreNumberBlockStart(categoryName)
            val blockEnd = blockStart + 99
            val next = (db.channelDao().getMaxCustomNumInRange(blockStart, blockEnd) ?: (blockStart - 1)) + 1
            db.channelDao().setCustomNum(streamId, next)
        } else if (!nowFavorite && ch.customNum != null) {
            db.channelDao().setCustomNum(streamId, null)
        }
    }

    // Same matching rules as HomeViewModel.isUsCategory (kept in sync manually — this lives here
    // too since the repository can't depend on a ViewModel, and toggleChannelFavorite needs it
    // for auto-numbering regardless of which screen the favorite came from).
    private suspend fun isUsCategory(categoryId: String?): Boolean {
        if (categoryId == null) return false
        val name = db.categoryDao().getCategoryById(categoryId)?.categoryName?.trim()?.uppercase()
            ?.replace(Regex("\\s*\\|\\s*"), "|") ?: return false
        return name.startsWith("US|") || name.contains("|US|") ||
            Regex("""(^|\|)USA\b""").containsMatchIn(name)
    }

    // Cable-style reserved blocks (100 numbers each) by genre, matched against the category name
    // using the same keyword taxonomy as GenreClassifier (Favorites' genre chips) — explicitly
    // requested layout: 2-99 Basic TV, 100s Movies, 200s Sports, 300s News, 400s Kids. Anything
    // that doesn't match one of those falls into a general 500s block rather than being refused a
    // number outright.
    private fun genreNumberBlockStart(categoryName: String?): Int {
        val name = categoryName?.lowercase() ?: return 500
        val movies = listOf("movie", "film", "cinema", "hbo", "showtime", "starz", "amc", "fx movie")
        val sports = listOf("sport", "espn", "nfl", "nba", "mlb", "nhl", "nascar", "tennis", "golf", "soccer", "football")
        val news = listOf("news", "cnn", "cnbc", "msnbc", "bbc", "fox news", "abc news", "nbc news")
        val kids = listOf("kid", "children", "child", "disney", "nickelodeon", "nick", "cartoon", "toon")
        return when {
            movies.any { name.contains(it) } -> 100
            sports.any { name.contains(it) } -> 200
            news.any { name.contains(it) } -> 300
            kids.any { name.contains(it) } -> 400
            else -> 2 // Basic TV / everything else, cable's traditional low-number range
        }
    }

    // One-time pass over channels favorited before the auto-numbering feature existed (v5.65) —
    // toggleChannelFavorite only assigns a number at the moment of favoriting, so anything already
    // favorited (including everything pulled in via Sync's Pull from Cloud) was sitting with no
    // customNum at all. Gated by PreferencesManager.favoriteNumbersBackfilled so this only ever
    // runs once; the caller (HomeViewModel.loadAll) checks that flag before calling this.
    // Batches per-genre counters in memory instead of calling getMaxCustomNumInRange per channel
    // (would be O(n) queries across n favorites, and races against itself within the same batch).
    suspend fun backfillFavoriteChannelNumbers() {
        val unnumbered = db.channelDao().getUnnumberedFavorites()
        if (unnumbered.isEmpty()) return
        val usOnly = unnumbered.filter { isUsCategory(it.categoryId) }
        val nextInBlock = mutableMapOf<Int, Int>()
        for (ch in usOnly) {
            val categoryName = db.categoryDao().getCategoryById(ch.categoryId ?: "")?.categoryName
            val blockStart = genreNumberBlockStart(categoryName)
            val blockEnd = blockStart + 99
            val floor = db.channelDao().getMaxCustomNumInRange(blockStart, blockEnd) ?: (blockStart - 1)
            val next = maxOf(nextInBlock[blockStart] ?: (floor + 1), floor + 1)
            db.channelDao().setCustomNum(ch.streamId, next)
            nextInBlock[blockStart] = next + 1
        }
    }

    suspend fun markChannelWatched(streamId: Int) {
        db.channelDao().updateLastWatched(streamId)
        db.channelDao().incrementViewCount(streamId)
    }

    suspend fun setChannelHidden(streamId: Int, hidden: Boolean) =
        db.channelDao().setHidden(streamId, hidden)

    fun getHiddenChannels(): Flow<List<ChannelEntity>> =
        db.channelDao().getHiddenChannels()

    // Unchunked at the DAO like the others below — no UI call site currently wires this up with
    // a large id list, but chunk anyway so it can't reproduce the same SQLite bound-variable
    // failure the moment it IS wired to a bulk-select action.
    suspend fun bulkSetFavorite(streamIds: List<Int>) {
        streamIds.chunked(500).forEach { db.channelDao().bulkSetFavorite(it) }
    }

    suspend fun bulkClearFavorite(streamIds: List<Int>) {
        streamIds.chunked(500).forEach { db.channelDao().bulkClearFavorite(it) }
    }

    // Chunked the same way deleteChannelsByIds' stale-channel sweep had to be — bulkSelectedIds
    // comes from bulk-select mode's selectAll(), which selects every channel currently shown for
    // that view/category, easily hundreds+ on a large provider. An unchunked IN (...) here hits
    // the same SQLite bound-variable ceiling (~999) that surfaced as a false "server timeout" on
    // the live-channel refresh — this path would fail just as silently/confusingly.
    suspend fun bulkHideChannels(streamIds: List<Int>) {
        streamIds.chunked(500).forEach { db.channelDao().bulkSetHidden(it) }
    }

    suspend fun bulkSetChannelManualGenre(streamIds: List<Int>, genre: String?) {
        streamIds.chunked(500).forEach { db.channelDao().bulkSetManualGenre(it, genre) }
    }

    fun getSimilarChannels(categoryId: String, excludeStreamId: Int): Flow<List<ChannelEntity>> =
        db.channelDao().getSimilarChannels(categoryId, excludeStreamId).kidsSafeIn("live", { it.name }, { it.categoryId })

    suspend fun setLiveCategoryFavorite(categoryId: String, isFavorite: Boolean) {
        if (isFavorite) {
            prefs.addFavoriteLiveCategoryId(categoryId)
        } else {
            prefs.removeFavoriteLiveCategoryId(categoryId)
        }
    }

    fun getFavoriteMergedCategoryIds(): Flow<Set<String>> = prefs.favoriteMergedCategoryIds

    // key is "$serverIndex:$categoryId" — plain categoryId collides across servers, same
    // reasoning as every other merged-provider composite key in this codebase.
    suspend fun setMergedCategoryFavorite(key: String, isFavorite: Boolean) {
        if (isFavorite) {
            prefs.addFavoriteMergedCategoryId(key)
        } else {
            prefs.removeFavoriteMergedCategoryId(key)
        }
    }

    // Hidden categories in Providers > Movies/Series — a separate concept from the above
    // favorite/pin one, see PreferencesManager.HIDDEN_MERGED_VOD_CATEGORY_IDS kdoc.
    fun getHiddenMergedVodCategoryIds(): Flow<Set<String>> = prefs.hiddenMergedVodCategoryIds
    suspend fun addHiddenMergedVodCategoryIds(keys: Set<String>) = prefs.addHiddenMergedVodCategoryIds(keys)
    suspend fun removeHiddenMergedVodCategoryId(key: String) = prefs.removeHiddenMergedVodCategoryId(key)

    fun getHiddenMergedSeriesCategoryIds(): Flow<Set<String>> = prefs.hiddenMergedSeriesCategoryIds
    suspend fun addHiddenMergedSeriesCategoryIds(keys: Set<String>) = prefs.addHiddenMergedSeriesCategoryIds(keys)
    suspend fun removeHiddenMergedSeriesCategoryId(key: String) = prefs.removeHiddenMergedSeriesCategoryId(key)

    suspend fun getLiveStreamUrl(streamId: Int): String {
        val channel = db.channelDao().getChannelById(streamId)
        if (channel?.streamUrl != null) return channel.streamUrl
        val format = prefs.preferredFormat.first()
        return urlBuilder().liveStreamUrl(streamId, format)
    }

    suspend fun getLiveStreamUrlForCast(streamId: Int): String {
        // Always build a fresh m3u8 URL â€” Chromecast Default Media Receiver only supports HLS.
        // streamUrl in DB may be .ts or bare (no extension) which Chromecast cannot play.
        return urlBuilder().liveStreamUrl(streamId, "m3u8")
    }

    suspend fun getLiveStreamUrlForRecording(streamId: Int): String {
        val channel = db.channelDao().getChannelById(streamId)
        if (channel?.streamUrl != null) return channel.streamUrl
        return urlBuilder().liveStreamUrl(streamId, "ts")
    }

    /** Just getMergedLiveStreamUrl (already .ts-forced for Xtream providers, already resolves an
     * m3u-type provider's stored per-channel URL) under a recording-specific name for symmetry
     * with getLiveStreamUrlForRecording. */
    suspend fun getMergedLiveStreamUrlForRecording(serverIndex: Int, streamId: Int): String =
        getMergedLiveStreamUrl(serverIndex, streamId)

    suspend fun fetchVodStreams(onProgress: (saved: Int, total: Int) -> Unit = { _, _ -> }): Resource<List<VodStream>> {
        if (prefs.loadsByGroup(creds())) return groupsAgain()
        val identity = primaryGuideIdentity()
        val b = urlBuilder(); val c = creds()
        // One movie refresh at a time. A newer one, or a provider switch, makes this write nothing.
        val outcome = primaryCatalog.runVod { still ->
            // Dispatchers.Default (v7.21): matching 100k+ titles against saved favorites and progress and
            // building their rows ran on the caller's thread — Main from the home screens.
            withContext(Dispatchers.Default) { safeApiCall {
                val startMs = android.os.SystemClock.elapsedRealtime()
                keepWhileAway(c.serverUrl, "movies") { db.vodDao().getCount() }
                val response = api.getVodStreams(b.apiUrl(), c.username, c.password)
                if (!response.isSuccessful) throw Exception("Server returned ${response.code()}")
                // Null is a bad body, not an empty catalog.
                val list = response.body() ?: throw Exception("Empty response")
                val fetchedMs = android.os.SystemClock.elapsedRealtime()
                if (!still() || !samePrimary(identity)) {
                    throw CatalogRefreshSuperseded()
                }
                checkActive()
                // A successful but empty list while movies are stored is a provider hiccup, not a
                // catalog with nothing in it: keep what is stored (see EmptyCatalogKept).
                if (list.isEmpty()) {
                    val stored = db.vodDao().getCount()
                    if (stored > 0) {
                        android.util.Log.w("PrimaryCatalog", "Provider returned an empty movie list; kept $stored stored titles")
                        throw EmptyCatalogKept("movies", stored)
                    }
                }
                // Without this, every VOD refresh (auto-refresh, pull-to-refresh, stale-cache
                // reload) silently un-favorited every movie and reset all watch progress back to
                // zero — @Upsert replaces the whole row, and a freshly-built VodEntity defaults
                // isFavorite/watchedMs/durationMs to their zero values. Same bug class already
                // fixed today for live channels (fetchLiveStreams) and merged channels
                // (refreshMergedChannels); VOD/series were the two remaining spots.
                val userData = db.vodDao().getUserData().associateBy { it.streamId }
                val wrote = primaryCatalog.replaceVod(list, { still() && samePrimary(identity) }, { item ->
                    movieRowOf(item, userData[item.streamId])
                }, onProgress)
                // Pending favorites are wiped when their owner is not the current login. A refresh
                // that already lost its turn must not call that, or a switch loses the carryover.
                if (!wrote || !still() || !samePrimary(identity)) {
                    throw CatalogRefreshSuperseded()
                }
                applyPendingPrimaryVodFavorites()
                // Progress that came before its movie did, or was saved while this was writing.
                watch.showWaiting()
                prefs.updateLauncherAvailability(c, "movie", list.asSequence().map { it.streamId }, db.vodDao().getInProgressVodRecent(20).map { it.streamId })
                logCatalogTiming("vod", list.size, startMs, fetchedMs)
                list
            } }
        }
        noteCatalogSize(c, "movie", outcome)
        return outcome ?: Resource.Error(CatalogRefreshSuperseded.MESSAGE, CatalogRefreshSuperseded())
    }

    /** A refresh where groups load by themselves: each is asked for anew when it's opened next. */
    private fun <T> groupsAgain(): Resource<T> {
        groupsLoaded.clear()
        return LoadsByGroup().let { Resource.Error(it.message.orEmpty(), it) }
    }

    suspend fun fetchVodCategories(): Resource<List<Category>> {
        val identity = primaryGuideIdentity()
        val b = urlBuilder(); val c = creds()
        val outcome = primaryCatalog.runVodCategories { still ->
            safeApiCall {
                keepWhileAway(c.serverUrl, "groups") { db.categoryDao().countByType("vod") }
                val response = api.getVodCategories(b.apiUrl(), c.username, c.password)
                if (!response.isSuccessful) throw Exception("Server returned ${response.code()}")
                val list = response.body() ?: throw Exception("Empty response")
                val unnamed = list.count { it.categoryName.isNullOrBlank() }
                if (com.iptvapp.BuildConfig.DEBUG) android.util.Log.d("VodDiag", "VOD category count: ${list.size}, unnamed: $unnamed")
                if (!still() || !samePrimary(identity)) {
                    throw CatalogRefreshSuperseded()
                }
                checkActive()
                prefs.saveGroupOrder(c, "vod", list)
                val wrote = primaryCatalog.replaceCategories("vod", list.map {
                    CategoryEntity(it.categoryId, it.categoryName, it.parentId, "vod")
                }) { still() && samePrimary(identity) }
                if (!wrote) throw CatalogRefreshSuperseded()
                list
            }
        }
        if (outcome is Resource.Success) noteMainGroupTitles("vod")
        return outcome ?: Resource.Error(CatalogRefreshSuperseded.MESSAGE, CatalogRefreshSuperseded())
    }

    fun getVodCategories(): Flow<List<CategoryEntity>> = db.categoryDao().getCategoriesByType("vod").kidsSafe({ it.categoryName })

    fun getVodByCategory(categoryId: String): Flow<List<VodEntity>> = db.vodDao().getVodByCategory(categoryId)

    /** All movies of some categories, and the favorites, with Kids-safe applied to the titles too. */
    fun moviesIn(categoryIds: List<String>): Flow<List<VodEntity>> {
        // Older Androids take no more than 999 values in one question.
        val parts = categoryIds.chunked(900).map { db.vodDao().getVodByCategories(it) }
        val all = if (parts.isEmpty()) kotlinx.coroutines.flow.flowOf(emptyList()) else parts.singleOrNull() ?: kotlinx.coroutines.flow.combine(parts) { it.toList().flatten() }
        return all.kidsSafeIn("vod", { it.name }, { it.categoryId })
    }
    fun favoriteMovies(): Flow<List<VodEntity>> = db.vodDao().getFavoriteVod().kidsSafeIn("vod", { it.name }, { it.categoryId })

    /** The newest [limit] movies of one category, for a row of posters (Kids-safe applies). */
    suspend fun movieRow(categoryId: String, limit: Int): List<VodEntity> {
        val newest = db.vodDao().getVodByCategoryLimited(categoryId, limit)
        val safe = kotlinx.coroutines.flow.flowOf(newest).kidsSafeIn("vod", { it.name }, { it.categoryId }).first()
        // Some were taken out for a Kids profile: the row fills up with older ones.
        return if (safe.size == newest.size || newest.size < limit) safe else moviesIn(listOf(categoryId)).first().take(limit)
    }

    // Movie Channels: one category's movies or series as a channel plays them (Kids-safe applies).
    suspend fun movieChannelMovies(categoryId: String, server: Int = -1): List<VodEntity> =
        if (server >= 0) movieChannelMergedMovies(server, categoryId).map(::asMainRow)
        else db.vodDao().getVodByCategory(categoryId).kidsSafeIn("vod", { it.name }, { it.categoryId }).first()

    /** Movies in [categoryIds] that may be holiday films (the Christmas channel narrows them further). */
    suspend fun movieChannelHolidayCandidates(categoryIds: List<String>, server: Int = -1): List<VodEntity> {
        val words = com.iptvapp.data.moviechannels.MovieGenres.HOLIDAY_SEARCH_WORDS
        if (server >= 0) return mergedMovieRows(server, categoryIds, "(" + words.joinToString(" OR ") { "name LIKE ?" } + ") ORDER BY added DESC, name ASC", words.map { "%$it%" })
        val rows = categoryIds.chunked(500).flatMap { ids ->
            val sql = "SELECT * FROM vod_streams WHERE categoryId IN (" + ids.joinToString(",") { "?" } + ") AND (" +
                words.joinToString(" OR ") { "name LIKE ?" } + ") ORDER BY added DESC, name ASC"
            val args: Array<Any?> = (ids + words.map { "%$it%" }).toTypedArray()
            db.vodDao().getVodRaw(androidx.sqlite.db.SimpleSQLiteQuery(sql, args))
        }
        return kotlinx.coroutines.flow.flowOf(rows).kidsSafeIn("vod", { it.name }, { it.categoryId }).first()
    }

    suspend fun movieChannelSeries(categoryId: String, server: Int = -1): List<SeriesEntity> =
        if (server >= 0) {
            if (server !in enabledExtraIndexes()) emptyList()
            else db.mergedSeriesDao().getByServerAndCategory(server, categoryId).kidsSafe({ it.name }, { it.categoryName }).first().map {
                SeriesEntity(seriesId = it.seriesId, name = it.name, cover = it.cover, plot = it.plot, genre = it.genre, rating = it.rating, categoryId = it.categoryId)
            }
        } else db.seriesDao().getSeriesByCategory(categoryId).kidsSafeIn("series", { it.name }, { it.categoryId }).first()

    // ── Movie Channels from Roost ──

    /** An extra provider's movie as the row Movie Channels works with. Its id is that provider's own. */
    private fun asMainRow(m: MergedVodEntity) = VodEntity(
        streamId = m.streamId, name = m.name, streamIcon = m.streamIcon, categoryId = m.categoryId, rating = m.rating,
        containerExtension = m.containerExtension, added = m.added,
    )

    /** One extra provider's movies in [categoryIds] that meet [where] (which may end in an order and a limit). */
    private suspend fun mergedMovieRows(server: Int, categoryIds: Collection<String>, where: String, args: List<Any>): List<VodEntity> {
        if (categoryIds.isEmpty() || server !in enabledExtraIndexes()) return emptyList()
        val sql = "SELECT * FROM merged_vod WHERE serverIndex = ? AND isHidden = 0 AND instr(?, char(31) || categoryId || char(31)) > 0 AND " + where
        val rows = db.mergedVodDao().getRaw(androidx.sqlite.db.SimpleSQLiteQuery(sql, (listOf<Any>(server, sqlSet(categoryIds)) + args).toTypedArray()))
        return kotlinx.coroutines.flow.flowOf(rows).kidsSafe({ it.name }, { it.categoryName }).first().map(::asMainRow)
    }

    /** The Roost Movie Channels can play from: [index] -1 when it is the main provider. [key]: a hash of its login. [on]: not switched off in Settings. */
    data class MovieChannelRoost(val index: Int, val key: String, val byGroup: Boolean, val on: Boolean)

    suspend fun movieChannelRoost(): MovieChannelRoost? = withContext(Dispatchers.IO) { roostForMovieChannels()?.let { (_, r) -> r } }

    private suspend fun roostForMovieChannels(): Pair<ConfiguredServer, MovieChannelRoost>? =
        allConfiguredServers().filter { it.type != "m3u" && prefs.isRoost(it.login()) }.minByOrNull { it.serverIndex }?.let {
            it to MovieChannelRoost(it.serverIndex, com.iptvapp.data.moviechannels.CustomChannelStore.hash("${it.serverUrl}\u0000${it.username}"), prefs.loadsByGroup(it.login()),
                on = it.serverIndex < 0 || prefs.movieChannelsFromRoost)
        }

    /** An extra provider's movie ("vod") or series groups with anything stored, in its own order. Kids-safe hides adult ones. */
    suspend fun movieChannelGroups(server: Int, kind: String): List<CategoryEntity> = withContext(Dispatchers.IO) {
        val login = allConfiguredServers().firstOrNull { it.serverIndex == server && server >= 0 }?.login() ?: return@withContext emptyList()
        val stored = if (kind == "vod") db.mergedVodDao().getCategorySummaries(server).first().map { it.categoryId to it.categoryName }
            else db.mergedSeriesDao().getCategorySummaries(server).first().map { it.categoryId to it.categoryName }
        val names = prefs.groupNames(login, kind)
        val order = names.keys.withIndex().associate { (i, id) -> id to i }
        val kids = prefs.kidsSafeMode.first()
        stored.mapNotNull { (id, name) -> id?.let { CategoryEntity(it, names[it]?.ifBlank { null } ?: name?.ifBlank { null } ?: "Category $it", 0, kind) } }
            .distinctBy { it.categoryId }
            // A group Roost no longer lists has nothing that plays.
            .filter { names.isEmpty() || it.categoryId in names }
            .filterNot { kids && com.iptvapp.util.KidsFilter.isAdult(it.categoryName) }
            .sortedBy { order[it.categoryId] ?: Int.MAX_VALUE }
    }

    /** What loading Roost's groups did. [finished]: every group was asked for, as far as this device has room. */
    data class RoostLibraryLoad(val loaded: Int, val finished: Boolean)

    private val roostLibraryMutex = Mutex()

    /**
     * Loads the groups Movie Channels are made of from a Roost that loads by group, one after another: those
     * never loaded, a day old, or all of them ([force]). [englishOnly]: only groups tagged US or English. Genre groups
     * come first. Stops when Roost doesn't answer, or when this device holds as much as it should; what was loaded stays.
     * Null when there is nothing to do here (no such Roost, or away from home, where its lists are short).
     */
    suspend fun loadRoostLibrary(englishOnly: Boolean, force: Boolean = false, progress: suspend (done: Int, of: Int) -> Unit = { _, _ -> }): RoostLibraryLoad? = roostLibraryMutex.withLock {
        withContext(Dispatchers.IO) {
            val (server, roost) = roostForMovieChannels() ?: return@withContext null
            if (!roost.byGroup || com.iptvapp.data.roost.ServerRoutes.listsAreShort(server.serverUrl)) return@withContext null
            val kids = prefs.kidsSafeMode.first()
            suspend fun groups(kind: String): List<Pair<String, String>> {
                val names = if (roost.index >= 0) prefs.groupNames(server.login(), kind).toList()
                    else db.categoryDao().getCategoriesByType(kind).first().map { it.categoryId to it.categoryName }
                val titles = prefs.groupTitles(server.login(), kind)
                val wanted = names.filter { (id, name) ->
                    titles[id] != 0 && (!englishOnly || com.iptvapp.util.CategoryLanguage.isEnglish(name)) && !(kids && com.iptvapp.util.KidsFilter.isAdult(name))
                }.sortedBy { (_, name) ->
                    val g = com.iptvapp.data.moviechannels.MovieGenres
                    (if (g.ALL.any { it.category.containsMatchIn(name) }) 0 else 2) + (if (g.is4k(name)) 1 else 0)
                }
                return withoutCopies(wanted, prefs.groupProviders(server.login(), kind).mapValues { it.value.source }, titles)
            }
            val all = groups("vod").map { Triple("vod", it.first, it.second) } + groups("series").map { Triple("series", it.first, it.second) }
            if (all.isEmpty()) return@withContext RoostLibraryLoad(0, finished = false)
            fun key(kind: String, id: String) = "${roost.key}|$kind|$id"
            val room = hashMapOf("vod" to ROOST_MOVIES_KEPT, "series" to ROOST_SERIES_KEPT)
            var loaded = 0; var missed = 0; var failedInARow = 0
            for ((i, group) in all.withIndex()) {
                val (kind, id) = group
                if (!stillThere(server)) return@withContext RoostLibraryLoad(loaded, finished = false)
                suspend fun stored() = when {
                    roost.index < 0 -> if (kind == "vod") db.vodDao().countInCategory(id) else db.seriesDao().countInCategory(id)
                    kind == "vod" -> db.mergedVodDao().countInCategory(roost.index, id)
                    else -> db.mergedSeriesDao().countInCategory(roost.index, id)
                }
                progress(i, all.size)
                val left = room.getValue(kind)
                val now = System.currentTimeMillis()
                val fresh = !force && now - prefs.roostGroupLoadedAt(key(kind, id)) in 0 until ROOST_GROUP_DAY_MS && stored() > 0
                // One known to be more than there is room for is left to be opened by hand.
                if (!fresh && left > 0 && (prefs.groupTitles(server.login(), kind)[id] ?: 0) <= left) {
                    var problem: Exception? = null
                    openGroup(roost.index, kind, id) { problem = it }
                    // Switched or removed while the group loaded: it may hold only a part of it.
                    if (!stillThere(server)) return@withContext RoostLibraryLoad(loaded, finished = false)
                    if (problem == null || problem is com.iptvapp.data.api.CatalogTooBig) {
                        prefs.setRoostGroupLoadedAt(key(kind, id), now)
                        failedInARow = 0
                        if (problem == null) loaded++
                    } else {
                        missed++
                        if (++failedInARow >= 3) return@withContext RoostLibraryLoad(loaded, finished = false)
                    }
                }
                room[kind] = left - stored()
            }
            prefs.dropRoostGroupsBefore(System.currentTimeMillis() - 30 * ROOST_GROUP_DAY_MS, all.mapTo(HashSet()) { key(it.first, it.second) })
            progress(all.size, all.size)
            // One group that never answers doesn't hold the others back.
            RoostLibraryLoad(loaded, finished = missed * 10 <= all.size)
        }
    }

    /** Movie and series categories that have anything in them. */
    suspend fun movieChannelFilledCategories(): Pair<Set<String>, Set<String>> =
        db.vodDao().getCategoryIdsWithVod().toSet() to db.seriesDao().getCategoryIdsWithSeries().toSet()

    /** Whether Kids-safe mode is on (Movie Channels keeps a line-up per setting). */
    suspend fun movieChannelKidsSafe(): Boolean = prefs.kidsSafeMode.first()

    /** Which login the main provider is (Movie Channels keeps running times per provider), or null. */
    suspend fun movieChannelProvider(): String? = primaryGuideIdentity()

    // ── My Channels (custom Movie Channels): bounded lookups, Kids-safe applied to every one ──

    /** The profile watching now: My Channels are kept per profile. */
    suspend fun movieChannelProfile(): String = prefs.activeProfileId.first()

    /** Movies by id, in no particular order (a channel puts them in its own). */
    suspend fun movieChannelMoviesByIds(ids: List<Int>): List<VodEntity> {
        if (ids.isEmpty()) return emptyList()
        val rows = ids.distinct().chunked(500).flatMap { db.vodDao().getVodByIds(it) }
        return kotlinx.coroutines.flow.flowOf(rows).kidsSafeIn("vod", { it.name }, { it.categoryId }).first()
    }

    /**
     * With [englishOnly] (Movie Channels' US ONLY switch), the [type] ("vod" / "series") categories
     * the provider tags US or EN; null means no filter, also when the provider tags none at all.
     */
    suspend fun movieChannelEnglishCategories(type: String, englishOnly: Boolean): Set<String>? {
        if (!englishOnly) return null
        return db.categoryDao().getCategoriesByType(type).first()
            .filter { com.iptvapp.util.CategoryLanguage.isEnglish(it.categoryName) }
            .map { it.categoryId }.toHashSet().ifEmpty { null }
    }

    /** The profile's favorite movies ([englishOnly]: only from US / EN categories). */
    suspend fun movieChannelFavoriteMovies(englishOnly: Boolean = false): List<VodEntity> {
        val allowed = movieChannelEnglishCategories("vod", englishOnly)
        return db.vodDao().getFavoriteVod().kidsSafeIn("vod", { it.name }, { it.categoryId }).first()
            .filter { allowed == null || it.categoryId in allowed }
    }

    /** Movies whose title has every word of [text] (a franchise: "Star Wars"), at most [limit]. */
    suspend fun movieChannelMoviesMatching(text: String, limit: Int, englishOnly: Boolean = false): List<VodEntity> {
        if (text.isBlank()) return emptyList()
        val cats = movieChannelEnglishCategories("vod", englishOnly)?.let(::sqlSet)
        val rows = db.vodDao().searchVodFiltered(ftsQuery(text), favoritesOnly = false, categoryIds = cats, streamIds = null, limit = limit)
        return kotlinx.coroutines.flow.flowOf(rows).kidsSafeIn("vod", { it.name }, { it.categoryId }).first()
    }

    /** Movies to pick from: [query]'s matches, or the newest when it's blank. At most [limit]. */
    suspend fun movieChannelPickMovies(query: String, limit: Int, englishOnly: Boolean = false): List<VodEntity> {
        val cats = movieChannelEnglishCategories("vod", englishOnly)?.let(::sqlSet)
        val rows = if (query.isBlank()) db.vodDao().getRecentlyAddedVodInCategories(cats, limit)
            else db.vodDao().searchVodFiltered(ftsQuery(query), favoritesOnly = false, categoryIds = cats, streamIds = null, limit = limit)
        return kotlinx.coroutines.flow.flowOf(rows).kidsSafeIn("vod", { it.name }, { it.categoryId }).first()
    }

    /** Series to pick from: [query]'s matches, or favorites then A–Z when it's blank. At most [limit]. */
    suspend fun movieChannelPickSeries(query: String, limit: Int, englishOnly: Boolean = false): List<SeriesEntity> {
        val cats = movieChannelEnglishCategories("series", englishOnly)?.let(::sqlSet)
        val rows = if (query.isBlank()) {
            val favs = db.seriesDao().getFavoriteSeriesInCategories(cats, limit)
            if (favs.size >= limit) favs
            else (favs + db.seriesDao().getSeriesFirstInCategories(cats, limit)).distinctBy { it.seriesId }.take(limit)
        } else db.seriesDao().searchSeriesInCategories(ftsQuery(query), cats, limit)
        return kotlinx.coroutines.flow.flowOf(rows).kidsSafeIn("series", { it.name }, { it.categoryId }).first()
    }

    /** Movies in [categoryIds] whose title states a year of [decade] ("Heat (1995)"), at most [limit]. */
    suspend fun movieChannelMoviesOfDecade(decade: Int, categoryIds: Collection<String>, limit: Int, server: Int = -1): List<VodEntity> {
        if (categoryIds.isEmpty()) return emptyList()
        val p = (decade / 10).toString()
        // Any title holding a year of the decade: brackets with spaces, any dash, "- 1995 4K". The
        // title's year is then read properly (MovieFacts.yearFromTitle), so a stray number is dropped.
        val any = "%${p}_%"
        // Kept in the same fixed, scattered order as the main provider's, so a cap doesn't favor A to M.
        if (server >= 0) return mergedMovieRows(server, categoryIds, "name LIKE ? ORDER BY (streamId * 1103515245 + 12345) % 2147483648 LIMIT ?", listOf(any, limit))
        val rows = db.vodDao().getVodNamedWithYear(any, any, any, sqlSet(categoryIds), limit)
        return kotlinx.coroutines.flow.flowOf(rows).kidsSafeIn("vod", { it.name }, { it.categoryId }).first()
    }

    // ── My Channels on extra providers (Settings → Providers), enabled Xtream ones only ──

    /** An extra provider My Channels can play from: its index, a hash of its login (never the login) and its name. */
    data class MovieChannelServer(val index: Int, val key: String, val nickname: String)

    /** The enabled extra Xtream providers, in order. */
    suspend fun movieChannelExtraServers(): List<MovieChannelServer> =
        allConfiguredServers().filter { it.serverIndex >= 0 && it.type == "xtream" }.map {
            MovieChannelServer(it.serverIndex, com.iptvapp.data.moviechannels.CustomChannelStore.hash("${it.serverUrl}\u0000${it.username}"), it.nickname)
        }

    /** What downloading the extra providers' movies and series did, per provider name. */
    data class ExtraCatalogResult(
        val ran: Boolean,
        val movies: Map<String, Int> = emptyMap(),
        val series: Map<String, Int> = emptyMap(),
        /** Provider name to a short reason; never a URL or login. */
        val failed: Map<String, String> = emptyMap(),
    ) {
        val stored: Boolean get() = movies.values.any { it > 0 } || series.values.any { it > 0 }
    }

    private val extraCatalogMutex = Mutex()

    /**
     * Downloads the enabled extra Xtream providers' movies and series, which Movie Channels and My
     * Channels play from (otherwise only a manual refresh on the Providers tab downloads them).
     * Unless [force], it runs only when a provider has none stored (at most every half hour) or
     * a day has passed since the last full success, and it leaves out a list that was too big for
     * this device lately ([catalogWasTooBig]). One provider and one list at a time, so a
     * TV box isn't holding two big catalogs at once.
     */
    suspend fun refreshExtraCatalogs(force: Boolean, timeoutMs: Long = 180_000, onStart: () -> Unit = {}): ExtraCatalogResult = extraCatalogMutex.withLock {
        val servers = movieChannelExtraServers()
        if (servers.isEmpty()) return@withLock ExtraCatalogResult(ran = false)
        val now = System.currentTimeMillis()
        // One that loads by group has what it needs once its groups are known; the daily refresh keeps those current.
        val byGroup = allConfiguredServers().filter { it.serverIndex >= 0 && prefs.loadsByGroup(it.login()) }
        fun known(kind: String) = byGroup.filter { prefs.groupNames(it.login(), kind).isNotEmpty() }.map { it.serverIndex }
        val haveMovies = db.mergedVodDao().serverIndexesStored().toSet() + known("vod")
        val haveSeries = db.mergedSeriesDao().serverIndexesStored().toSet() + known("series")
        // Lists not worth trying again yet, as "index kind".
        val tooBig = if (force) emptySet() else allConfiguredServers().flatMap { s ->
            listOf("movie", "series").filter { prefs.catalogWasTooBig(s.login(), it) }.map { "${s.serverIndex} $it" }
        }.toSet()
        if (!force) {
            if (servers.all { "${it.index} movie" in tooBig && "${it.index} series" in tooBig }) return@withLock ExtraCatalogResult(ran = false)
            val missing = servers.any { (it.index !in haveMovies && "${it.index} movie" !in tooBig) || (it.index !in haveSeries && "${it.index} series" !in tooBig) }
            if (!extraCatalogDue(now, prefs.lastExtraCatalogRefresh.first(), prefs.lastExtraCatalogAttempt.first(), missing)) {
                return@withLock ExtraCatalogResult(ran = false)
            }
        }
        prefs.setLastExtraCatalogAttempt(now)
        onStart()
        val movies = LinkedHashMap<String, Int>()
        val series = LinkedHashMap<String, Int>()
        val failed = LinkedHashMap<String, String>()
        for (s in servers) {
            if ("${s.index} movie" !in tooBig) {
                var moviesNow = 0
                val vodError = refreshMergedVod(s.index, timeoutMs) { _, _, n -> moviesNow = n }[s.index]
                if (vodError != null) failed[s.nickname] = "movies " + shortReason(vodError) else if (byGroup.none { it.serverIndex == s.index }) movies[s.nickname] = moviesNow
            }
            if ("${s.index} series" in tooBig) continue
            var seriesNow = 0
            val seriesError = refreshMergedSeries(s.index, timeoutMs) { _, _, n -> seriesNow = n }[s.index]
            if (seriesError != null) {
                failed[s.nickname] = listOfNotNull(failed[s.nickname], "series " + shortReason(seriesError)).joinToString(", ")
            } else if (byGroup.none { it.serverIndex == s.index }) series[s.nickname] = seriesNow
        }
        if (failed.isEmpty()) prefs.setLastExtraCatalogRefresh(now)
        ExtraCatalogResult(ran = true, movies = movies, series = series, failed = failed)
    }

    private suspend fun enabledExtraIndexes(): Set<Int> = movieChannelExtraServers().mapTo(HashSet()) { it.index }

    private suspend fun englishOk(englishOnly: Boolean): (String?) -> Boolean =
        if (!englishOnly) { _ -> true } else { name -> com.iptvapp.util.CategoryLanguage.isEnglish(name.orEmpty()) }

    /**
     * Smart Channels: the main provider's movies after id [after], at most [limit] read (Kids-safe
     * applied after reading), and the id to read on from (null at the end).
     */
    suspend fun movieChannelMoviePage(after: Int, limit: Int): Pair<List<VodEntity>, Int?> {
        val rows = db.vodDao().getVodPageAfter(after, limit)
        val next = if (rows.size < limit) null else rows.last().streamId
        return kotlinx.coroutines.flow.flowOf(rows).kidsSafeIn("vod", { it.name }, { it.categoryId }).first() to next
    }

    /** [movieChannelMoviePage] for one enabled extra provider. */
    suspend fun movieChannelMergedMoviePage(serverIndex: Int, after: Int, limit: Int): Pair<List<MergedVodEntity>, Int?> {
        if (serverIndex !in enabledExtraIndexes()) return emptyList<MergedVodEntity>() to null
        val rows = db.mergedVodDao().getPageAfter(serverIndex, after, limit)
        val next = if (rows.size < limit) null else rows.last().streamId
        return kotlinx.coroutines.flow.flowOf(rows).kidsSafe({ it.name }, { it.categoryName }).first() to next
    }

    /** One extra provider's movies by id (Kids-safe applied). */
    suspend fun movieChannelMergedMoviesByIds(serverIndex: Int, ids: List<Int>): List<MergedVodEntity> {
        if (ids.isEmpty() || serverIndex !in enabledExtraIndexes()) return emptyList()
        val rows = ids.distinct().chunked(500).flatMap { db.mergedVodDao().getByIndexAndIds(serverIndex, it) }
        return kotlinx.coroutines.flow.flowOf(rows).kidsSafe({ it.name }, { it.categoryName }).first()
    }

    /** One extra provider's series by id (Kids-safe applied). */
    suspend fun movieChannelMergedSeriesByIds(serverIndex: Int, ids: List<Int>): List<MergedSeriesEntity> {
        if (ids.isEmpty() || serverIndex !in enabledExtraIndexes()) return emptyList()
        val rows = ids.distinct().chunked(500).flatMap { db.mergedSeriesDao().getByIndexAndIds(serverIndex, it) }
        return kotlinx.coroutines.flow.flowOf(rows).kidsSafe({ it.name }, { it.categoryName }).first()
    }

    /** Favorite movies on the enabled extra providers ([englishOnly]: US / EN categories only). */
    suspend fun movieChannelMergedFavoriteMovies(englishOnly: Boolean = false): List<MergedVodEntity> {
        val on = enabledExtraIndexes()
        val ok = englishOk(englishOnly)
        return db.mergedVodDao().getAllFavorites().kidsSafe({ it.name }, { it.categoryName }).first()
            .filter { it.serverIndex in on && ok(it.categoryName) }
    }

    /** Extra-provider movies whose title has every word of [text], at most [limit]. */
    suspend fun movieChannelMergedMoviesMatching(text: String, limit: Int, englishOnly: Boolean = false): List<MergedVodEntity> {
        if (text.isBlank()) return emptyList()
        val on = enabledExtraIndexes()
        if (on.isEmpty()) return emptyList()
        val ok = englishOk(englishOnly)
        val rows = db.mergedVodDao().searchFiltered(ftsQuery(text), favoritesOnly = false, categoryNames = null, limit = limit)
        return kotlinx.coroutines.flow.flowOf(rows).kidsSafe({ it.name }, { it.categoryName }).first()
            .filter { it.serverIndex in on && ok(it.categoryName) }
    }

    /** One extra provider's movies in one category. */
    suspend fun movieChannelMergedMovies(serverIndex: Int, categoryId: String): List<MergedVodEntity> {
        if (serverIndex !in enabledExtraIndexes()) return emptyList()
        return db.mergedVodDao().getByServerAndCategory(serverIndex, categoryId).kidsSafe({ it.name }, { it.categoryName }).first()
    }

    /** The movie categories of the enabled extra providers: (index, category id, name). Kids-safe hides adult ones. */
    suspend fun movieChannelMergedCategories(): List<Triple<Int, String, String>> {
        val kids = prefs.kidsSafeMode.first()
        return movieChannelExtraServers().flatMap { s ->
            db.mergedVodDao().getCategorySummaries(s.index).first().mapNotNull { c ->
                val id = c.categoryId ?: return@mapNotNull null
                val name = c.categoryName?.trim().orEmpty().ifEmpty { "Category $id" }
                if (kids && com.iptvapp.util.KidsFilter.isAdult(name)) null else Triple(s.index, id, name)
            }
        }
    }

    /** Extra-provider movies to pick from: [query]'s matches, or the newest when it's blank. */
    suspend fun movieChannelMergedPickMovies(query: String, limit: Int, englishOnly: Boolean = false): List<MergedVodEntity> {
        val on = enabledExtraIndexes()
        if (on.isEmpty()) return emptyList()
        val ok = englishOk(englishOnly)
        val rows = if (query.isBlank()) db.mergedVodDao().getRecentlyAddedLimited(limit * 2)
            else db.mergedVodDao().searchFiltered(ftsQuery(query), favoritesOnly = false, categoryNames = null, limit = limit * 2)
        return kotlinx.coroutines.flow.flowOf(rows).kidsSafe({ it.name }, { it.categoryName }).first()
            .filter { it.serverIndex in on && ok(it.categoryName) }.take(limit)
    }

    /** Extra-provider series to pick from: [query]'s matches, or favorites then A–Z when it's blank. */
    suspend fun movieChannelMergedPickSeries(query: String, limit: Int, englishOnly: Boolean = false): List<MergedSeriesEntity> {
        val on = enabledExtraIndexes()
        if (on.isEmpty()) return emptyList()
        val ok = englishOk(englishOnly)
        val rows = if (query.isBlank()) db.mergedSeriesDao().getFirstLimited(limit * 2)
            else db.mergedSeriesDao().search(ftsQuery(query)).first()
        return kotlinx.coroutines.flow.flowOf(rows).kidsSafe({ it.name }, { it.categoryName }).first()
            .filter { it.serverIndex in on && ok(it.categoryName) }.take(limit)
    }

    /** An extra provider's movie details (running time, release date), asked with that provider's login. */
    suspend fun fetchMergedVodInfo(serverIndex: Int, vodId: Int): Resource<VodInfo> {
        val server = allConfiguredServers().firstOrNull { it.serverIndex == serverIndex && it.type == "xtream" }
            ?: return Resource.Error("Server no longer configured")
        val b = XtreamUrlBuilder(server.serverUrl, server.username, server.password)
        return safeApiCall {
            val response = api.getVodInfo(b.apiUrl(), server.username, server.password, vodId = vodId)
            if (!response.isSuccessful) throw Exception("Server returned ${response.code()}")
            response.body() ?: throw Exception("Empty response")
        }
    }

    /** Series by id. */
    suspend fun movieChannelSeriesByIds(ids: List<Int>): List<SeriesEntity> {
        if (ids.isEmpty()) return emptyList()
        val rows = ids.distinct().chunked(500).flatMap { db.seriesDao().getSeriesByIds(it) }.filterNot { it.isHidden }
        return kotlinx.coroutines.flow.flowOf(rows).kidsSafeIn("series", { it.name }, { it.categoryId }).first()
    }
    fun getFavoriteVod(): Flow<List<VodEntity>> = db.vodDao().getFavoriteVod()

    suspend fun getVodStreamUrl(streamId: Int, containerExtension: String): String =
        urlBuilder().vodStreamUrl(streamId, containerExtension)

    fun getAllVod(): Flow<List<VodEntity>> = db.vodDao().getAllVod().kidsSafeIn("vod", { it.name }, { it.categoryId })
    fun getVodFirstPage(): Flow<List<VodEntity>> = db.vodDao().getVodFirstPage().kidsSafeIn("vod", { it.name }, { it.categoryId })

    fun getRecentlyAddedVod(): Flow<List<VodEntity>> = db.vodDao().getRecentlyAddedVod().kidsSafeIn("vod", { it.name }, { it.categoryId })
    fun getRecentlyAddedMergedVod(): Flow<List<MergedVodEntity>> = db.mergedVodDao().getRecentlyAdded().kidsSafe({ it.name }, { it.categoryName })

    fun searchVod(query: String): Flow<List<VodEntity>> = db.vodDao().searchVod(ftsQuery(query)).kidsSafeIn("vod", { it.name }, { it.categoryId })

    /** Result of falling back to a title search on the joining member's own catalog, when a Watch
     * Party's exact catalog id doesn't resolve there (see WatchPartyContent kdoc — VOD ids are
     * per-provider and don't carry over). [serverIndex] is -1 for a primary-provider match. */
    data class WatchPartyVodMatch(
        val serverIndex: Int,
        val streamId: Int,
        val title: String,
        val containerExtension: String
    )

    /** Reduces a VOD title down to just its real title words for cross-provider matching — used
     * by BOTH the FTS4-backed primary search and the LIKE-backed merged search (see
     * findWatchPartyVodMatches). Originally this only stripped the leading language prefix for
     * the FTS4 path, on the assumption its per-token matching would tolerate the rest — but FTS4
     * requires EVERY token in the query to prefix-match (see ftsQuery's own kdoc, it's AND
     * semantics, not "any token"), so a title like "(r) 22 Jump Street (2014) [1080p]" produces
     * tokens for "(r)"/"(2014)"/"[1080p]" that a provider's own plainer "22 Jump Street" listing
     * has no corresponding tokens for at all — those extra tokens make the WHOLE query fail to
     * match, not just narrow it down. Strips: a leading language/region prefix, any parenthesized
     * or bracketed content anywhere in the title (ratings, years, quality tags, whatever a
     * provider stuffs in there), and all punctuation — leaving just the bare title words either
     * search backend can then match against loosely. (The rules live in MovieSearch, which the
     * TV Movies search shares.) */
    fun normalizeVodTitleForSearch(rawTitle: String): String = com.iptvapp.util.MovieSearch.normalizeTitle(rawTitle)

    /**
     * The TV Movies search: the main provider and every other provider at once, one lookup each
     * through the title indexes (not a scan of the loaded catalog, which may still be loading).
     * Words typed joined ("spiderman"), which the indexes can't match as typed, are found among
     * titles with a word starting like the query ("spid*") when the indexes found little.
     * Unranked: see MovieSearch.rank.
     */
    suspend fun searchMoviesEverywhere(raw: String, filter: MovieSearchFilter): Pair<List<VodEntity>, List<MergedVodEntity>> {
        val words = normalizeVodTitleForSearch(raw)
        if (words.isEmpty()) return emptyList<VodEntity>() to emptyList()
        val categoryIds = filter.categoryIds?.let(::sqlSet)
        val streamIds = filter.streamIds?.let { ids -> sqlSet(ids.map { it.toString() }) }
        val categoryNames = filter.otherCategoryNames?.let(::sqlSet)
        val primaryOf = { fts: String, limit: Int ->
            suspend { db.vodDao().searchVodFiltered(fts, filter.favoritesOnly, categoryIds, streamIds, limit) }
        }
        val mergedOf = { fts: String, limit: Int ->
            suspend {
                if (filter.includeOtherProviders) db.mergedVodDao().searchFiltered(fts, filter.favoritesOnly, categoryNames, limit)
                else emptyList()
            }
        }
        val fts = ftsQuery(words)
        val primary = primaryOf(fts, 5_000)().toMutableList()
        val merged = mergedOf(fts, 5_000)().toMutableList()
        val compact = com.iptvapp.util.MovieSearch.compact(raw)
        if (compact.length >= 4 && primary.size + merged.size < 30) {
            val joined = { name: String -> com.iptvapp.util.MovieSearch.compact(name).contains(compact) }
            val seenPrimary = primary.mapTo(HashSet()) { it.streamId }
            val seenMerged = merged.mapTo(HashSet()) { it.serverIndex to it.streamId }
            for (start in joinedWordQueries(compact)) {
                primaryOf(start, 3_000)().filterTo(primary) { joined(it.name) && seenPrimary.add(it.streamId) }
                mergedOf(start, 3_000)().filterTo(merged) { joined(it.name) && seenMerged.add(it.serverIndex to it.streamId) }
            }
        }
        return primary to merged
    }

    /**
     * What the TV Movies search may return, applied in the database before its cap. Null is no
     * limit: [categoryIds] / [streamIds] for the main provider, [otherCategoryNames] for other
     * providers, which are left out entirely unless [includeOtherProviders].
     */
    data class MovieSearchFilter(
        val favoritesOnly: Boolean = false,
        val categoryIds: Collection<String>? = null,
        val streamIds: Collection<Int>? = null,
        val includeOtherProviders: Boolean = true,
        val otherCategoryNames: Collection<String>? = null
    )

    /**
     * Index lookups that find a title typed with its words joined ([compact], e.g. "antman"):
     * the index only knows whole words, so these cover where the first word could end. A first
     * word of 4+ letters starts like the query ("spid*" for Spider-Man); a shorter one is the
     * first 1–3 letters followed by a word starting with the next ones ("ant* man*" for Ant-Man,
     * "x* men*" for X-Men). The caller keeps only titles whose letters contain [compact].
     */
    internal fun joinedWordQueries(compact: String): List<String> = buildList {
        add("${compact.take(4)}*")
        for (firstWord in 1..3) {
            val rest = compact.drop(firstWord)
            if (rest.length >= 2) add("${compact.take(firstWord)}* ${rest.take(3)}*")
        }
    }

    /** Every other provider's category names (for the English-only filter). */
    suspend fun otherProviderMovieCategoryNames(): List<String> =
        db.mergedVodDao().getCategoryNames().map { it.orEmpty() }

    // The SQL side of VodDao.searchVodFiltered's set parameters: each value wrapped in char(31).
    private fun sqlSet(values: Collection<String>): String {
        val sep = '\u001F'
        return values.joinToString(separator = "$sep", prefix = "$sep", postfix = "$sep")
    }

    /** Searches this device's own catalogs (primary + every merged/secondary provider) for VOD
     * titles matching [hostTitle], for the Watch Party "different provider, same movie under a
     * different catalog id" fallback. One-shot (not a Flow) since this is a single lookup at join
     * time, not a live search list. Callers should pass the host's ORIGINAL title (not pre-
     * normalized) — normalizeVodTitleForSearch is applied here for both search backends. */
    suspend fun findWatchPartyVodMatches(hostTitle: String): List<WatchPartyVodMatch> {
        val query = normalizeVodTitleForSearch(hostTitle)
        val local = searchVod(query).first().map {
            WatchPartyVodMatch(-1, it.streamId, it.name, it.containerExtension)
        }
        val merged = searchMergedVod(query).first().map {
            WatchPartyVodMatch(it.serverIndex, it.streamId, it.name, it.containerExtension)
        }
        return local + merged
    }

    /** Result of falling back to a series-name search + season/episode lookup, when a Watch
     * Party episode's exact seriesId/episodeId doesn't resolve on the joining member's own
     * provider. [serverIndex] is -1 for a primary-provider match. */
    data class WatchPartyEpisodeMatch(
        val serverIndex: Int,
        val seriesId: Int,
        val seriesTitle: String,
        val episodeId: String,
        val containerExtension: String
    )

    /** Searches this device's own catalogs for a series matching [seriesName], then for each
     * series match found, fetches its episode list and looks for the specific [seasonNum]/
     * [episodeNum] the party is on — same "different provider, same content under a different
     * catalog id" problem findWatchPartyVodMatches solves for movies, adapted for series: an
     * episode's identity can't be searched directly (there's no episode-level search index), so
     * this has to go series → episode list → season/episode number, one fetchSeriesInfo/
     * fetchMergedSeriesInfo call per series match. Bounded to the first few series matches (not
     * every one FTS4/LIKE returns) since each one is a real network call, not a local query —
     * unlike VOD matching, this can't stay a single cheap DB search. */
    suspend fun findWatchPartyEpisodeMatch(seriesName: String, seasonNum: Int, episodeNum: Int): List<WatchPartyEpisodeMatch> {
        val query = normalizeVodTitleForSearch(seriesName)
        val localSeries = searchSeries(query).first().take(5)
        val mergedSeries = searchMergedSeries(query).first().take(5)

        val results = mutableListOf<WatchPartyEpisodeMatch>()
        for (series in localSeries) {
            val info = (fetchSeriesInfo(series.seriesId) as? Resource.Success)?.data ?: continue
            val episode = info.episodes?.values?.flatten()
                ?.firstOrNull { it.season == seasonNum && it.episodeNum == episodeNum } ?: continue
            results += WatchPartyEpisodeMatch(-1, series.seriesId, series.name, episode.id, episode.containerExtension)
        }
        for (series in mergedSeries) {
            val info = (fetchMergedSeriesInfo(series.serverIndex, series.seriesId) as? Resource.Success)?.data ?: continue
            val episode = info.episodes?.values?.flatten()
                ?.firstOrNull { it.season == seasonNum && it.episodeNum == episodeNum } ?: continue
            results += WatchPartyEpisodeMatch(series.serverIndex, series.seriesId, series.name, episode.id, episode.containerExtension)
        }
        return results
    }

    fun searchSeries(query: String): Flow<List<SeriesEntity>> = db.seriesDao().searchSeries(ftsQuery(query)).kidsSafeIn("series", { it.name }, { it.categoryId })

    suspend fun fetchSeries(onProgress: (saved: Int, total: Int) -> Unit = { _, _ -> }): Resource<List<Series>> {
        if (prefs.loadsByGroup(creds())) { fetchSeriesCategories(); return groupsAgain() }
        val identity = primaryGuideIdentity()
        val b = urlBuilder(); val c = creds()
        // One series refresh at a time. A newer one, or a provider switch, makes this write nothing.
        val outcome = primaryCatalog.runSeries { still ->
            // Dispatchers.Default (v7.21) — same reason as fetchVodStreams.
            withContext(Dispatchers.Default) { safeApiCall {
                val startMs = android.os.SystemClock.elapsedRealtime()
                keepWhileAway(c.serverUrl, "series") { db.seriesDao().getCount() }
                val response = api.getSeries(b.apiUrl(), c.username, c.password)
                if (!response.isSuccessful) throw Exception("Server returned ${response.code()}")
                val list = response.body() ?: throw Exception("Empty response")
                val fetchedMs = android.os.SystemClock.elapsedRealtime()
                if (!still() || !samePrimary(identity)) {
                    throw CatalogRefreshSuperseded()
                }
                checkActive()
                // Same empty-list guard as fetchVodStreams.
                if (list.isEmpty()) {
                    val stored = db.seriesDao().getCount()
                    if (stored > 0) {
                        android.util.Log.w("PrimaryCatalog", "Provider returned an empty series list; kept $stored stored titles")
                        throw EmptyCatalogKept("series", stored)
                    }
                }
                // Same preserve-across-refresh fix as fetchVodStreams above — without it, every
                // series refresh silently un-favorited every show and reset watch progress.
                val userData = db.seriesDao().getUserData().associateBy { it.seriesId }
                val wrote = primaryCatalog.replaceSeries(list, { still() && samePrimary(identity) }, { item ->
                    seriesRowOf(item, userData[item.seriesId])
                }, onProgress)
                // Same as movies: do not consume pending series favorites after this refresh lost its turn.
                if (!wrote || !still() || !samePrimary(identity)) {
                    throw CatalogRefreshSuperseded()
                }
                applyPendingPrimarySeriesFavorites()
                watch.showWaiting()
                prefs.updateLauncherAvailability(c, "series", list.asSequence().map { it.seriesId }, db.seriesDao().launcherRecent().map { it.seriesId })
                logCatalogTiming("series", list.size, startMs, fetchedMs)
                list
            } }
        }
        noteCatalogSize(c, "series", outcome)
        return outcome ?: Resource.Error(CatalogRefreshSuperseded.MESSAGE, CatalogRefreshSuperseded())
    }

    fun getAllSeries(): Flow<List<SeriesEntity>> = db.seriesDao().getAllSeries().kidsSafeIn("series", { it.name }, { it.categoryId })
    fun getHiddenSeries(): Flow<List<SeriesEntity>> = db.seriesDao().getHiddenSeries()
    // Same selectAll()-driven bulk-select shape as bulkHideChannels above — chunked for the same
    // reason.
    suspend fun bulkHideSeries(seriesIds: List<Int>) {
        seriesIds.chunked(500).forEach { db.seriesDao().bulkSetHidden(it) }
    }
    suspend fun unhideSeries(seriesId: Int) = db.seriesDao().setUnhidden(seriesId)

    suspend fun setSeriesFavorite(seriesId: Int, isFavorite: Boolean) = db.seriesDao().setFavorite(seriesId, isFavorite)

    suspend fun setVodFavorite(streamId: Int, isFavorite: Boolean) = db.vodDao().setFavorite(streamId, isFavorite)
    suspend fun getVodByStreamId(streamId: Int) = db.vodDao().getVodByStreamId(streamId)

    suspend fun fetchSeriesCategories(): Resource<List<Category>> {
        val identity = primaryGuideIdentity()
        val b = urlBuilder(); val c = creds()
        val outcome = primaryCatalog.runSeriesCategories { still ->
            safeApiCall {
                keepWhileAway(c.serverUrl, "groups") { db.categoryDao().countByType("series") }
                val response = api.getSeriesCategories(b.apiUrl(), c.username, c.password)
                if (!response.isSuccessful) throw Exception("Server returned ${response.code()}")
                val list = response.body() ?: throw Exception("Empty response")
                if (!still() || !samePrimary(identity)) {
                    throw CatalogRefreshSuperseded()
                }
                checkActive()
                prefs.saveGroupOrder(c, "series", list)
                val wrote = primaryCatalog.replaceCategories("series", list.map {
                    CategoryEntity(it.categoryId, it.categoryName, it.parentId, "series")
                }) { still() && samePrimary(identity) }
                if (!wrote) throw CatalogRefreshSuperseded()
                list
            }
        }
        if (outcome is Resource.Success) noteMainGroupTitles("series")
        return outcome ?: Resource.Error(CatalogRefreshSuperseded.MESSAGE, CatalogRefreshSuperseded())
    }

    fun getSeriesCategories(): Flow<List<CategoryEntity>> = db.categoryDao().getCategoriesByType("series").kidsSafe({ it.categoryName })

    suspend fun fetchEpg(streamId: Int): Resource<List<EpgEntity>> {
        val b = urlBuilder(); val c = creds()
        // The user chose this channel's guide channel (EPG Health): the provider's own short
        // guide is its old mapping, so it isn't written next to the corrected listings.
        if (hasEpgGuideCorrection(-1, streamId)) return Resource.Success(emptyList())
        return safeApiCall {
            val response = api.getShortEpg(b.apiUrl(), c.username, c.password, streamId = streamId)
            if (!response.isSuccessful) throw Exception("Server returned ${response.code()}")
            val list = response.body()?.epgListings ?: emptyList()
            val entities = list.map {
                EpgEntity(
                    id = it.id,
                    streamId = streamId,
                    title = decodeBase64(it.title),
                    description = decodeBase64(it.description),
                    startTimestamp = it.startTimestamp,
                    stopTimestamp = it.stopTimestamp,
                    nowPlaying = it.nowPlaying,
                    hasArchive = it.hasArchive
                )
            }
            val beforeSnapshot = snapshotFavoriteEpg(-1, listOf(streamId))
            // Rechecked under the slot's lock: a correction applied while this was downloading wins.
            val written = xmltvGuideWriter.locked(-1) {
                if (hasEpgGuideCorrection(-1, streamId)) false else { db.epgDao().upsertEpg(entities); true }
            }
            if (!written) return@safeApiCall emptyList()
            recordFavoriteEpgDiffs(-1, beforeSnapshot)
            entities
        }
    }

    /**
     * Feature B (EPG Diff Alerts): snapshots the current epg_entries rows for the given
     * streamIds, but ONLY for ones that are favorited — the task scope is "favorite/starred
     * channels only". Called BEFORE an upsert that may replace/delete those rows, so the
     * post-upsert comparison in recordFavoriteEpgDiffs has something to diff against. Returns an
     * empty map (cheap no-op) when none of the given streamIds are favorited.
     */
    private suspend fun snapshotFavoriteEpg(serverIndex: Int, streamIds: List<Int>): Map<Int, List<EpgEntity>> {
        if (streamIds.isEmpty()) return emptyMap()
        val favoriteIds: Set<Int> = if (serverIndex == -1) {
            db.channelDao().getFavoriteChannelIds().toSet()
        } else {
            db.mergedChannelDao().getAllForServer(serverIndex).filter { it.isFavorite }.map { it.streamId }.toSet()
        }
        val relevant = streamIds.filter { it in favoriteIds }
        if (relevant.isEmpty()) return emptyMap()
        // Chunked at 900 to stay under SQLite's bound-variable limit — matches
        // getEpgForStreams(streamIds: List<Int>)'s own chunking below, which this bypassed by
        // calling the raw DAO method with serverIndex directly instead.
        return relevant.chunked(900).flatMap { chunk -> db.epgDao().getEpgForStreams(chunk, serverIndex).first() }
            .groupBy { it.streamId }
    }

    /**
     * Feature B: compares each favorited channel's EPG snapshot (captured by snapshotFavoriteEpg
     * right before the upsert that just ran) against what's in epg_entries now, and records
     * exactly two kinds of change as a new EpgDiffAlertEntity row:
     *  1) same time-slot (identical start+stop timestamp) but a different title -> program changed
     *  2) a title that existed in the old snapshot but has no matching (start,stop,title) row in
     *     the new set at all -> show pulled (newTitle = null)
     * No-ops entirely if `before` is empty (nothing favorited was in this batch).
     */
    private val MAX_DIFFS_PER_CHANNEL = 8

    private suspend fun recordFavoriteEpgDiffs(serverIndex: Int, before: Map<Int, List<EpgEntity>>) {
        if (before.isEmpty()) return
        val now = System.currentTimeMillis()
        before.forEach { (streamId, oldEntries) ->
            val newEntries = db.epgDao().getEpgForStream(streamId, serverIndex).first()
            val newBySlot = newEntries.associateBy { it.startTimestamp to it.stopTimestamp }
            val newTitles = newEntries.map { it.title }.toSet()
            val channelName = channelNameForDiff(serverIndex, streamId) ?: return@forEach

            // Shows that already aired drop out of a fresh guide as a matter of course — they weren't
            // pulled, so they're not compared (this was flooding the list with every past show).
            fun endMs(e: EpgEntity) = if (e.stopTimestamp < 100_000_000_000L) e.stopTimestamp * 1000L else e.stopTimestamp
            val alerts = mutableListOf<EpgDiffAlertEntity>()
            oldEntries.filter { endMs(it) > now }.forEach { old ->
                val sameSlot = newBySlot[old.startTimestamp to old.stopTimestamp]
                when {
                    sameSlot != null && sameSlot.title != old.title -> {
                        alerts.add(
                            EpgDiffAlertEntity(
                                serverIndex = serverIndex,
                                streamId = streamId,
                                channelName = channelName,
                                oldTitle = old.title,
                                newTitle = sameSlot.title,
                                timestamp = now
                            )
                        )
                    }
                    sameSlot == null && old.title !in newTitles -> {
                        alerts.add(
                            EpgDiffAlertEntity(
                                serverIndex = serverIndex,
                                streamId = streamId,
                                channelName = channelName,
                                oldTitle = old.title,
                                newTitle = null,
                                timestamp = now
                            )
                        )
                    }
                }
            }
            // Dozens of changes on one channel at once is the guide source changing (e.g. the provider
            // guide replaced by the backup guide), not the schedule — not worth an alert each.
            if (alerts.size <= MAX_DIFFS_PER_CHANNEL) alerts.forEach { db.epgDiffAlertDao().insert(it) }
        }
    }

    private suspend fun channelNameForDiff(serverIndex: Int, streamId: Int): String? {
        return if (serverIndex == -1) {
            db.channelDao().getChannelById(streamId)?.name
        } else {
            db.mergedChannelDao().getAllForServer(serverIndex).firstOrNull { it.streamId == streamId }?.name
        }
    }

    /**
     * Fetch EPG from the provider's XMLTV endpoint (xmltv.php) and any manual guide URLs.
     * Returns the number of programs written. A failed download, an unusable body, or a guide
     * that matches nothing leaves the stored guide in place and returns 0.
     * A database error while saving is rolled back, keeps the previous guide and returns 0,
     * as in v7.21, so EpgRefreshWorker still runs its per-channel fallback and show alerts.
     * Cancellation propagates.
     */
    // Fetches from the primary server's own built-in xmltv.php AND every manually-configured
    // EPG source (Settings > EPG "Add EPG Source" / the "Default US Guide" toggle) — these
    // used to be saved to prefs but never actually fetched from anywhere, since this method
    // only ever looked at the primary server's own guide. A provider with no EPG of its own
    // (relying entirely on a manual/default source) previously got zero program data despite
    // the source being "configured" in Settings.
    //
    // Asked for while the same guide is already downloading, it waits for that one ([SharedDownload]).
    // [again]: after a correction was saved, which a download already under way may not have read.
    suspend fun fetchXmltvEpg(again: Boolean = false): Int = withContext(Dispatchers.IO) {
        val slot = primaryEpgSources()
        val identity = primaryGuideIdentity()
        if (again) loadPrimaryGuide(slot, identity)
        else guideDownloads.of("-1\u0000$identity\u0000" + slot.joinToString("\u0000") { it.url }) { loadPrimaryGuide(slot, identity) }
    }

    private val guideDownloads = SharedDownload<String>()

    private suspend fun loadPrimaryGuide(slot: List<EpgSlotSource>, identity: String?): Int {
        val sources = slot.filterNot { it.backupOnly }.map { it.url }
        val channels = db.channelDao().getAllChannels().first().map {
            XmltvLocalChannel(it.streamId, it.name, it.epgChannelId)
        }
        val favoriteIds = db.channelDao().getFavoriteChannelIds()
        var beforeSnapshot = emptyMap<Int, List<EpgEntity>>()
        val repair = epgRepairContext(-1, slot)
        // The public US feed is only a stand-in when every configured source fails. It covers
        // some channels, so the commit replaces just those and leaves the rest of the guide.
        val wrote = xmltvEpgRefresh.loadPrimary(
            sources = sources,
            backupUrl = com.iptvapp.AppConstants.DEFAULT_US_EPG_URL,
            channels = channels,
            fetch = { url -> XmltvFetcher.fetch(url) },
            stillCurrent = { primaryGuideIdentity() == identity },
            onBeforeCommit = { beforeSnapshot = snapshotFavoriteEpg(-1, favoriteIds) },
            onCommitted = { recordFavoriteEpgDiffs(-1, beforeSnapshot) },
            rulesAfterTicket = { epgRules(-1, repair.salt) },
            onSource = repair.record
        )
        forgetUnusedEpgSources(-1, slot, repair.salt)
        return wrote
    }

    // ── EPG Health hooks ───────────────────────────────────────────────
    // A provider slot's guide sources stay here, as addresses; EPG Health only ever sees their
    // salted keys, kinds and labels (EpgSourceKeys), and asks for downloads through these.

    /** One guide source of a provider slot, in the order the refresh reads them. [backupOnly]: the public stand-in. */
    internal data class EpgSlotSource(val url: String, val kind: com.iptvapp.data.epg.EpgSourceKind, val rank: Int, val backupOnly: Boolean = false)

    /** A provider slot as EPG Health sees it: no address, no username, no password. */
    data class EpgHealthProvider(
        val serverIndex: Int,
        val name: String,
        val providerKey: String,
        val sources: List<EpgHealthSource>,
    )

    data class EpgHealthSource(val sourceKey: String, val kind: com.iptvapp.data.epg.EpgSourceKind, val label: String, val rank: Int)

    private class EpgRepairContext(
        val salt: String,
        val rules: EpgRefreshRules,
        val record: suspend (String, Pair<List<com.iptvapp.util.XmltvChannel>, List<com.iptvapp.util.XmltvProgram>>?) -> Unit,
    )

    /** The main provider's sources: its xmltv.php, the guides added in Settings, then the public stand-in. */
    private suspend fun primaryEpgSources(): List<EpgSlotSource> {
        val c = creds()
        val out = ArrayList<EpgSlotSource>()
        if (c.isLoggedIn && c.serverUrl.isNotEmpty()) {
            out += EpgSlotSource(XmltvFetcher.buildUrl(c.serverUrl, c.username, c.password), com.iptvapp.data.epg.EpgSourceKind.PROVIDER, out.size)
        }
        prefs.getEpgUrls().filter { it.isNotBlank() }.map(com.iptvapp.AppConstants::currentEpgUrl).forEach { url ->
            if (out.none { it.url == url }) {
                val kind = if (url == com.iptvapp.AppConstants.DEFAULT_US_EPG_URL) com.iptvapp.data.epg.EpgSourceKind.PUBLIC else com.iptvapp.data.epg.EpgSourceKind.CUSTOM
                out += EpgSlotSource(url, kind, out.size)
            }
        }
        if (out.none { it.url == com.iptvapp.AppConstants.DEFAULT_US_EPG_URL }) {
            out += EpgSlotSource(com.iptvapp.AppConstants.DEFAULT_US_EPG_URL, com.iptvapp.data.epg.EpgSourceKind.PUBLIC, out.size, backupOnly = true)
        }
        return out
    }

    private fun mergedEpgSources(server: ConfiguredServer): List<EpgSlotSource> {
        val own = server.epgUrl.takeIf { it.isNotBlank() }?.let(com.iptvapp.AppConstants::currentEpgUrl)
        val urls = listOfNotNull(own, XmltvFetcher.buildUrl(server.serverUrl, server.username, server.password), com.iptvapp.AppConstants.DEFAULT_US_EPG_URL).distinct()
        return urls.mapIndexed { i, url ->
            val kind = when {
                url == com.iptvapp.AppConstants.DEFAULT_US_EPG_URL -> com.iptvapp.data.epg.EpgSourceKind.PUBLIC
                url == own -> com.iptvapp.data.epg.EpgSourceKind.CUSTOM
                else -> com.iptvapp.data.epg.EpgSourceKind.PROVIDER
            }
            EpgSlotSource(url, kind, i)
        }
    }

    private suspend fun epgProviderKeyFor(serverIndex: Int, salt: String): String? {
        val server = allConfiguredServers().firstOrNull { it.serverIndex == serverIndex } ?: return null
        if (server.serverUrl.isBlank()) return null
        return com.iptvapp.data.epg.EpgSourceKeys.providerKey(server.serverUrl, server.username, salt)
    }

    /**
     * The slot's saved corrections (only those saved for the provider it holds now) and a
     * recorder for each download: catalog and result per source. Recording never fails a refresh.
     */
    private suspend fun epgRepairContext(serverIndex: Int, slot: List<EpgSlotSource>): EpgRepairContext {
        val salt = prefs.seekPreviewSalt()
        val keyOf = { url: String -> com.iptvapp.data.epg.EpgSourceKeys.sourceKey(url, salt) }
        val rules = epgRules(serverIndex, salt)
        val nick = allConfiguredServers().firstOrNull { it.serverIndex == serverIndex }?.nickname
        val record: suspend (String, Pair<List<com.iptvapp.util.XmltvChannel>, List<com.iptvapp.util.XmltvProgram>>?) -> Unit = { url, parsed ->
            val src = slot.firstOrNull { it.url == url }
            if (src != null) {
                try {
                    recordEpgSource(serverIndex, src, keyOf(url), com.iptvapp.data.epg.EpgSourceKeys.label(src.kind, url, nick), parsed)
                } catch (e: Exception) {
                    if (e is kotlin.coroutines.cancellation.CancellationException) throw e
                    android.util.Log.w("EpgHealth", "serverIndex=$serverIndex: source record not saved (${e.javaClass.simpleName})")
                }
            }
        }
        return EpgRepairContext(salt, rules, record)
    }

    /** The slot's saved corrections, as the refresh applies them: only those saved for the provider it holds now. */
    private suspend fun epgRules(serverIndex: Int, salt: String): EpgRefreshRules {
        val providerKey = epgProviderKeyFor(serverIndex, salt)
        val overrides = try {
            db.epgRepairDao().getOverridesForServer(serverIndex).filter { it.providerKey == providerKey }
        } catch (e: Exception) {
            if (e is kotlin.coroutines.cancellation.CancellationException) throw e
            emptyList()
        }
        return EpgRefreshRules(
            overrides.map {
                EpgRefreshRules.Rule(
                    streamId = it.streamId,
                    mapped = it.mode == com.iptvapp.data.epg.EpgOverrideMode.MAP.name,
                    sourceKey = it.sourceKey,
                    xmltvId = it.xmltvId,
                    offsetMinutes = it.offsetMinutes,
                )
            },
            { url -> com.iptvapp.data.epg.EpgSourceKeys.sourceKey(url, salt) }
        )
    }

    /** A source's result, and its channel list when it had listings. A failed or empty download keeps the last list. */
    private suspend fun recordEpgSource(
        serverIndex: Int,
        src: EpgSlotSource,
        key: String,
        label: String,
        parsed: Pair<List<com.iptvapp.util.XmltvChannel>, List<com.iptvapp.util.XmltvProgram>>?,
    ) {
        val dao = db.epgRepairDao()
        val now = System.currentTimeMillis()
        val previous = dao.getSource(serverIndex, key)
        val usable = parsed?.second?.any { XmltvEpgRefresh.usable(it) } == true
        // XmltvFetcher reports a failed download, an HTTP error and unreadable XML as an empty guide:
        // nothing at all (no channels, no listings) is a failure, not a guide that lists nothing.
        val failed = parsed == null || (parsed.first.isEmpty() && parsed.second.isEmpty())
        if (parsed != null && usable) {
            val (rows, stats) = com.iptvapp.data.epg.EpgCatalog.build(serverIndex, key, parsed.first, parsed.second, now / 1000)
            dao.replaceGuideChannels(serverIndex, key, rows)
            dao.upsertSource(
                com.iptvapp.data.local.entities.EpgGuideSourceEntity(
                    serverIndex, key, src.kind.name, label, src.rank, now, now,
                    com.iptvapp.data.epg.EpgSourceResult.OK.name,
                    stats.channelCount, stats.programCount, stats.invalidProgramCount, stats.zonelessProgramCount, stats.horizonEnd
                )
            )
        } else {
            val result = if (failed) com.iptvapp.data.epg.EpgSourceResult.FAILED else com.iptvapp.data.epg.EpgSourceResult.EMPTY
            val base = previous ?: com.iptvapp.data.local.entities.EpgGuideSourceEntity(
                serverIndex, key, src.kind.name, label, src.rank, now, 0, result.name, 0, 0, 0, 0, 0
            )
            dao.upsertSource(base.copy(kind = src.kind.name, label = label, rank = src.rank, lastAttemptAt = now, lastResult = result.name))
        }
    }

    /** Records and lists of sources the slot no longer uses (a removed custom guide) go. */
    private suspend fun forgetUnusedEpgSources(serverIndex: Int, slot: List<EpgSlotSource>, salt: String) {
        try {
            val keep = slot.map { com.iptvapp.data.epg.EpgSourceKeys.sourceKey(it.url, salt) }
            db.epgRepairDao().deleteSourcesExcept(serverIndex, keep)
            db.epgRepairDao().deleteGuideChannelsExcept(serverIndex, keep)
        } catch (e: Exception) {
            if (e is kotlin.coroutines.cancellation.CancellationException) throw e
        }
    }

    /** Every configured Xtream provider, as EPG Health may know it. */
    suspend fun epgHealthProviders(): List<EpgHealthProvider> = withContext(Dispatchers.IO) {
        val salt = prefs.seekPreviewSalt()
        allConfiguredServers().filter { it.serverUrl.isNotBlank() && it.type == "xtream" }.map { s ->
            val slot = if (s.serverIndex == -1) primaryEpgSources() else mergedEpgSources(s)
            EpgHealthProvider(
                serverIndex = s.serverIndex,
                name = s.nickname,
                providerKey = com.iptvapp.data.epg.EpgSourceKeys.providerKey(s.serverUrl, s.username, salt),
                sources = slot.map {
                    EpgHealthSource(
                        com.iptvapp.data.epg.EpgSourceKeys.sourceKey(it.url, salt), it.kind,
                        com.iptvapp.data.epg.EpgSourceKeys.label(it.kind, it.url, s.nickname), it.rank
                    )
                }
            )
        }
    }

    /** One provider's channels, for EPG Health. */
    suspend fun epgHealthChannels(serverIndex: Int): List<com.iptvapp.data.epg.EpgLocalChannel> = withContext(Dispatchers.IO) {
        if (serverIndex == -1) {
            db.channelDao().getAllChannels().first().map { com.iptvapp.data.epg.EpgLocalChannel(-1, it.streamId, it.name, it.epgChannelId) }
        } else {
            db.mergedChannelDao().getAllForServer(serverIndex).map { com.iptvapp.data.epg.EpgLocalChannel(serverIndex, it.streamId, it.name, it.epgChannelId) }
        }
    }

    /**
     * Listings for one slot's corrected channels: only the sources those corrections use are
     * downloaded, and only those channels are written. Returns the channels whose listings were written.
     */
    suspend fun loadEpgCorrections(serverIndex: Int, streamIds: Set<Int>): Set<Int> = withContext(Dispatchers.IO) {
        val server = allConfiguredServers().firstOrNull { it.serverIndex == serverIndex } ?: return@withContext emptySet()
        val written = HashSet<Int>()
        val slot = if (serverIndex == -1) primaryEpgSources() else mergedEpgSources(server)
        val repair = epgRepairContext(serverIndex, slot)
        val identity = "${server.serverUrl}\u0000${server.username}"
        xmltvEpgRefresh.loadCorrections(
            serverIndex = serverIndex,
            ticket = null,
            rules = repair.rules.forChannels(streamIds),
            alreadyRead = emptySet(),
            sources = slot.map { it.url },
            fetch = { url -> XmltvFetcher.fetch(url) },
            stillCurrent = {
                val now = allConfiguredServers().firstOrNull { it.serverIndex == serverIndex }
                now != null && "${now.serverUrl}\u0000${now.username}" == identity
            },
            onSource = repair.record,
            onWritten = { written += it }
        )
        written
    }

    /**
     * A slot's corrections changed: a refresh already downloading for it read the old ones, so it
     * must not commit (the guide it would replace stays; the next refresh uses the new rules).
     */
    fun invalidateEpgRefresh(serverIndex: Int) {
        xmltvGuideWriter.begin(serverIndex)
    }

    /**
     * Whether this channel's schedule is the corrected XMLTV one alone: the user chose its guide
     * channel or moved its times (for the provider the slot holds now), and it has XMLTV listings.
     * Then the provider's own short guide, its old mapping at its own times, is neither written
     * next to them nor read for Now/Next. A channel with no XMLTV listings keeps its short guide.
     */
    suspend fun hasEpgGuideCorrection(serverIndex: Int, streamId: Int): Boolean = try {
        val dao = db.epgRepairDao()
        val o = dao.getOverride(serverIndex, streamId)
        o != null && (o.mode == com.iptvapp.data.epg.EpgOverrideMode.MAP.name || o.offsetMinutes != 0) &&
            o.providerKey == epgProviderKeyFor(serverIndex, prefs.seekPreviewSalt()) &&
            // Upcoming XMLTV listings, not just old ones: once those run out the short guide is the fallback again.
            dao.xmltvLastStopFor(serverIndex, streamId) > System.currentTimeMillis() / 1000 &&
            // And, for a chosen guide channel, listings that are really its: a failed download keeps the old mapping's.
            (o.mode != com.iptvapp.data.epg.EpgOverrideMode.MAP.name ||
                dao.xmltvRowIdFor(serverIndex, streamId)?.let { XmltvEpgRefresh.guideChannelsOfRow(it, streamId) }.orEmpty()
                    .any { it.equals(o.xmltvId, ignoreCase = true) })
    } catch (e: Exception) {
        if (e is kotlin.coroutines.cancellation.CancellationException) throw e
        false
    }

    /**
     * A change to a slot's corrections that also moves stored rows (an offset): [block] runs in one
     * transaction while no guide swap for the slot can, and every refresh that started before it
     * finished is invalidated (it read the corrections as they were). Don't call [shiftEpgListings]
     * inside it: the lock is not re-entrant; use the DAO.
     */
    suspend fun <T> changeEpgCorrections(serverIndex: Int, block: suspend () -> T): T = withContext(Dispatchers.IO) {
        invalidateEpgRefresh(serverIndex)
        xmltvGuideWriter.locked(serverIndex) {
            val result = db.withTransaction { block() }
            invalidateEpgRefresh(serverIndex)
            result
        }
    }

    /** A saved offset changed by [deltaMinutes]: this channel's XMLTV listings move now, not at the next refresh. */
    suspend fun shiftEpgListings(serverIndex: Int, streamId: Int, deltaMinutes: Int): Int = withContext(Dispatchers.IO) {
        if (deltaMinutes == 0) return@withContext 0
        invalidateEpgRefresh(serverIndex)
        xmltvGuideWriter.locked(serverIndex) {
            db.epgRepairDao().shiftXmltvRows(serverIndex, streamId, deltaMinutes * 60L)
        }
    }

    /** The normal guide refresh of one slot, for "Restore automatic matching". */
    suspend fun refreshEpgSlot(serverIndex: Int): Int =
        if (serverIndex == -1) fetchXmltvEpg(again = true) else fetchXmltvEpgForMergedServer(serverIndex, again = true)


    fun getEpgForStream(streamId: Int): Flow<List<EpgEntity>> =
        db.epgDao().getEpgForStream(streamId)

    /** Watched up to here just now. A player keeps its own WatchBase from the start instead. */
    private suspend fun viewedNow(target: com.iptvapp.data.watch.WatchTarget, watchedMs: Long, durationMs: Long) {
        watch.saveViewing(watch.begin(target), watchedMs, durationMs, watch.owner.now())
    }

    suspend fun saveVodProgress(streamId: Int, watchedMs: Long, durationMs: Long) =
        viewedNow(com.iptvapp.data.watch.WatchTarget.Movie(-1, streamId), watchedMs, durationMs)

    /** Clear Progress: back to not started, here and (after the next sync) on linked devices. */
    suspend fun clearVodProgress(serverIndex: Int, streamId: Int) =
        watch.clear(com.iptvapp.data.watch.WatchTarget.Movie(serverIndex, streamId))

    suspend fun getVodProgress(streamId: Int): Pair<Long, Long> {
        val watched = db.vodDao().getWatchedMs(streamId) ?: 0L
        val duration = db.vodDao().getDurationMs(streamId) ?: 0L
        return Pair(watched, duration)
    }

    suspend fun saveSeriesProgress(seriesId: Int, watchedMs: Long, durationMs: Long) {
        db.seriesDao().updateWatchProgress(seriesId, watchedMs, durationMs)
    }

    suspend fun getSeriesProgress(seriesId: Int): Pair<Long, Long> {
        val watched = db.seriesDao().getWatchedMs(seriesId) ?: 0L
        val duration = db.seriesDao().getDurationMs(seriesId) ?: 0L
        return Pair(watched, duration)
    }

    suspend fun saveEpisodeProgress(seriesId: Int, season: Int, episode: Int, watchedMs: Long, durationMs: Long) =
        viewedNow(com.iptvapp.data.watch.WatchTarget.Episode(seriesId, season, episode), watchedMs, durationMs)

    suspend fun getEpisodeProgress(seriesId: Int, season: Int, episode: Int): Pair<Long, Long> {
        val watched = db.episodeWatchedDao().getWatchedMs(seriesId, season, episode) ?: 0L
        val duration = db.episodeWatchedDao().getDurationMs(seriesId, season, episode) ?: 0L
        return Pair(watched, duration)
    }

    fun getSeriesIdsWithProgress(): Flow<List<Int>> = db.episodeWatchedDao().getSeriesIdsWithProgress()

    suspend fun getSeriesById(seriesId: Int): SeriesEntity? = db.seriesDao().getSeriesById(seriesId)

    suspend fun getEpisodeWatchedForSeries(seriesId: Int): List<com.iptvapp.data.local.entities.EpisodeWatchedEntity> =
        db.episodeWatchedDao().getForSeries(seriesId)

    // A plain single-query IN(...) here blew past SQLite's ~999-bound-parameter limit and
    // crashed the whole app (SQLiteException: too many SQL variables) for an account with a
    // large enough favorites/category selection feeding the Guide tab — confirmed via a real
    // crash log. Chunking was already applied ad-hoc at one call site (loadEpgForChannels) but
    // missed here, the Guide's own query and by far the most likely to hit a large id list.
    // Every real call site only ever collects this once (.first()), never observes it live, so
    // combining chunk results into one list-emitting Flow changes nothing for callers.
    fun getEpgForStreams(streamIds: List<Int>): Flow<List<EpgEntity>> =
        if (streamIds.size <= 900) {
            db.epgDao().getEpgForStreams(streamIds)
        } else {
            kotlinx.coroutines.flow.flow {
                emit(streamIds.chunked(900).flatMap { chunk -> db.epgDao().getEpgForStreams(chunk).first() })
            }
        }

    /** The stored guide of [pairs] (provider, channel) from [fromMs] to [toMs]: what is on then or starts
     * in between. The whole guide runs for days with a description each, which a slow device took
     * seconds to read for a line saying what is on now. */
    suspend fun guideBetween(pairs: List<Pair<Int, Int>>, fromMs: Long, toMs: Long): List<EpgEntity> =
        pairs.groupBy({ it.first }, { it.second }).flatMap { (serverIndex, ids) ->
            ids.distinct().chunked(500).flatMap { db.epgDao().getProgramsBetween(it, serverIndex, fromMs, toMs) }
        }

    /** Which of [pairs] have any guide stored, past or future. */
    suspend fun withStoredGuide(pairs: List<Pair<Int, Int>>): Set<Pair<Int, Int>> =
        pairs.groupBy({ it.first }, { it.second }).flatMap { (serverIndex, ids) ->
            ids.distinct().chunked(500).flatMap { db.epgDao().getStreamIdsWithEpgAmong(it, serverIndex) }.map { serverIndex to it }
        }.toSet()

    /** EPG across multiple servers at once, keyed by exact (serverIndex, streamId) pairs so two
     * different servers reusing the same numeric streamId never collide — used by the Guide
     * tab once merged/secondary-provider favorites are included alongside the primary provider.
     * Same SQLite bound-parameter chunking as getEpgForStreams above — a large enough combined
     * merged-favorites count across providers could hit the same crash. */
    fun getEpgForServerStreams(pairs: List<Pair<Int, Int>>): Flow<List<EpgEntity>> {
        if (pairs.isEmpty()) return kotlinx.coroutines.flow.flowOf(emptyList())
        // Per server, then streamId IN (...). A single "(serverIndex || ':' || streamId) IN"
        // expression cannot use an index. Callers only collect this once.
        return kotlinx.coroutines.flow.flow {
            val all = mutableListOf<EpgEntity>()
            pairs.groupBy({ it.first }, { it.second }).forEach { (serverIndex, ids) ->
                ids.distinct().chunked(900).forEach { chunk ->
                    all += db.epgDao().getEpgForStreams(chunk, serverIndex).first()
                }
            }
            emit(all)
        }
    }
    suspend fun getStreamIdsWithEpg(serverIndex: Int) = db.epgDao().getStreamIdsWithEpg(serverIndex)

    fun getInProgressVod(): Flow<List<VodEntity>> = db.vodDao().getInProgressVod()
    fun getInProgressSeries(): Flow<List<com.iptvapp.data.local.dao.InProgressSeriesRow>> = db.seriesDao().getInProgressSeries()
    suspend fun dismissVodFromContinueWatching(streamId: Int) = watch.removeFromRow(com.iptvapp.data.watch.WatchTarget.Movie(-1, streamId))
    suspend fun dismissSeriesFromContinueWatching(seriesId: Int) = watch.removeFromRow(com.iptvapp.data.watch.WatchTarget.Series(seriesId))

    fun getWatchHistoryVod(): Flow<List<VodEntity>> = db.vodDao().getWatchHistoryVod()
    fun getWatchHistoryEpisodes(): Flow<List<com.iptvapp.data.local.dao.WatchedEpisodeRow>> = db.episodeWatchedDao().getWatchHistoryEpisodes()

    suspend fun fetchSeriesInfo(seriesId: Int): Resource<SeriesInfo> {
        val b = urlBuilder(); val c = creds()
        return safeApiCall {
            val response = api.getSeriesInfo(b.apiUrl(), c.username, c.password, seriesId = seriesId)
            if (!response.isSuccessful) throw Exception("Server returned ${response.code()}")
            (response.body() ?: throw Exception("Empty response")).also { runCatching { prefs.cacheLauncherEpisodes(c, seriesId, it) } }
        }
    }

    suspend fun getSeriesEpisodeUrl(episodeId: String, containerExtension: String): String =
        urlBuilder().seriesStreamUrl(episodeId, containerExtension)

    suspend fun fetchVodInfo(vodId: Int): Resource<VodInfo> {
        val b = urlBuilder(); val c = creds()
        return safeApiCall {
            val response = api.getVodInfo(b.apiUrl(), c.username, c.password, vodId = vodId)
            if (!response.isSuccessful) throw Exception("Server returned ${response.code()}")
            response.body() ?: throw Exception("Empty response")
        }
    }

    suspend fun getTimeshiftUrl(streamId: Int, startTimestampSec: Long, durationMinutes: Int): String {
        val c = creds()
        return urlBuilder().timeshiftUrl(streamId, startTimestampSec, durationMinutes, serverTimeZone(c.serverUrl, c.username, c.password))
    }

    /**
     * A replay on any provider: [serverIndex] -1 is the main one, otherwise an extra provider,
     * built with that provider's own login and time zone. Fails for an M3U source (no archive).
     */
    suspend fun getTimeshiftUrlFor(serverIndex: Int, streamId: Int, startTimestampSec: Long, durationMinutes: Int): String {
        if (serverIndex == -1) return getTimeshiftUrl(streamId, startTimestampSec, durationMinutes)
        val server = allConfiguredServers().firstOrNull { it.serverIndex == serverIndex }
            ?: throw Exception("Server no longer configured")
        if (server.type == "m3u") throw Exception("This playlist has no replays")
        val zone = serverTimeZone(server.serverUrl, server.username, server.password)
        return XtreamUrlBuilder(server.serverUrl, server.username, server.password)
            .timeshiftUrl(streamId, startTimestampSec, durationMinutes, zone)
    }

    // Each panel's time zone (server_info.timezone), by server URL and username, for the session.
    // (zone, valid until): a reported zone is kept for the session, the UTC fallback for 10
    // minutes, so a panel that doesn't answer isn't asked again on every replay or seek.
    private val serverTimeZoneCache = java.util.concurrent.ConcurrentHashMap<String, Pair<java.util.TimeZone, Long>>()

    /** Time zone a panel reads timeshift start times in. Asked once per panel and cached; UTC
     * (the old behavior) if the panel doesn't say or can't be reached. */
    private suspend fun serverTimeZone(serverUrl: String, username: String, password: String): java.util.TimeZone = withContext(Dispatchers.IO) {
        val cacheKey = "$serverUrl|$username"
        serverTimeZoneCache[cacheKey]?.takeIf { System.currentTimeMillis() < it.second }
            ?.let { return@withContext it.first }
        // Bounded: this sits in front of opening a replay, and the shared client's timeouts are long.
        val id = try {
            kotlinx.coroutines.withTimeoutOrNull(5_000L) { api.authenticate(XtreamUrlBuilder(serverUrl, username, password).apiUrl(), username, password) }
                ?.body()?.serverInfo?.timezone?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) { null }
        val utc = java.util.TimeZone.getTimeZone("UTC")
        if (id == null) {
            serverTimeZoneCache[cacheKey] = utc to System.currentTimeMillis() + 10 * 60_000L
            return@withContext utc
        }
        // getTimeZone falls back to GMT for an ID it doesn't know; GMT is UTC, the old behavior.
        java.util.TimeZone.getTimeZone(id).also { serverTimeZoneCache[cacheKey] = it to Long.MAX_VALUE }
    }

    suspend fun saveFavOrder(orderedIds: List<Int>) {
        orderedIds.forEachIndexed { index, streamId ->
            db.channelDao().updateFavOrder(streamId, index)
        }
    }

    /** Combined-Favorites drag-reorder commit — orderedIds are CombinedFavorite.id strings
     * ("primary:$streamId" or "$serverIndex:$streamId"), dispatched to whichever table each one
     * actually belongs to so a primary and a merged channel can share one flat favOrder sequence
     * (see MergedChannelEntity.favOrder kdoc) instead of two separately-ordered blocks. */
    suspend fun saveCombinedFavOrder(orderedIds: List<String>) {
        // Group favorites stay at the end of the list. They are not source rows, and a "group:"
        // id must not be parsed as a provider index.
        orderedIds.filterNot { it.startsWith("group:") }.forEachIndexed { index, id ->
            if (id.startsWith("primary:")) {
                val streamId = id.substringAfter("primary:").toIntOrNull() ?: return@forEachIndexed
                db.channelDao().updateFavOrder(streamId, index)
            } else {
                val (serverIndex, streamId) = id.split(":", limit = 2).let { it[0].toInt() to it[1].toInt() }
                db.mergedChannelDao().updateFavOrder(serverIndex, streamId, index)
            }
        }
    }

    // ── Favorite folders ──────────────────────────────────────────────────────
    fun getFavoriteFolders(): Flow<List<FavoriteFolderEntity>> = db.favoriteFolderDao().getAll()

    suspend fun createFavoriteFolder(name: String): Int {
        val existing = db.favoriteFolderDao().getAll().first()
        return db.favoriteFolderDao().insert(
            FavoriteFolderEntity(name = name, sortOrder = existing.size)
        ).toInt()
    }

    suspend fun renameFavoriteFolder(id: Int, name: String) = db.favoriteFolderDao().rename(id, name)

    suspend fun deleteFavoriteFolder(id: Int) {
        db.channelDao().clearFolderFromChannels(id)
        db.mergedChannelDao().clearFolderFromChannels(id)
        db.favoriteFolderDao().delete(id)
    }

    suspend fun setChannelFavoriteFolder(streamId: Int, folderId: Int?) =
        db.channelDao().setFavoriteFolder(streamId, folderId)

    fun getFavoritesInFolder(folderId: Int): Flow<List<ChannelEntity>> = db.channelDao().getFavoritesInFolder(folderId)

    fun getUnfiledFavorites(): Flow<List<ChannelEntity>> = db.channelDao().getUnfiledFavorites()

    fun getFavoriteCountsByFolder(): Flow<List<com.iptvapp.data.local.dao.FavoriteFolderCount>> =
        db.channelDao().getFavoriteCountsByFolder()

    // Health pings reuse the shared client's connection pool, DNS and dispatcher, with short
    // timeouts of their own. Built once, on first use, not per call.
    private val healthCheckClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .connectTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(4, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    // GET + Range (not HEAD) with the same User-Agent PlayerActivity's ExoPlayer actually sends
    // (see its OkHttpDataSource.Factory.setUserAgent) — a real, common false-red cause: some
    // Xtream panels reject HEAD requests on live-stream endpoints outright, or 403 requests from
    // an unrecognized User-Agent (OkHttp's bare default UA), while happily serving the exact same
    // GET request a real player makes. Range asks for just the first byte so this doesn't
    // download an actual live segment, just confirms the server will start responding at all.
    suspend fun checkStreamHealth(url: String): Boolean = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        try {
            val request = okhttp3.Request.Builder()
                .url(url)
                .header("User-Agent", "MKTV/${com.iptvapp.BuildConfig.VERSION_NAME} (Linux;Android) ExoPlayerLib/1.4.1")
                .header("Range", "bytes=0-0")
                .get()
                .build()
            val code = healthCheckClient.newCall(request).execute().use { it.code }
            code in 200..499
        } catch (e: kotlinx.coroutines.CancellationException) {
            // A channel switch cancelled this check: pass it on, don't report a dead stream.
            throw e
        } catch (e: Exception) {
            false
        }
    }

    /** Provider Health Weather Map — hour-of-day bucketed failure tracking, fed from
     * PlayerActivity's player-error/buffer-watchdog callsite (see
     * ProviderHourlyStatsEntity kdoc). Uses the device's current local hour, since the point is
     * "which hours of MY day has this provider been flaky", not a UTC-normalized global view. */
    suspend fun recordProviderHourlyOutcome(serverIndex: Int, success: Boolean) {
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        db.providerHourlyStatsDao().recordOutcome(serverIndex, hour, if (success) 0 else 1)
    }

    /** A more reliable copy of primary channel [streamId] — the same channel by normalized name
     * (another quality or feed of it), not hidden, with at least 80% of its last 3+ plays
     * succeeding — but only when [streamId] itself keeps failing (FeedScore.keepsFailing). Null
     * when this copy is fine, has too little history to judge, or nothing better exists. After a
     * few hours it is given another chance: it used to be swapped for good, because a copy that is
     * never played never gets a better record. */
    suspend fun findMoreReliableCopy(streamId: Int): com.iptvapp.data.local.entities.ChannelEntity? = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val own = feedRows(listOf(-1 to streamId))[-1 to streamId]
        if (!com.iptvapp.util.FeedScore.keepsFailing(own, now)) return@withContext null
        val channel = db.channelDao().getChannelById(streamId) ?: return@withContext null
        val key = com.iptvapp.util.ChannelNameMatcher.normalize(channel.name)
        if (key.isEmpty()) return@withContext null
        val copies = db.channelDao().getAllChannels().first().filter {
            it.streamId != streamId && !it.isHidden && com.iptvapp.util.ChannelNameMatcher.normalize(it.name) == key
        }
        if (copies.isEmpty()) return@withContext null
        val rows = feedRows(copies.map { -1 to it.streamId })
        copies.filter { com.iptvapp.util.FeedScore.startsWell(rows[-1 to it.streamId], now) }.maxByOrNull { com.iptvapp.util.FeedScore.score(rows[-1 to it.streamId], now) }
    }

    /** e.g. "7/10 succeeded recently" — null if there's no history yet for this channel. */
    suspend fun getReliabilityLabel(streamId: Int): String? {
        val outcomes = feedRows(listOf(-1 to streamId))[-1 to streamId]
            ?.let { com.iptvapp.util.FeedScore.faded(it, System.currentTimeMillis()).outcomes }.orEmpty()
        return if (outcomes.isEmpty()) null else "${outcomes.count { it == '1' }}/${outcomes.length} succeeded recently"
    }

    /**
     * The dots on favorites, by (serverIndex, streamId): what happened when this profile watched
     * them (FeedScore.light). Nothing is asked of any provider: a check of every favorite at once
     * used up the few streams an account may open, and then good channels failed it.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun observeFeedLights(): Flow<Map<Pair<Int, Int>, Boolean>> =
        prefs.activeProfileId.distinctUntilChanged().flatMapLatest { db.feedStatsDao().observeProfile(it) }.map { rows ->
            val now = System.currentTimeMillis()
            val out = HashMap<Pair<Int, Int>, Boolean>()
            rows.forEach { r -> com.iptvapp.util.FeedScore.light(r, now)?.let { out[r.serverIndex to r.streamId] = it } }
            out
        }.distinctUntilChanged()

    fun observeActiveRecording(serverIndex: Int, streamId: Int) = db.recordingDao().observeActive(serverIndex, streamId)

    suspend fun getAnyActiveRecording() = db.recordingDao().getAnyActive()

    suspend fun getOverlappingRecordings(startMs: Long, durationMs: Long) =
        db.recordingDao().getOverlapping(startMs, startMs + durationMs)

    /** streamId -> success percent, for main-provider channels this profile has played lately: the
     * "Most Reliable" sort. Losing it for one session is better than taking the app down. */
    suspend fun getAllReliabilityPercents(): Map<Int, Int> = try {
        val now = System.currentTimeMillis()
        db.feedStatsDao().getAllForServer(prefs.activeProfileId.first(), -1)
            .map { it.streamId to com.iptvapp.util.FeedScore.faded(it, now).outcomes }
            .filter { it.second.isNotEmpty() }
            .associate { (id, outcomes) -> id to outcomes.count { it == '1' } * 100 / outcomes.length }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        emptyMap()
    }

    suspend fun importM3uFromUrl(url: String): Resource<Int> = safeApiCall {
        // safeApiCall only catches exceptions, it doesn't switch dispatchers (see its own
        // definition in util/Resource.kt) — this blocking OkHttp call was running on whatever
        // dispatcher the caller's coroutine used, which for both call sites (LoginActivity,
        // SettingsActivity) is Main. A synchronous network call on the main thread throws
        // NetworkOnMainThreadException, so "Enter M3U URL" could never have actually worked.
        withContext(Dispatchers.IO) {
            val request = Request.Builder().url(url).build()
            val content = okHttpClient.newCall(request).execute().use { it.body?.string() }
                ?: throw Exception("Empty response from M3U URL")
            importM3uText(content)
        }
    }

    suspend fun importM3uFromText(content: String): Resource<Int> = safeApiCall {
        importM3uText(content)
    }

    // Dispatchers.Default (v7.21): parsing a whole playlist (tens of thousands of entries) and building
    // its rows ran on the caller's thread — Main from Login and Settings.
    private suspend fun importM3uText(content: String): Int = withContext(Dispatchers.Default) {
        val channels = M3uParser.parse(content)
        if (channels.isEmpty()) throw Exception("No channels found in playlist")

        val groups = channels.map { it.groupTitle }.distinct()
        db.categoryDao().deleteM3uCategories()
        db.channelDao().deleteM3uChannels()
        db.categoryDao().upsertCategories(groups.mapIndexed { idx, name ->
            CategoryEntity(
                categoryId = "m3u_${name.hashCode().toLong() and 0xFFFFFFFFL}",
                categoryName = name,
                parentId = 0,
                type = "live"
            )
        })

        db.channelDao().upsertChannels(channels.mapIndexed { idx, ch ->
            val rawId = ch.streamUrl.hashCode().toLong() and 0x7FFFFFFFL
            val streamId = (rawId + 10_000_000L).toInt()
            ChannelEntity(
                streamId = streamId,
                name = ch.name,
                streamIcon = ch.logoUrl,
                categoryId = "m3u_${ch.groupTitle.hashCode().toLong() and 0xFFFFFFFFL}",
                epgChannelId = ch.tvgId,
                tvArchive = 0,
                num = idx,
                streamUrl = ch.streamUrl
            )
        })
        channels.size
    }

    /** Fetches [url] and imports it via [importM3uAsSecondarySource] — same split as
     * importM3uFromUrl/importM3uFromText above (network fetch stays in the repository, not the
     * caller), just for the add-as-secondary-source path. */
    suspend fun importM3uAsSecondarySourceFromUrl(nickname: String, url: String): Resource<Int> = safeApiCall {
        // See importM3uFromUrl's comment above — safeApiCall doesn't switch dispatchers on its
        // own, so this blocking OkHttp call needs its own withContext(Dispatchers.IO) too.
        withContext(Dispatchers.IO) {
            val request = Request.Builder().url(url).build()
            val content = okHttpClient.newCall(request).execute().use { it.body?.string() }
                ?: throw Exception("Empty response from M3U URL")
            importM3uAsSecondarySourceInternal(nickname, url, content)
        }
    }

    /**
     * Imports an M3U playlist as a NEW, independently toggleable secondary source — sits
     * alongside the primary provider and any other extra providers (Settings > Providers >
     * Add Source > M3U Playlist), unlike importM3uFromUrl/importM3uFromText above, which REPLACE
     * the primary provider entirely as an alternative login method. This instead reuses the exact
     * same merged-provider machinery an Xtream secondary provider already gets — favorites,
     * folders, genre pins, search, the enabled/disabled toggle, drag-reorder — by writing into
     * MergedChannelEntity under a freshly-allocated serverIndex, with type="m3u" on its
     * extraServers entry and each row's own streamUrl set directly (see ConfiguredServer.type /
     * MergedChannelEntity.streamUrl kdocs for why a direct URL is needed here at all).
     *
     * [sourceUrl] is stored so a future re-fetch could re-parse it later; pass null when
     * importing from pasted text, which has nothing to re-fetch from (re-importing then means
     * removing this source and adding it again with fresh text — see SettingsActivity, which
     * hides the per-provider "Refresh Channels" button for every m3u-type row regardless, since
     * refreshMergedChannels() intentionally never touches them — this function is the only way
     * their channels get (re)written).
     */
    suspend fun importM3uAsSecondarySource(nickname: String, sourceUrl: String?, content: String): Resource<Int> = safeApiCall {
        importM3uAsSecondarySourceInternal(nickname, sourceUrl, content)
    }

    // Dispatchers.Default (v7.21) — same reason as importM3uText.
    private suspend fun importM3uAsSecondarySourceInternal(nickname: String, sourceUrl: String?, content: String): Int = withContext(Dispatchers.Default) {
        val channels = M3uParser.parse(content)
        if (channels.isEmpty()) throw Exception("No channels found in playlist")

        // Indices are compact (0..N-1) and shift on removal (see SettingsActivity's "Remove"
        // button) — existing.size is always the next free one, same convention Add Provider uses.
        val existing = prefs.getExtraServersWithNick()
        val serverIndex = existing.size

        val rows = channels.mapIndexed { idx, ch ->
            val rawId = ch.streamUrl.hashCode().toLong() and 0x7FFFFFFFL
            val streamId = (rawId + 10_000_000L).toInt()
            MergedChannelEntity(
                serverIndex = serverIndex,
                streamId = streamId,
                name = ch.name,
                streamIcon = ch.logoUrl,
                num = idx,
                serverNickname = nickname,
                epgChannelId = ch.tvgId,
                // Denormalized directly onto the row (no separate merged-categories table — see
                // MergedChannelEntity's own kdoc), unlike the primary-replace path above which
                // needs a real CategoryEntity upsert.
                categoryId = "m3u_${ch.groupTitle.hashCode().toLong() and 0xFFFFFFFFL}",
                categoryName = ch.groupTitle,
                streamUrl = ch.streamUrl
            )
        }
        db.mergedChannelDao().clearForServer(serverIndex)
        rows.chunked(2000).forEach { chunk -> db.mergedChannelDao().upsertAll(chunk) }

        prefs.saveExtraServersWithNick(existing + listOf(listOf("", "", "", nickname, "", "true", "m3u", sourceUrl ?: "")))
        channels.size
    }

    private fun decodeBase64(encoded: String): String = try {
        String(Base64.decode(encoded, Base64.DEFAULT))
    } catch (e: Exception) {
        encoded
    }

    private data class ConfiguredServer(
        val serverIndex: Int,
        val serverUrl: String,
        val username: String,
        val password: String,
        val nickname: String,
        // Per-provider custom guide URL (Settings > Providers > Edit > EPG URL) — was never
        // carried through here at all, so fetchXmltvEpgForMergedServer always built its XMLTV
        // request from the server's base URL + "/xmltv.php" regardless of this field, silently
        // ignoring it. Blank means "use the server's own default xmltv.php path," same fallback
        // XmltvFetcher.buildUrl already assumed.
        val epgUrl: String = "",
        // "xtream" (every provider before this field existed, and every Xtream Codes provider
        // since) or "m3u". An m3u-type server has no credentials to build a playback URL from —
        // serverUrl/username/password are meaningless placeholders for it (see
        // importM3uAsSecondarySource) — its channels carry their own URL directly on
        // MergedChannelEntity.streamUrl instead. Every function that builds a merged-channel
        // playback URL or periodically re-fetches a provider's catalog branches on this. The
        // primary provider (serverIndex -1) is always "xtream" — M3U-as-your-primary-login is a
        // separate, older, unrelated feature (LoginActivity's importM3uFromUrl/Text) that
        // replaces ChannelEntity wholesale rather than adding a coexisting toggleable source.
        val type: String = "xtream"
    )

    // serverIndex -1 = primary, 0..N-1 = extraServers[i] — same convention as
    // PreferencesManager.activeServerIndex.
    /**
     * Every provider's login name, password, server address and host, for Family Support to take
     * out of anything it shows a helper. Only words of 3+ characters.
     */
    suspend fun privateWords(): List<String> {
        // Every saved provider, disabled ones too: Settings still shows those.
        // Server, login, password, nickname (often a login or server name), guide URL and M3U
        // playlist URL of each; not the on/off flag or the type.
        val c = creds()
        val saved = listOf(c.serverUrl, c.username, c.password, prefs.serverNickname.first(), prefs.epgUrl.first()) +
            com.iptvapp.data.roost.ServerRoutes.all().map { it.away } +
            prefs.getExtraServersWithNick().flatMap { s -> listOf(0, 1, 2, 3, 4, 7).map { s.getOrElse(it) { "" } } }
        return saved.flatMap { v -> listOf(v.trim()) + urlParts(v.trim()) }
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct().sortedByDescending { it.length }
    }

    /** A URL's host, login part and query/path values: each can be shown on its own. */
    private fun urlParts(v: String): List<String> {
        val u = try { java.net.URI(v) } catch (_: Exception) { return emptyList() }
        if (u.host == null) return emptyList()
        val query = u.rawQuery.orEmpty().split('&').mapNotNull { p ->
            p.substringAfter('=', "").takeIf { it.length >= 3 }?.let { try { java.net.URLDecoder.decode(it, "UTF-8") } catch (_: Exception) { it } }
        }
        val path = u.path.orEmpty().split("/").filter { it.length >= 6 && it.any(Char::isDigit) }
        return listOfNotNull(u.host, u.rawUserInfo, u.userInfo, u.userInfo?.substringBefore(':'), u.userInfo?.substringAfter(':', "")) + query + path
    }

    /** [privateWords], again each time anything saved changes. */
    fun privateWordsUpdates(): Flow<List<String>> =
        prefs.anyChange.map { privateWords() }.distinctUntilChanged()

    private suspend fun allConfiguredServers(): List<ConfiguredServer> {
        val primary = creds()
        val primaryNick = prefs.serverNickname.first().ifBlank { primary.username }
        val servers = mutableListOf(
            ConfiguredServer(-1, primary.serverUrl, primary.username, primary.password, primaryNick, prefs.epgUrl.first())
        )
        prefs.getExtraServersWithNick().forEachIndexed { i, s ->
            // A disabled provider is treated as if it doesn't exist for every browsing/refresh/
            // health-check purpose — this is the single choke point every one of those reads
            // through, so a provider skipped here needs zero other code changes to disappear
            // from all of them. Settings' own provider-list UI reads the raw, unfiltered list
            // directly (not through this function), so a disabled provider still shows there —
            // dimmed, with its saved credentials intact — for the user to re-enable later.
            if (!s.getOrElse(5) { "true" }.toBoolean()) return@forEachIndexed
            val nick = s.getOrElse(3) { "" }.ifBlank { s[1] }
            servers.add(ConfiguredServer(i, s[0], s[1], s[2], nick, s.getOrElse(4) { "" }, s.getOrElse(6) { "xtream" }))
        }
        return servers
    }

    /** Every login this device plays with, for telling which of them a stream uses (see Takeover). */
    suspend fun streamLogins(): List<com.iptvapp.takeover.StreamLogin> = allConfiguredServers().filter { it.type != "m3u" }
        .map { com.iptvapp.takeover.StreamLogin(it.serverIndex, it.serverUrl, it.username, it.password) }

    /** URL for a given serverIndex among currently-configured servers (0..N-1, extra providers
     * only — primary/-1 isn't relevant here since backup/sync scope merged-provider data by
     * its own serverIndex, and the primary's identity is handled separately). Used by callers
     * (Backup JSON, restore) that need the same URL-based cross-device identity SyncManager
     * already established for merged favorites, without duplicating allConfiguredServers(). */
    suspend fun getMergedServerUrls(): Map<Int, String> =
        allConfiguredServers().filter { it.serverIndex != -1 }.associate { it.serverIndex to it.serverUrl }

    /** Current nickname for each configured extra server, by serverIndex. MergedChannelEntity's
     * own serverNickname column is a snapshot written at refresh time — it goes stale the moment
     * a user renames a provider or reassigns which slot is primary vs. secondary (favorites
     * restored via sync/backup keep whatever nickname was cached on that row, not the current
     * one). UI code displaying a merged favorite's provider name should prefer this live lookup
     * over the entity's own field. */
    suspend fun getMergedServerNicknames(): Map<Int, String> =
        allConfiguredServers().filter { it.serverIndex != -1 }.associate { it.serverIndex to it.nickname }

    data class ProviderHealthStatus(
        val serverIndex: Int,
        val nickname: String,
        val serverUrl: String,
        val reachable: Boolean,
        val responseMs: Long?,
        val error: String?
    )

    data class ConnectionTestResult(val reachable: Boolean, val responseMs: Long?, val error: String?)

    /** What a provider says about the account behind it: how many streams it may run at once,
     * how many are running now, and whether it is still active.
     *
     * This logic existed only inside testProviderConnection — a manual Settings button — so the
     * app knew about connection limits in exactly the one place they didn't matter. Both
     * configured accounts report max_connections=1, which is why casting a channel knocked this
     * device off its own stream: the receiver opened a second connection on the same account.
     * Anything about to open a second stream should ask here first.
     *
     * Cached briefly rather than per-call: activeConnections changes minute to minute, so a
     * stale reading is worse than none, but asking the panel on every channel change is rude. */
    data class AccountLimits(
        val status: String?,
        val maxConnections: Int?,      // null = the panel didn't say; NOT "unlimited"
        val activeConnections: Int?,
        val fetchedAt: Long
    ) {
        val isActive get() = status.equals("Active", ignoreCase = true)
        val isSingleConnection get() = maxConnections == 1
        val atLimit get() = maxConnections != null && activeConnections != null &&
            activeConnections!! >= maxConnections!!
    }

    private val accountLimitsCache = mutableMapOf<Int, AccountLimits>()

    /** [serverIndex] follows the usual convention: -1 primary, 0..N-1 extra providers.
     * Returns null when the panel can't be reached — callers must treat that as "unknown",
     * never as "no limit". */
    suspend fun accountLimits(serverIndex: Int, forceRefresh: Boolean = false): AccountLimits? =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            if (!forceRefresh) {
                accountLimitsCache[serverIndex]?.let {
                    if (now - it.fetchedAt < 60_000L) return@withContext it
                }
            }
            val server = allConfiguredServers().firstOrNull { it.serverIndex == serverIndex }
                ?: return@withContext null
            try {
                val b = XtreamUrlBuilder(server.serverUrl, server.username, server.password)
                val response = api.authenticate(b.apiUrl(), server.username, server.password)
                if (!response.isSuccessful) return@withContext null
                val info = response.body()?.userInfo ?: return@withContext null
                val limits = AccountLimits(
                    status = info.status,
                    maxConnections = info.maxConnections.toIntOrNull(),
                    activeConnections = info.activeCons.toIntOrNull(),
                    fetchedAt = now
                )
                accountLimitsCache[serverIndex] = limits
                limits
            } catch (_: Exception) {
                null
            }
        }

    /**
     * May an automatic backup move playback from [from] onto provider [target]? This device's
     * recordings running on [target] are read now; with any, the panel is asked fresh, and a
     * missing answer keeps playback where it is (see BackupCapacity). Never moves a recording.
     */
    suspend fun backupTargetAllowed(target: Int, from: Int, fresh: Boolean = false): Boolean {
        val recording = try {
            db.recordingDao().recordingServerIndexesNow().count { it == target }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            return false
        }
        if (target == from && recording == 0) return true
        val playing = target != from && com.iptvapp.perf.AdaptivePerformance.playerStreamServer() == target
        val limits = kotlinx.coroutines.withTimeoutOrNull(BACKUP_LIMITS_TIMEOUT_MS) {
            accountLimits(target, forceRefresh = fresh || recording > 0 || playing)
        }
        return com.iptvapp.util.BackupCapacity.allows(
            target, from, recording, limits?.maxConnections, limits?.activeConnections, limits?.isActive, playing,
        )
    }

    /** Raw credentials in, reachability out — doesn't require the server to be saved/configured
     * yet, unlike checkAllProviderHealth() below (which only knows about servers already in
     * prefs.getExtraServersWithNick()). This is what the Add/Edit Provider dialogs' "Test
     * Connection" button calls, so a bad URL/credential typo is caught before ever being saved
     * — the actual root cause behind providers silently "not showing up" was that nothing
     * validated the connection at all until some other, unrelated screen happened to fail.
     *
     * Uses the plain login endpoint (api.authenticate, same one the real login screen calls)
     * rather than get_live_categories — Xtream panels almost never return HTTP 401 for bad
     * credentials, they return HTTP 200 with a JSON body describing WHY (status=Expired/
     * Disabled, active_cons >= max_connections, etc.), so reading that body gives a genuinely
     * actionable reason instead of a bare status code. A real HTTP 401 here usually means
     * something is rejecting the request before it even reaches the Xtream panel (a reverse
     * proxy/CDN with its own auth, or the URL/path being wrong entirely). */
    suspend fun testProviderConnection(serverUrl: String, username: String, password: String): ConnectionTestResult {
        val start = System.currentTimeMillis()
        return try {
            withTimeout(8_000) {
                val b = XtreamUrlBuilder(serverUrl, username, password)
                val response = api.authenticate(b.apiUrl(), username, password)
                val elapsed = System.currentTimeMillis() - start
                if (!response.isSuccessful) {
                    val hint = if (response.code() == 401)
                        "HTTP 401 — this is unusual for Xtream and often means something in front of the panel (a proxy/CDN) is blocking the request before it even reaches the login check, or the URL is wrong"
                    else "Server returned ${response.code()}"
                    return@withTimeout ConnectionTestResult(false, elapsed, hint)
                }
                val info = response.body()?.userInfo
                    ?: return@withTimeout ConnectionTestResult(false, elapsed, "Empty response from server")
                when {
                    info.status != "Active" -> ConnectionTestResult(false, elapsed, "Account status: ${info.status} — check with your provider (expired, disabled, or suspended)")
                    info.maxConnections.toIntOrNull() != null && info.activeCons.toIntOrNull() != null &&
                        info.activeCons.toInt() >= info.maxConnections.toInt() ->
                        ConnectionTestResult(false, elapsed, "$MAX_CONNECTIONS_PREFIX (${info.activeCons}/${info.maxConnections}) — another device is already using this account's connection limit")
                    else -> ConnectionTestResult(true, elapsed, null)
                }
            }
        } catch (e: Exception) {
            val elapsed = System.currentTimeMillis() - start
            val msg = if (e is kotlinx.coroutines.TimeoutCancellationException) "Timed out" else (e.message ?: "Unreachable")
            ConnectionTestResult(false, elapsed, msg)
        }
    }

    /** Live reachability probe for every ALREADY-CONFIGURED provider — a lightweight
     * get_live_categories call (small payload, same endpoint the merged-channel refresh already
     * uses) rather than a real reliability history, since only the primary provider has
     * per-channel outcome tracking today (ChannelReliabilityEntity/checkStreamHealth). This
     * answers "is this provider up right now", not "how has it performed over time" — good
     * enough for a Settings diagnostics check without needing to build out full history
     * tracking for merged providers too. */
    suspend fun checkAllProviderHealth(): List<ProviderHealthStatus> = coroutineScope {
        // m3u-type servers have no Xtream connection to test — serverUrl/username/password are
        // blank placeholders (see ConfiguredServer.type kdoc) — testProviderConnection("", "", "")
        // would just report a permanently "unreachable" provider for a source that's actually
        // fine, since playability there depends on its stored per-channel URLs, not a connection.
        allConfiguredServers().filter { it.type != "m3u" }.map { server ->
            async {
                val result = testProviderConnection(server.serverUrl, server.username, server.password)
                // Every connection in use (a channel playing here or elsewhere) means the provider
                // answered and the account works: it's up, not down. The note stays in error.
                val busy = result.error?.startsWith(MAX_CONNECTIONS_PREFIX) == true
                ProviderHealthStatus(server.serverIndex, server.nickname, server.serverUrl, result.reachable || busy, result.responseMs, result.error)
            }
        }.awaitAll()
    }

    data class ProviderSpeedTestResult(
        val serverIndex: Int,
        val nickname: String,
        val host: String,
        val tcpAvgMs: Long?,
        val tcpSuccessCount: Int,
        val httpMs: Long?,
        val error: String?,
        // Null = no channel available to test against (empty/never-synced catalog for this
        // server) rather than "not tested" — distinct from streamPlayable being explicitly
        // false, which means a real stream request was attempted and failed.
        val streamPlayable: Boolean? = null,
        // Real measured throughput in Mbps from actually downloading stream data (see
        // measureStreamThroughputMbps) — null when streamPlayable is null/false, since there's
        // nothing to measure a rate against. Distinct from streamPlayable/checkStreamHealth,
        // which only ever fetch 1 byte (Range: bytes=0-0) to confirm the server responds at all;
        // a provider can pass that instantly while still being too slow to actually stream.
        val throughputMbps: Double? = null
    )

    /** Downloads real stream bytes for up to [maxDurationMs] (or until [maxBytes], whichever
     * comes first) and returns the measured throughput in Mbps — the one thing checkStreamHealth's
     * single-byte Range probe deliberately never measures (see its own kdoc). Capped on both axes
     * so this can never turn into an accidental multi-minute/multi-hundred-MB download on a fast
     * connection or a provider that ignores Range and serves indefinitely. Returns null on any
     * failure or if literally zero bytes came back (a fast failure looks identical to "instant
     * empty response" from a raw byte count alone, so null keeps that ambiguity out of the UI
     * rather than reporting a misleading 0.0 Mbps). */
    private suspend fun measureStreamThroughputMbps(
        url: String,
        maxDurationMs: Long = 4000L,
        maxBytes: Long = 4L * 1024 * 1024
    ): Double? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        try {
            val client = okhttp3.OkHttpClient.Builder()
                .addInterceptor(com.iptvapp.data.roost.ServerRoutes.interceptor)
                .connectTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout((maxDurationMs + 3000L), java.util.concurrent.TimeUnit.MILLISECONDS)
                .build()
            val request = okhttp3.Request.Builder()
                .url(url)
                .header("User-Agent", "MKTV/${com.iptvapp.BuildConfig.VERSION_NAME} (Linux;Android) ExoPlayerLib/1.4.1")
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val body = response.body ?: return@withContext null
                val start = System.currentTimeMillis()
                var totalBytes = 0L
                val buffer = ByteArray(64 * 1024)
                body.byteStream().use { stream ->
                    while (true) {
                        val elapsed = System.currentTimeMillis() - start
                        if (elapsed >= maxDurationMs || totalBytes >= maxBytes) break
                        val read = stream.read(buffer)
                        if (read == -1) break
                        totalBytes += read
                    }
                }
                val elapsedMs = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                if (totalBytes <= 0L) return@withContext null
                // bytes -> bits (*8), ms -> seconds (/1000), bits/s -> Mbps (/1_000_000)
                (totalBytes * 8.0) / (elapsedMs / 1000.0) / 1_000_000.0
            }
        } catch (_: Exception) {
            null
        }
    }

    /** Settings' "Provider Speed Test" used to only ever test the primary server (hardcoded
     * read of prefs.credentials) — extended to loop every currently-active provider, same
     * allConfiguredServers() choke point checkAllProviderHealth() already uses, so a disabled
     * merged provider is skipped here exactly like everywhere else. Same TCP-connect-time +
     * HTTP-response-time methodology the original single-server test used, just per server and
     * run in parallel (each server's own 3x TCP probe + 1 HTTP fetch, capped by their own
     * timeouts, so one slow/dead provider can't stall the others).
     *
     * TCP-reachable + a fast HTTP response from the bare panel URL both say nothing about
     * whether an actual stream will play — a provider can happily answer both while your
     * specific account is rate-limited, the streaming endpoint is misconfigured, or the account
     * itself is blocked, all of which only show up once you request a real channel with real
     * credentials (confirmed report: a provider "pinging" fine in this test while nothing
     * actually played on either phone). checkStreamHealth already exists for exactly this —
     * GET + Range against a real stream URL, tolerant of panels that reject bare HEAD requests
     * or an unrecognized User-Agent — so this reuses it against one real channel per server
     * instead of duplicating that probe logic. */
    suspend fun runSpeedTestForAllProviders(): List<ProviderSpeedTestResult> = coroutineScope {
        // Same reasoning as checkAllProviderHealth — an m3u server's blank serverUrl isn't a
        // real host to TCP/HTTP-test against (it would just report "Could not parse host").
        allConfiguredServers().filter { it.type != "m3u" }.map { server ->
            async(Dispatchers.IO) {
                val uri = try { java.net.URI(com.iptvapp.data.roost.ServerRoutes.resolve(server.serverUrl)) } catch (_: Exception) {
                    return@async ProviderSpeedTestResult(server.serverIndex, server.nickname, server.serverUrl, null, 0, null, "Invalid server URL")
                }
                val host = uri.host ?: return@async ProviderSpeedTestResult(server.serverIndex, server.nickname, server.serverUrl, null, 0, null, "Could not parse host")
                val port = if (uri.port > 0) uri.port else if (uri.scheme == "https") 443 else 80

                val tcpTimes = mutableListOf<Long>()
                repeat(3) {
                    try {
                        val start = System.currentTimeMillis()
                        val socket = java.net.Socket()
                        socket.connect(java.net.InetSocketAddress(host, port), 3000)
                        tcpTimes.add(System.currentTimeMillis() - start)
                        socket.close()
                    } catch (_: Exception) {}
                }
                val tcpAvg = if (tcpTimes.isNotEmpty()) tcpTimes.average().toLong() else null

                val httpMs = try {
                    val start = System.currentTimeMillis()
                    val response = okHttpClient.newCall(Request.Builder().url(server.serverUrl).build()).execute()
                    val elapsed = System.currentTimeMillis() - start
                    response.close()
                    elapsed
                } catch (_: Exception) {
                    null
                }

                val resolvedStreamUrl = try {
                    if (server.serverIndex == -1) {
                        val channel = db.channelDao().getFirstChannel()
                        channel?.let { getLiveStreamUrl(it.streamId) }
                    } else {
                        val channel = db.mergedChannelDao().getFirstChannel(server.serverIndex)
                        channel?.let { getMergedLiveStreamUrl(server.serverIndex, it.streamId) }
                    }
                } catch (_: Exception) {
                    null
                }
                val streamPlayable = try {
                    resolvedStreamUrl?.let { checkStreamHealth(it) }
                } catch (_: Exception) {
                    null
                }
                // Only worth measuring real throughput once the stream has already proven
                // playable — downloading several seconds of data from a stream that's already
                // known dead/unplayable would just add latency to the test for no signal.
                val throughputMbps = if (streamPlayable == true && resolvedStreamUrl != null) {
                    measureStreamThroughputMbps(resolvedStreamUrl)
                } else null

                val error = if (tcpTimes.isEmpty() && httpMs == null) "Unreachable"
                    else if (streamPlayable == false) "Server reachable, but streams aren't playing — check your account/subscription"
                    else null
                ProviderSpeedTestResult(server.serverIndex, server.nickname, host, tcpAvg, tcpTimes.size, httpMs, error, streamPlayable, throughputMbps)
            }
        }.awaitAll()
    }

    /** Fetches live channels from every configured server (primary + extras) in parallel for
     * the "All Providers" merged browse-and-play view — a deliberately separate cache from the
     * primary server's ChannelEntity table, since two different Xtream servers can reuse the
     * same numeric stream id. Only servers that fetch successfully are written, in one atomic
     * clear+upsert, so a network hiccup on one server doesn't wipe a previously-cached other
     * server's rows. Returns serverIndex -> error message for any servers that failed. */
    // targetServerIndex: null = refresh every configured server (existing "Refresh All
    // Providers" behavior on Home), a specific index = just that one server — used by the
    // per-provider refresh button in Settings, which deliberately only touches live channels/
    // categories, never VOD/series (that's the separate Movies/Series refresh already in the
    // Display section).
    // Retrofit/Gson deserializes get_live_categories/get_live_streams' body immediately
    // (Response<List<...>>), so a provider returning HTML instead of JSON (an expired/disabled
    // account's login-redirect page, a WAF/Cloudflare block page, or just a wrong API path) never
    // surfaces as a clean HTTP error — it throws deep inside Gson with a message like "Use
    // JsonReader.setLenient(true) to accept malformed JSON at line 1 column 1 path $", which is
    // meaningless to a user and gives no hint about what's actually wrong. This recognizes that
    // specific failure signature and translates it into the real, actionable cause.
    private fun describeMergedChannelFetchError(e: Exception): String {
        if (e is kotlinx.coroutines.TimeoutCancellationException) return "Timed out"
        val message = e.message ?: return "Unknown error"
        val looksLikeNonJsonBody = e is com.google.gson.stream.MalformedJsonException ||
            message.contains("MalformedJsonException") ||
            message.contains("setLenient", ignoreCase = true) ||
            message.contains("Use JsonReader", ignoreCase = true)
        return if (looksLikeNonJsonBody) {
            "Provider returned an invalid response instead of channel data. This can mean the " +
                "login has expired/been disabled or the connection limit was hit — but it's also " +
                "commonly caused by a weak or unstable network connection corrupting the " +
                "response, or a router/network blocking or redirecting the request (e.g. a " +
                "captive portal or DNS filtering on that Wi-Fi). If this works on one network " +
                "but not another (or on one device but not another), suspect the network first " +
                "before assuming the provider is at fault."
        } else {
            message
        }
    }

    // Serializes concurrent refreshMergedChannels/Vod/Series calls against their own table —
    // each snapshots current favorites (getUserData()) before its network fetch, then
    // clearForServer+upsertAll once done, and two overlapping calls race that snapshot-fetch-
    // write cycle against each other (whichever finishes last silently overwrites the other's
    // more up-to-date state with its own stale snapshot — this exact race was already the
    // confirmed root cause of merged-provider favorites occasionally reverting, per
    // HomeViewModel.mergedChannelsRefreshJob's own kdoc). That fix only guards calls going
    // through HomeViewModel — SettingsActivity's per-provider "Refresh Channels" button calls
    // this repository directly, so the same race was still fully reachable from there, this time
    // racing the raw DELETE+INSERT statements themselves rather than just favorite state,
    // observed on a real device as a SQLiteException("SQL logic error") inside clearForServer.
    // Moved down here (a Hilt singleton, shared by every caller, unlike a per-Activity
    // ViewModel) so it actually covers all of them. A Mutex makes a second overlapping caller
    // wait and then run its own real, correct refresh afterward, rather than HomeViewModel's
    // coarser "silently no-op if one's already in flight" — slower in the rare case two refreshes
    // actually overlap, but every caller gets a real result instead of a fabricated empty one.
    private val mergedChannelsRefreshMutex = Mutex()
    private val mergedVodRefreshMutex = Mutex()
    private val mergedSeriesRefreshMutex = Mutex()

    suspend fun refreshMergedChannels(
        targetServerIndex: Int? = null,
        progress: com.iptvapp.util.RefreshProgress? = null,
        onProgress: (completedServers: Int, totalServers: Int, itemsSoFar: Int) -> Unit = { _, _, _ -> }
    ): Map<Int, String> = withContext(Dispatchers.Default) { mergedChannelsRefreshMutex.withLock {
        // m3u-type servers have no Xtream API to re-fetch from below — their channels were
        // written directly at import time (see importM3uAsSecondarySource) and just sit as-is
        // until the source is removed and re-added. Filtered out here rather than left to fail
        // inside the fetch loop, which would both show a confusing "Server returned ___" error
        // for a provider that was never supposed to be contacted, and (for a targeted single-
        // server refresh) leave that provider's own "Refresh Channels" button perpetually
        // failing — see SettingsActivity.updateServerList, which hides that button for m3u rows
        // for the same reason instead of surfacing this as an error.
        val servers = allConfiguredServers().let { all ->
            if (targetServerIndex == null) all else all.filter { it.serverIndex == targetServerIndex }
        }.filter { it.type != "m3u" }
        val completedCount = java.util.concurrent.atomic.AtomicInteger(0)
        // Written by each provider's async block, which now run in parallel on Dispatchers.Default.
        val errors = java.util.Collections.synchronizedMap(mutableMapOf<Int, String>())
        val keptAway = java.util.concurrent.atomic.AtomicBoolean(false)
        val results = mutableListOf<MergedChannelEntity>()
        // Wholesale re-fetch must not silently un-favorite/un-folder every merged channel —
        // same class of bug just fixed for the primary provider's ChannelEntity table.
        val mergedUserData = db.mergedChannelDao().getUserData().associateBy { it.serverIndex to it.streamId }
        // Restored favorites / folders still waiting for their channel ("serverUrl|streamId|…").
        val pendingMerged = (prefs.pendingMergedFavorites.first() + prefs.pendingMergedChannelFolders.first())
            .map { it.split("|").take(2).joinToString("|") }.toSet()
        val usaOnly = prefs.usaOnlyChannels.first()
        // Servers fetched successfully — cleared even when USA Only leaves them no rows, or their old
        // worldwide list would stay behind.
        val succeeded = java.util.Collections.synchronizedSet(mutableSetOf<Int>())
        coroutineScope {
            servers.map { server ->
                async {
                    try {
                        // The shared OkHttp client's read timeout is 120s (fine for a normal
                        // single-provider request) — with several extra providers configured,
                        // one slow/dead one used to stall the ENTIRE "All Providers" refresh
                        // for up to that long before the batch's error map was even populated.
                        // A per-server budget here means one bad provider can't hold the other,
                        // healthy ones hostage. Originally 15s, which was confirmed too tight for
                        // a large catalog (tens of thousands of channels) over a slower connection
                        // (a VPN, or a weak signal) — the request was otherwise succeeding
                        // (confirmed via a real device test: login succeeded through a VPN, only
                        // the channel-list fetch itself timed out), just not fast enough. Raised
                        // to give that case a real chance while still bounded.
                        keepWhileAway(server.serverUrl, "channels") { mergedUserData.keys.count { it.first == server.serverIndex } }
                        kotlinx.coroutines.withTimeout(45_000) {
                        val builder = XtreamUrlBuilder(server.serverUrl, server.username, server.password)
                        // Categories are fetched too — a single provider can itself have tens
                        // of thousands of channels, so a flat per-server list is just as
                        // unusable as one giant cross-server list; category grouping is
                        // required at both levels.
                        val catResponse = api.getLiveCategories(builder.apiUrl(), server.username, server.password)
                        noteGroupOrder(server, "live", catResponse)
                        val categoryNames = if (catResponse.isSuccessful) {
                            (catResponse.body() ?: emptyList()).associate { it.categoryId to it.categoryName }
                        } else emptyMap()
                        val response = api.getLiveStreams(builder.apiUrl(), server.username, server.password, count = progress?.count)
                        if (!response.isSuccessful) throw Exception("Server returned ${response.code()}")
                        val list = keepUsaOnlyIfSet(
                            response.body() ?: emptyList(), usaOnly,
                            customized = { s ->
                                val u = mergedUserData[server.serverIndex to s.streamId]
                                "${server.serverUrl}|${s.streamId}" in pendingMerged ||
                                    u != null && (u.isFavorite || u.isHidden || u.favoriteFolderId != null || u.manualGenre != null)
                            }
                        ) { categoryNames }
                        succeeded += server.serverIndex
                        if (com.iptvapp.BuildConfig.DEBUG) android.util.Log.d("MergedChannels", "serverIndex=${server.serverIndex} (${server.nickname}) fetched ${list.size} channels, ${categoryNames.size} categories")
                        if (com.iptvapp.BuildConfig.DEBUG) android.util.Log.d("MergedChannels", "serverIndex=${server.serverIndex} sample category names: ${categoryNames.values.take(30)}")
                        synchronized(results) {
                            results.addAll(list.map {
                                val prev = mergedUserData[server.serverIndex to it.streamId]
                                MergedChannelEntity(
                                    serverIndex = server.serverIndex,
                                    streamId = it.streamId,
                                    name = it.name,
                                    streamIcon = it.streamIcon,
                                    num = it.num,
                                    serverNickname = server.nickname,
                                    categoryId = it.categoryId,
                                    categoryName = it.categoryId?.let { id -> categoryNames[id] } ?: "Uncategorized",
                                    isFavorite = prev?.isFavorite ?: false,
                                    favoriteFolderId = prev?.favoriteFolderId,
                                    epgChannelId = it.epgChannelId,
                                    manualGenre = prev?.manualGenre,
                                    favOrder = prev?.favOrder ?: 0,
                                    isHidden = prev?.isHidden ?: false,
                                    tvArchive = it.tvArchive,
                                    tvArchiveDuration = it.tvArchiveDuration?.trim()?.toIntOrNull() ?: 0
                                )
                            })
                        }
                        } // withTimeout
                    } catch (e: com.iptvapp.data.roost.AwayFromHome) {
                        // Not a failure, unless it was asked for by itself.
                        if (targetServerIndex != null) errors[server.serverIndex] = e.message.orEmpty() else keptAway.set(true)
                    } catch (e: Exception) {
                        // This provider timing out is its failure; the whole refresh being cancelled is not.
                        com.iptvapp.util.rethrowIfCancelled(e)
                        val msg = describeMergedChannelFetchError(e)
                        android.util.Log.e("MergedChannels", "serverIndex=${server.serverIndex} (${server.nickname}) failed: ${e.message}", e)
                        errors[server.serverIndex] = msg
                    } finally {
                        onProgress(completedCount.incrementAndGet(), servers.size, synchronized(results) { results.size })
                    }
                }
            }.forEach { it.await() }
        }
        if (com.iptvapp.BuildConfig.DEBUG) android.util.Log.d("MergedChannels", "refresh done: ${results.size} total channels, errors=$errors")
        // Only clear rows for servers that actually succeeded this refresh — a server whose
        // fetch failed (timeout, bad response) contributes nothing to `results`, so clearing
        // its rows unconditionally (the old behavior) permanently deleted that server's cached
        // channels AND favorites on a single transient hiccup, with nothing left for the next
        // refresh's `prev` lookup to restore them from either.
        // NonCancellable was v6.73's attempt at this same recurring SQLiteException("SQL logic
        // error") in clearForServer — v6.72's mutex (a different theory: two overlapping
        // refreshes) had already failed to stop it too. Both are left in place; neither is known
        // to be wrong, but the crash has now recurred identically after both, on v6.74's fully-
        // fixed (no longer truncated) crash report, still with no "Caused by" chain and the same
        // suppressed Cancelling context — which, on reflection, is very likely just the ordinary,
        // automatic effect of ANY unhandled exception propagating through a launch{} coroutine's
        // Job, not evidence specific to this crash. Not attempting a fourth guess. Logging
        // breadcrumbs instead — Crashlytics attaches recent log() calls to whatever crash follows
        // them — so if this happens again, the report shows which serverIndex and how many rows,
        // rather than needing a sixth identical stack trace to stare at. Note allConfiguredServers()
        // always includes the primary provider at index -1, so this runs (and this exact crash
        // has always been reachable) even with zero secondary providers configured.
        withContext(NonCancellable) {
            (results.map { it.serverIndex } + succeeded).distinct().forEach { serverIndex ->
                val count = results.count { it.serverIndex == serverIndex }
                crashBreadcrumb("refreshMergedChannels: clearForServer(serverIndex=$serverIndex, incomingRows=$count)")
                db.mergedChannelDao().clearForServer(serverIndex)
            }
            // A single @Upsert call over the WHOLE combined results list runs as one giant
            // transaction — fine for a small catalog, but a provider with a large one (tens of
            // thousands of channels) could leave that one COMMIT running for minutes on slower
            // storage (confirmed via SQLiteConnectionPool logs on a Shield box: a stuck COMMIT held
            // the only active connection, starving every other DB read — including the one backing
            // the channel list UI — so channels never appeared even though the fetch itself
            // succeeded). Same fix already applied to VOD/series sync (fetchVodStreams/
            // fetchSeries) for the same reason — chunk so only one chunk's worth of rows commits at
            // a time.
            results.chunked(2000).forEachIndexed { i, chunk ->
                crashBreadcrumb("refreshMergedChannels: upsertAll chunk ${i + 1}/${(results.size + 1999) / 2000} (${chunk.size} rows)")
                db.mergedChannelDao().upsertAll(chunk)
                progress?.saved(minOf((i + 1) * 2000, results.size), results.size)
            }
            crashBreadcrumb("refreshMergedChannels: write phase complete, ${results.size} total rows across ${servers.size} servers")
            applyPendingMergedRestoreData(servers)
        }
        // A full pass with every provider through: these lists match the setting they were fetched under.
        if (targetServerIndex == null && errors.isEmpty() && !keptAway.get()) prefs.setListsUsaOnlyMerged(if (usaOnly) "on" else "off")
        errors
    } }

    /** Applies any merged favorites/folders/pinned categories restored from a backup, once the
     * relevant server's channels actually exist locally to apply them to — matched by server
     * URL (see buildBackupJson/applyBackupJson in SettingsActivity). Each pending entry is only
     * consumed (removed from the pending set) once its target channel/category was actually
     * found this refresh; anything for a server not yet refreshed stays pending. */
    private suspend fun applyPendingMergedRestoreData(refreshedServers: List<ConfiguredServer>) {
        val urlByServerIndex = refreshedServers.associate { it.serverUrl to it.serverIndex }

        val pendingFavorites = prefs.pendingMergedFavorites.first()
        if (pendingFavorites.isNotEmpty()) {
            val remaining = pendingFavorites.filter { key ->
                val parts = key.split("|")
                val url = parts.getOrNull(0)
                val streamId = parts.getOrNull(1)?.toIntOrNull()
                val serverIndex = url?.let { urlByServerIndex[it] }
                if (serverIndex != null && streamId != null) {
                    val channel = db.mergedChannelDao().getByIndexAndId(serverIndex, streamId)
                    if (channel != null) {
                        db.mergedChannelDao().setFavorite(serverIndex, streamId, true)
                        false // consumed, drop from pending
                    } else true // server refreshed but this channel wasn't in it — keep waiting
                } else true // not this server's URL — leave pending for its own refresh
            }.toSet()
            if (remaining != pendingFavorites) prefs.setPendingMergedFavorites(remaining)
        }

        val pendingCategories = prefs.pendingMergedFavoriteCategories.first()
        if (pendingCategories.isNotEmpty()) {
            val remaining = pendingCategories.filter { key ->
                val parts = key.split("|")
                val url = parts.getOrNull(0)
                val categoryId = parts.getOrNull(1)
                val serverIndex = url?.let { urlByServerIndex[it] }
                serverIndex == null // keep pending only if this server hasn't been refreshed yet
            }.toSet()
            // Categories are just a preference marker (no local row to check existence
            // against), so apply as soon as we know this server was refreshed at all.
            pendingCategories.minus(remaining).forEach { key ->
                val parts = key.split("|")
                val url = parts.getOrNull(0)
                val categoryId = parts.getOrNull(1) ?: return@forEach
                val serverIndex = url?.let { urlByServerIndex[it] } ?: return@forEach
                prefs.addFavoriteMergedCategoryId("$serverIndex:$categoryId")
            }
            if (remaining != pendingCategories) prefs.setPendingMergedFavoriteCategories(remaining)
        }

        val pendingFolders = prefs.pendingMergedChannelFolders.first()
        if (pendingFolders.isNotEmpty()) {
            val existingFolders = db.favoriteFolderDao().getAll().first()
            val idByName = existingFolders.associate { it.name to it.id }.toMutableMap()
            var nextOrder = existingFolders.size
            val remaining = pendingFolders.filter { key ->
                val parts = key.split("|")
                val url = parts.getOrNull(0)
                val streamId = parts.getOrNull(1)?.toIntOrNull()
                val folderName = parts.getOrNull(2)
                val serverIndex = url?.let { urlByServerIndex[it] }
                if (serverIndex != null && streamId != null && folderName != null) {
                    val channel = db.mergedChannelDao().getByIndexAndId(serverIndex, streamId)
                    if (channel != null) {
                        var folderId = idByName[folderName]
                        if (folderId == null) {
                            folderId = db.favoriteFolderDao().insert(
                                com.iptvapp.data.local.entities.FavoriteFolderEntity(name = folderName, sortOrder = nextOrder++)
                            ).toInt()
                            idByName[folderName] = folderId
                        }
                        db.mergedChannelDao().setFavoriteFolder(serverIndex, streamId, folderId)
                        false
                    } else true
                } else true
            }.toSet()
            if (remaining != pendingFolders) prefs.setPendingMergedChannelFolders(remaining)
        }
    }

    /** VOD equivalent of applyPendingMergedRestoreData — same matched-by-URL, consume-once-
     * applied shape, minus the categories block (no per-category favorite concept exists for
     * merged VOD). */
    private suspend fun applyPendingMergedVodRestoreData(refreshedServers: List<ConfiguredServer>) {
        val urlByServerIndex = refreshedServers.associate { it.serverUrl to it.serverIndex }

        val pendingFavorites = prefs.pendingMergedVodFavorites.first()
        if (pendingFavorites.isNotEmpty()) {
            val remaining = pendingFavorites.filter { key ->
                val parts = key.split("|")
                val url = parts.getOrNull(0)
                val streamId = parts.getOrNull(1)?.toIntOrNull()
                val serverIndex = url?.let { urlByServerIndex[it] }
                if (serverIndex != null && streamId != null) {
                    val vod = db.mergedVodDao().getByIndexAndId(serverIndex, streamId)
                    if (vod != null) {
                        db.mergedVodDao().setFavorite(serverIndex, streamId, true)
                        false
                    } else true
                } else true
            }.toSet()
            if (remaining != pendingFavorites) prefs.setPendingMergedVodFavorites(remaining)
        }

        val pendingFolders = prefs.pendingMergedVodFolders.first()
        if (pendingFolders.isNotEmpty()) {
            val existingFolders = db.favoriteFolderDao().getAll().first()
            val idByName = existingFolders.associate { it.name to it.id }.toMutableMap()
            var nextOrder = existingFolders.size
            val remaining = pendingFolders.filter { key ->
                val parts = key.split("|")
                val url = parts.getOrNull(0)
                val streamId = parts.getOrNull(1)?.toIntOrNull()
                val folderName = parts.getOrNull(2)
                val serverIndex = url?.let { urlByServerIndex[it] }
                if (serverIndex != null && streamId != null && folderName != null) {
                    val vod = db.mergedVodDao().getByIndexAndId(serverIndex, streamId)
                    if (vod != null) {
                        var folderId = idByName[folderName]
                        if (folderId == null) {
                            folderId = db.favoriteFolderDao().insert(
                                com.iptvapp.data.local.entities.FavoriteFolderEntity(name = folderName, sortOrder = nextOrder++)
                            ).toInt()
                            idByName[folderName] = folderId
                        }
                        db.mergedVodDao().setFavoriteFolder(serverIndex, streamId, folderId)
                        false
                    } else true
                } else true
            }.toSet()
            if (remaining != pendingFolders) prefs.setPendingMergedVodFolders(remaining)
        }

        // Hidden categories — unlike favorites/folders above, no local-row dependency at all
        // (a category id is just a string, not tied to a fetched item), so this only needs the
        // URL to resolve to a serverIndex, not that server's categories to actually exist yet.
        val pendingHidden = prefs.pendingHiddenMergedVodCategories.first()
        if (pendingHidden.isNotEmpty()) {
            val remaining = pendingHidden.filter { key ->
                val parts = key.split("|")
                val url = parts.getOrNull(0)
                val categoryId = parts.getOrNull(1)
                val serverIndex = url?.let { urlByServerIndex[it] }
                if (serverIndex != null && categoryId != null) {
                    prefs.addHiddenMergedVodCategoryIds(setOf("$serverIndex:$categoryId"))
                    false
                } else true
            }.toSet()
            if (remaining != pendingHidden) prefs.setPendingHiddenMergedVodCategories(remaining)
        }
    }

    /** Series equivalent of applyPendingMergedVodRestoreData — same shape, seriesId instead of
     * streamId. */
    private suspend fun applyPendingMergedSeriesRestoreData(refreshedServers: List<ConfiguredServer>) {
        val urlByServerIndex = refreshedServers.associate { it.serverUrl to it.serverIndex }

        val pendingFavorites = prefs.pendingMergedSeriesFavorites.first()
        if (pendingFavorites.isNotEmpty()) {
            val remaining = pendingFavorites.filter { key ->
                val parts = key.split("|")
                val url = parts.getOrNull(0)
                val seriesId = parts.getOrNull(1)?.toIntOrNull()
                val serverIndex = url?.let { urlByServerIndex[it] }
                if (serverIndex != null && seriesId != null) {
                    val series = db.mergedSeriesDao().getByIndexAndId(serverIndex, seriesId)
                    if (series != null) {
                        db.mergedSeriesDao().setFavorite(serverIndex, seriesId, true)
                        false
                    } else true
                } else true
            }.toSet()
            if (remaining != pendingFavorites) prefs.setPendingMergedSeriesFavorites(remaining)
        }

        val pendingFolders = prefs.pendingMergedSeriesFolders.first()
        if (pendingFolders.isNotEmpty()) {
            val existingFolders = db.favoriteFolderDao().getAll().first()
            val idByName = existingFolders.associate { it.name to it.id }.toMutableMap()
            var nextOrder = existingFolders.size
            val remaining = pendingFolders.filter { key ->
                val parts = key.split("|")
                val url = parts.getOrNull(0)
                val seriesId = parts.getOrNull(1)?.toIntOrNull()
                val folderName = parts.getOrNull(2)
                val serverIndex = url?.let { urlByServerIndex[it] }
                if (serverIndex != null && seriesId != null && folderName != null) {
                    val series = db.mergedSeriesDao().getByIndexAndId(serverIndex, seriesId)
                    if (series != null) {
                        var folderId = idByName[folderName]
                        if (folderId == null) {
                            folderId = db.favoriteFolderDao().insert(
                                com.iptvapp.data.local.entities.FavoriteFolderEntity(name = folderName, sortOrder = nextOrder++)
                            ).toInt()
                            idByName[folderName] = folderId
                        }
                        db.mergedSeriesDao().setFavoriteFolder(serverIndex, seriesId, folderId)
                        false
                    } else true
                } else true
            }.toSet()
            if (remaining != pendingFolders) prefs.setPendingMergedSeriesFolders(remaining)
        }

        val pendingHidden = prefs.pendingHiddenMergedSeriesCategories.first()
        if (pendingHidden.isNotEmpty()) {
            val remaining = pendingHidden.filter { key ->
                val parts = key.split("|")
                val url = parts.getOrNull(0)
                val categoryId = parts.getOrNull(1)
                val serverIndex = url?.let { urlByServerIndex[it] }
                if (serverIndex != null && categoryId != null) {
                    prefs.addHiddenMergedSeriesCategoryIds(setOf("$serverIndex:$categoryId"))
                    false
                } else true
            }.toSet()
            if (remaining != pendingHidden) prefs.setPendingHiddenMergedSeriesCategories(remaining)
        }
    }

    private fun groupsKnown(groups: retrofit2.Response<List<Category>>) {
        if (!groups.isSuccessful) throw Exception("Server returned ${groups.code()}")
        groupsLoaded.clear()
    }

    /** Movies-tab equivalent of refreshMergedChannels — same per-server fetch/timeout/
     * clear-only-successful-servers/preserve-favorites shape, sourced from get_vod_categories
     * and get_vod_streams instead of the live-channel endpoints. Deliberately a separate
     * refresh action from refreshMergedChannels (not folded into "Refresh All Providers"),
     * since VOD catalogs are typically much larger than live channel lists and would make an
     * already-slow multi-provider refresh noticeably slower for users who only care about live
     * channels — matches the existing precedent of Live/Movies/Series having independent
     * refresh buttons for the primary provider too. */
    suspend fun refreshMergedVod(
        targetServerIndex: Int? = null,
        timeoutMs: Long = 60_000,
        onProgress: (completedServers: Int, totalServers: Int, itemsSoFar: Int) -> Unit = { _, _, _ -> }
    ): Map<Int, String> = withContext(Dispatchers.Default) { mergedVodRefreshMutex.withLock {
        // Serialized against concurrent overlapping calls — see refreshMergedChannels' own kdoc
        // on mergedChannelsRefreshMutex, same race, same fix, same table-scoped mutex here.
        // M3U import only ever carries live channels (see M3uParser) — an m3u-type server never
        // has VOD to fetch, same reasoning as refreshMergedChannels' own m3u filter.
        val servers = allConfiguredServers().let { all ->
            if (targetServerIndex == null) all else all.filter { it.serverIndex == targetServerIndex }
        }.filter { it.type != "m3u" }
        val completedCount = java.util.concurrent.atomic.AtomicInteger(0)
        // Written by each provider's async block, which now run in parallel on Dispatchers.Default.
        val errors = java.util.Collections.synchronizedMap(mutableMapOf<Int, String>())
        val results = mutableListOf<MergedVodEntity>()
        val mergedUserData = db.mergedVodDao().getUserData().associateBy { it.serverIndex to it.streamId }
        coroutineScope {
            servers.map { server ->
                async {
                    try {
                        // Movie catalogs are typically far larger/slower to enumerate than live
                        // channel lists (which use a 15s budget just above/below) — 15s here was
                        // timing out both configured providers every time in practice, even
                        // though the request was genuinely still in flight, not actually stuck.
                        kotlinx.coroutines.withTimeout(timeoutMs) {
                            val builder = XtreamUrlBuilder(server.serverUrl, server.username, server.password)
                            keepWhileAway(server.serverUrl, "movies") { mergedUserData.keys.count { it.first == server.serverIndex } }
                            val catResponse = api.getVodCategories(builder.apiUrl(), server.username, server.password)
                        noteGroupOrder(server, "vod", catResponse)
                            if (prefs.loadsByGroup(server.login())) { groupsKnown(catResponse); noteGroupTitles(server, "vod"); return@withTimeout }
                            val categoryNames = if (catResponse.isSuccessful) {
                                (catResponse.body() ?: emptyList()).associate { it.categoryId to it.categoryName }
                            } else emptyMap()
                            val response = api.getVodStreams(builder.apiUrl(), server.username, server.password)
                            if (!response.isSuccessful) throw Exception("Server returned ${response.code()}")
                            val list = response.body() ?: emptyList()
                            prefs.noteCatalogSize(server.login(), "movie", null)
                            synchronized(results) {
                                results.addAll(list.map {
                                    mergedMovieOf(server, it, it.categoryId?.let { id -> categoryNames[id] } ?: "Uncategorized", mergedUserData[server.serverIndex to it.streamId])
                                })
                            }
                        }
                    } catch (e: com.iptvapp.data.roost.AwayFromHome) {
                        if (targetServerIndex != null) errors[server.serverIndex] = e.message.orEmpty()
                    } catch (e: Exception) {
                        // This provider timing out is its failure; the whole refresh being cancelled is not.
                        com.iptvapp.util.rethrowIfCancelled(e)
                        val msg = if (e is kotlinx.coroutines.TimeoutCancellationException) "Timed out" else e.message
                        android.util.Log.e("MergedVod", "serverIndex=${server.serverIndex} (${server.nickname}) failed: $msg", e)
                        prefs.noteCatalogSize(server.login(), "movie", e)
                        errors[server.serverIndex] = msg ?: "Unknown error"
                    } finally {
                        onProgress(completedCount.incrementAndGet(), servers.size, synchronized(results) { results.size })
                    }
                }
            }.forEach { it.await() }
        }
        // NonCancellable — see refreshMergedChannels' own comment on why this clear-then-insert
        // sequence can't be left interruptible mid-way; same fix, same reasoning, same table
        // shape.
        withContext(NonCancellable) {
            results.map { it.serverIndex }.distinct().forEach { serverIndex ->
                db.mergedVodDao().clearForServer(serverIndex)
            }
            db.mergedVodDao().upsertAll(results)
            applyPendingMergedVodRestoreData(servers)
            watch.showWaiting()
        }
        errors
    } }

    fun getMergedVodServerSummaries(): Flow<List<MergedVodServerSummary>> =
        withUnopenedServers(db.mergedVodDao().getServerSummaries(), "vod", { it.serverIndex }) { i, name -> MergedVodServerSummary(i, name, 0) }

    fun getMergedVodCategorySummaries(serverIndex: Int): Flow<List<MergedVodCategorySummary>> =
        withUnopened(db.mergedVodDao().getCategorySummaries(serverIndex), serverIndex, "vod", { it.categoryId }, { it.categoryName }, { g, n -> g.copy(vodCount = maxOf(g.vodCount, n)) }) { id, name -> MergedVodCategorySummary(id, name, 0) }
            .kidsSafe({ it.categoryName })

    fun getMergedVodByCategory(serverIndex: Int, categoryId: String?): Flow<List<MergedVodEntity>> =
        db.mergedVodDao().getByServerAndCategory(serverIndex, categoryId)

    suspend fun getMergedVodByIndexAndId(serverIndex: Int, streamId: Int): MergedVodEntity? =
        db.mergedVodDao().getByIndexAndId(serverIndex, streamId)

    fun searchMergedVod(query: String): Flow<List<MergedVodEntity>> = db.mergedVodDao().search(ftsQuery(query)).kidsSafe({ it.name }, { it.categoryName })

    suspend fun setMergedVodFavorite(vod: MergedVodEntity, isFavorite: Boolean) {
        db.mergedVodDao().setFavorite(vod.serverIndex, vod.streamId, isFavorite)
    }

    suspend fun setMergedVodFolder(vod: MergedVodEntity, folderId: Int?) {
        db.mergedVodDao().setFavoriteFolder(vod.serverIndex, vod.streamId, folderId)
    }

    fun getHiddenMergedVod(): Flow<List<MergedVodEntity>> = db.mergedVodDao().getHidden()
    // Chunked for the same reason as bulkHideChannels — merged VOD catalogs are the largest in
    // the app (100k+ items on some providers), so a selectAll()-driven bulk hide here is the
    // highest-scale case for the SQLite bound-variable ceiling.
    suspend fun bulkHideMergedVod(serverIndex: Int, streamIds: List<Int>) {
        streamIds.chunked(500).forEach { db.mergedVodDao().bulkSetHidden(serverIndex, it) }
    }

    suspend fun saveMergedVodProgress(serverIndex: Int, streamId: Int, watchedMs: Long, durationMs: Long) =
        viewedNow(com.iptvapp.data.watch.WatchTarget.Movie(serverIndex, streamId), watchedMs, durationMs)

    suspend fun getMergedVodProgress(serverIndex: Int, streamId: Int): Pair<Long, Long> {
        val watched = db.mergedVodDao().getWatchedMs(serverIndex, streamId) ?: 0L
        val duration = db.mergedVodDao().getDurationMs(serverIndex, streamId) ?: 0L
        return Pair(watched, duration)
    }

    /** Same per-server-credentialed URL-building precedent as getMergedLiveStreamUrl. */
    suspend fun getMergedVodStreamUrl(serverIndex: Int, streamId: Int, containerExtension: String): String {
        val server = allConfiguredServers().firstOrNull { it.serverIndex == serverIndex }
            ?: throw Exception("Server no longer configured")
        return XtreamUrlBuilder(server.serverUrl, server.username, server.password).vodStreamUrl(streamId, containerExtension)
    }

    /** Series-tab equivalent of refreshMergedVod — same shape, sourced from get_series_categories
     * and get_series instead of the VOD endpoints. Only series METADATA is cached here; season/
     * episode data is fetched on demand per-open via fetchMergedSeriesInfo below and never
     * cached, matching how the primary provider's SeriesDetailActivity already works. */
    suspend fun refreshMergedSeries(
        targetServerIndex: Int? = null,
        timeoutMs: Long = 60_000,
        onProgress: (completedServers: Int, totalServers: Int, itemsSoFar: Int) -> Unit = { _, _, _ -> }
    ): Map<Int, String> = withContext(Dispatchers.Default) { mergedSeriesRefreshMutex.withLock {
        // Serialized against concurrent overlapping calls — see refreshMergedChannels' own kdoc
        // on mergedChannelsRefreshMutex, same race, same fix, same table-scoped mutex here.
        // M3U import only ever carries live channels (see M3uParser) — an m3u-type server never
        // has series to fetch, same reasoning as refreshMergedChannels' own m3u filter.
        val servers = allConfiguredServers().let { all ->
            if (targetServerIndex == null) all else all.filter { it.serverIndex == targetServerIndex }
        }.filter { it.type != "m3u" }
        val completedCount = java.util.concurrent.atomic.AtomicInteger(0)
        // Written by each provider's async block, which now run in parallel on Dispatchers.Default.
        val errors = java.util.Collections.synchronizedMap(mutableMapOf<Int, String>())
        val results = mutableListOf<MergedSeriesEntity>()
        val mergedUserData = db.mergedSeriesDao().getUserData().associateBy { it.serverIndex to it.seriesId }
        coroutineScope {
            servers.map { server ->
                async {
                    try {
                        // Same reasoning as merged VOD's refresh above — series catalogs are
                        // large/slow enough that the 15s budget live channels use was timing out
                        // real, still-in-flight requests rather than catching genuinely stuck ones.
                        kotlinx.coroutines.withTimeout(timeoutMs) {
                            val builder = XtreamUrlBuilder(server.serverUrl, server.username, server.password)
                            keepWhileAway(server.serverUrl, "series") { mergedUserData.keys.count { it.first == server.serverIndex } }
                            val catResponse = api.getSeriesCategories(builder.apiUrl(), server.username, server.password)
                        noteGroupOrder(server, "series", catResponse)
                            if (prefs.loadsByGroup(server.login())) { groupsKnown(catResponse); noteGroupTitles(server, "series"); return@withTimeout }
                            val categoryNames = if (catResponse.isSuccessful) {
                                (catResponse.body() ?: emptyList()).associate { it.categoryId to it.categoryName }
                            } else emptyMap()
                            val response = api.getSeries(builder.apiUrl(), server.username, server.password)
                            if (!response.isSuccessful) throw Exception("Server returned ${response.code()}")
                            val list = response.body() ?: emptyList()
                            prefs.noteCatalogSize(server.login(), "series", null)
                            synchronized(results) {
                                results.addAll(list.map {
                                    mergedSeriesOf(server, it, it.categoryId?.let { id -> categoryNames[id] } ?: "Uncategorized", mergedUserData[server.serverIndex to it.seriesId])
                                })
                            }
                        }
                    } catch (e: com.iptvapp.data.roost.AwayFromHome) {
                        if (targetServerIndex != null) errors[server.serverIndex] = e.message.orEmpty()
                    } catch (e: Exception) {
                        // This provider timing out is its failure; the whole refresh being cancelled is not.
                        com.iptvapp.util.rethrowIfCancelled(e)
                        val msg = if (e is kotlinx.coroutines.TimeoutCancellationException) "Timed out" else e.message
                        android.util.Log.e("MergedSeries", "serverIndex=${server.serverIndex} (${server.nickname}) failed: $msg", e)
                        prefs.noteCatalogSize(server.login(), "series", e)
                        errors[server.serverIndex] = msg ?: "Unknown error"
                    } finally {
                        onProgress(completedCount.incrementAndGet(), servers.size, synchronized(results) { results.size })
                    }
                }
            }.forEach { it.await() }
        }
        // NonCancellable — see refreshMergedChannels' own comment on why this clear-then-insert
        // sequence can't be left interruptible mid-way; same fix, same reasoning, same table
        // shape.
        withContext(NonCancellable) {
            results.map { it.serverIndex }.distinct().forEach { serverIndex ->
                db.mergedSeriesDao().clearForServer(serverIndex)
            }
            db.mergedSeriesDao().upsertAll(results)
            applyPendingMergedSeriesRestoreData(servers)
        }
        errors
    } }

    fun getMergedSeriesServerSummaries(): Flow<List<MergedSeriesServerSummary>> =
        withUnopenedServers(db.mergedSeriesDao().getServerSummaries(), "series", { it.serverIndex }) { i, name -> MergedSeriesServerSummary(i, name, 0) }

    fun getMergedSeriesCategorySummaries(serverIndex: Int): Flow<List<MergedSeriesCategorySummary>> =
        withUnopened(db.mergedSeriesDao().getCategorySummaries(serverIndex), serverIndex, "series", { it.categoryId }, { it.categoryName }, { g, n -> g.copy(seriesCount = maxOf(g.seriesCount, n)) }) { id, name -> MergedSeriesCategorySummary(id, name, 0) }
            .kidsSafe({ it.categoryName })

    fun getMergedSeriesByCategory(serverIndex: Int, categoryId: String?): Flow<List<MergedSeriesEntity>> =
        db.mergedSeriesDao().getByServerAndCategory(serverIndex, categoryId)

    suspend fun getMergedSeriesByIndexAndId(serverIndex: Int, seriesId: Int): MergedSeriesEntity? =
        db.mergedSeriesDao().getByIndexAndId(serverIndex, seriesId)

    fun searchMergedSeries(query: String): Flow<List<MergedSeriesEntity>> = db.mergedSeriesDao().search(ftsQuery(query)).kidsSafe({ it.name }, { it.categoryName })

    suspend fun setMergedSeriesFavorite(series: MergedSeriesEntity, isFavorite: Boolean) {
        db.mergedSeriesDao().setFavorite(series.serverIndex, series.seriesId, isFavorite)
    }

    suspend fun setMergedSeriesFolder(series: MergedSeriesEntity, folderId: Int?) {
        db.mergedSeriesDao().setFavoriteFolder(series.serverIndex, series.seriesId, folderId)
    }

    /** Favorites every series in a merged category at once — long-press on a category in the
     * Providers > Series browse view, instead of favoriting one show at a time. */
    suspend fun setMergedSeriesFavoriteForCategory(serverIndex: Int, categoryId: String?, folderId: Int?) {
        db.mergedSeriesDao().setFavoriteForCategory(serverIndex, categoryId, folderId)
    }

    fun getHiddenMergedSeries(): Flow<List<MergedSeriesEntity>> = db.mergedSeriesDao().getHidden()
    // Chunked for the same reason as bulkHideChannels.
    suspend fun bulkHideMergedSeries(serverIndex: Int, seriesIds: List<Int>) {
        seriesIds.chunked(500).forEach { db.mergedSeriesDao().bulkSetHidden(serverIndex, it) }
    }
    suspend fun unhideMergedSeries(serverIndex: Int, seriesId: Int) =
        db.mergedSeriesDao().setUnhidden(serverIndex, seriesId)

    /** Merged-series equivalent of fetchSeriesInfo — fetches season/episode data from the
     * SPECIFIC server this series belongs to, never cached (see MergedSeriesEntity kdoc). */
    suspend fun fetchMergedSeriesInfo(serverIndex: Int, seriesId: Int): Resource<SeriesInfo> {
        val server = allConfiguredServers().firstOrNull { it.serverIndex == serverIndex }
            ?: return Resource.Error("Server no longer configured")
        val b = XtreamUrlBuilder(server.serverUrl, server.username, server.password)
        return safeApiCall {
            val response = api.getSeriesInfo(b.apiUrl(), server.username, server.password, seriesId = seriesId)
            if (!response.isSuccessful) throw Exception("Server returned ${response.code()}")
            response.body() ?: throw Exception("Empty response")
        }
    }

    /** Same per-server-credentialed URL-building precedent as getMergedVodStreamUrl. */
    suspend fun getMergedSeriesEpisodeUrl(serverIndex: Int, episodeId: String, containerExtension: String): String {
        val server = allConfiguredServers().firstOrNull { it.serverIndex == serverIndex }
            ?: throw Exception("Server no longer configured")
        return XtreamUrlBuilder(server.serverUrl, server.username, server.password).seriesStreamUrl(episodeId, containerExtension)
    }

    fun getMergedServerSummaries(): Flow<List<MergedServerSummary>> =
        db.mergedChannelDao().getServerSummaries().combine(prefs.enabledExtraServerIndices) { rows, enabled ->
            rows.filter { it.serverIndex == -1 || it.serverIndex in enabled }
        }

    fun getMergedCategorySummaries(serverIndex: Int): Flow<List<MergedCategorySummary>> =
        db.mergedChannelDao().getCategorySummaries(serverIndex).kidsSafe({ it.categoryName })

    fun getMergedChannelsByCategory(serverIndex: Int, categoryId: String?): Flow<List<MergedChannelEntity>> =
        db.mergedChannelDao().getByServerAndCategory(serverIndex, categoryId)

    suspend fun getMergedChannelByIndexAndId(serverIndex: Int, streamId: Int): MergedChannelEntity? =
        db.mergedChannelDao().getByIndexAndId(serverIndex, streamId)

    fun searchMergedChannels(query: String): Flow<List<MergedChannelEntity>> =
        db.mergedChannelDao().search(ftsQuery(query)).kidsSafe({ it.name }, { it.categoryName })

    /** [searchMergedChannels] over [servers] only, at most [limit]. Empty [servers] finds nothing. */
    suspend fun searchMergedChannelsOn(query: String, servers: Collection<Int>, limit: Int): List<MergedChannelEntity> =
        if (servers.isEmpty()) emptyList() else db.mergedChannelDao().searchOn(ftsQuery(query), servers.toList(), limit)

    fun getHiddenMergedChannels(): Flow<List<MergedChannelEntity>> = db.mergedChannelDao().getHidden()
    // Chunked for the same reason as bulkHideChannels.
    suspend fun bulkHideMergedChannels(serverIndex: Int, streamIds: List<Int>) {
        streamIds.chunked(500).forEach { db.mergedChannelDao().bulkSetHidden(serverIndex, it) }
    }
    suspend fun unhideMergedChannel(serverIndex: Int, streamId: Int) =
        db.mergedChannelDao().unhide(serverIndex, streamId)

    suspend fun bulkSetMergedChannelManualGenre(serverIndex: Int, streamIds: List<Int>, genre: String?) {
        streamIds.chunked(500).forEach { db.mergedChannelDao().bulkSetManualGenre(serverIndex, it, genre) }
    }

    // Merged-channel favorites/folders — separate from the primary provider's Favorites tab
    // (see MergedChannelEntity kdoc), but reusing the same FavoriteFolderEntity rows so folder
    // names are one shared list rather than two parallel systems.
    /** Now/next guide line for a merged channel, fetched from that channel's OWN server via
     * get_short_epg — kept out of the epg_entries table entirely (it's keyed by the primary
     * server's streamIds, which merged channels would collide with) and returned as ready-made
     * display text instead, matching the "NOW: X (12m)  •  NEXT: Y" format the primary channel
     * list builds in HomeViewModel.publishEpgDisplay. Null when the server has no guide data. */
    suspend fun fetchMergedShortEpgText(serverIndex: Int, streamId: Int): String? {
        return try {
            val server = allConfiguredServers().firstOrNull { it.serverIndex == serverIndex } ?: return null
            val b = XtreamUrlBuilder(server.serverUrl, server.username, server.password)
            val response = api.getShortEpg(b.apiUrl(), server.username, server.password, streamId = streamId)
            if (!response.isSuccessful) return null
            val listings = response.body()?.epgListings ?: return null
            val now = listings.firstOrNull() ?: return null
            val next = listings.drop(1).firstOrNull()
            val nowSecs = System.currentTimeMillis() / 1000
            val minutesLeft = ((now.stopTimestamp - nowSecs) / 60).coerceAtLeast(0)
            val timeStr = if (minutesLeft > 0) " (${minutesLeft}m)" else ""
            val nowTitle = decodeBase64(now.title)
            if (next != null) "NOW: $nowTitle$timeStr  •  NEXT: ${decodeBase64(next.title)}"
            else "NOW: $nowTitle$timeStr"
        } catch (_: Exception) {
            null
        }
    }

    data class MergedEpgNowNext(
        val nowTitle: String,
        val nowStartMs: Long,
        val nowStopMs: Long,
        val nextTitle: String?
    )

    /** Same server lookup + get_short_epg call as fetchMergedShortEpgText, but returns the raw
     * now/next timing instead of a pre-formatted string — needed so PlayerActivity's live OSD
     * can compute a real progress bar for a merged channel the same way it already does for
     * primary channels, instead of only ever showing static list-row text. Also kept out of the
     * epg_entries table for the same reason as fetchMergedShortEpgText (bare-streamId collision
     * risk across servers). */
    suspend fun fetchMergedEpgNowNext(serverIndex: Int, streamId: Int): MergedEpgNowNext? {
        return try {
            // A corrected channel (EPG Health): Now/Next from its corrected listings, not the provider's short guide.
            if (hasEpgGuideCorrection(serverIndex, streamId)) {
                val nowMs = System.currentTimeMillis()
                val rows = db.epgDao().getProgramsBetween(listOf(streamId), serverIndex, nowMs, nowMs + 24 * 3_600_000L)
                val now = rows.firstOrNull { it.startTimestamp * 1000L <= nowMs } ?: return null
                val next = rows.firstOrNull { it.startTimestamp > now.startTimestamp }
                return MergedEpgNowNext(now.title, now.startTimestamp * 1000L, now.stopTimestamp * 1000L, next?.title)
            }
            val server = allConfiguredServers().firstOrNull { it.serverIndex == serverIndex } ?: return null
            val b = XtreamUrlBuilder(server.serverUrl, server.username, server.password)
            val response = api.getShortEpg(b.apiUrl(), server.username, server.password, streamId = streamId)
            if (!response.isSuccessful) return null
            val listings = response.body()?.epgListings ?: return null
            val now = listings.firstOrNull() ?: return null
            val next = listings.drop(1).firstOrNull()
            MergedEpgNowNext(
                nowTitle = decodeBase64(now.title),
                nowStartMs = now.startTimestamp * 1000L,
                nowStopMs = now.stopTimestamp * 1000L,
                nextTitle = next?.let { decodeBase64(it.title) }
            )
        } catch (_: Exception) {
            null
        }
    }

    /** Full-timeline EPG for one merged/secondary-provider channel — the multi-listing sibling
     * of fetchMergedShortEpgText/fetchMergedEpgNowNext, which only ever kept the first 1-2
     * listings and never persisted anything. This maps every listing get_short_epg returns
     * (not just now/next) into real EpgEntity rows stamped with this server's serverIndex, so
     * merged-provider channels can appear in the Guide tab's timeline the same way primary
     * channels do. Still only a few hours to ~1 day deep (whatever the panel's short-epg page
     * returns) — not the multi-day depth XMLTV gives, hence fetchXmltvEpgForMergedServer below
     * as the primary/deeper mechanism, with this as a fallback for channels XMLTV didn't cover. */
    suspend fun fetchMergedEpg(serverIndex: Int, streamId: Int): List<EpgEntity> {
        return try {
            // Corrected (EPG Health): its old mapping isn't written next to the corrected listings.
            if (hasEpgGuideCorrection(serverIndex, streamId)) return emptyList()
            val server = allConfiguredServers().firstOrNull { it.serverIndex == serverIndex } ?: return emptyList()
            val b = XtreamUrlBuilder(server.serverUrl, server.username, server.password)
            val response = api.getShortEpg(b.apiUrl(), server.username, server.password, streamId = streamId)
            if (!response.isSuccessful) return emptyList()
            val listings = response.body()?.epgListings ?: return emptyList()
            val entities = listings.map {
                EpgEntity(
                    serverIndex = serverIndex,
                    id = it.id,
                    streamId = streamId,
                    title = decodeBase64(it.title),
                    description = decodeBase64(it.description),
                    startTimestamp = it.startTimestamp,
                    stopTimestamp = it.stopTimestamp,
                    nowPlaying = it.nowPlaying,
                    hasArchive = it.hasArchive
                )
            }
            val beforeSnapshot = snapshotFavoriteEpg(serverIndex, listOf(streamId))
            // Rechecked under the slot's lock: a correction applied while this was downloading wins.
            val written = xmltvGuideWriter.locked(serverIndex) {
                if (hasEpgGuideCorrection(serverIndex, streamId)) false else { db.epgDao().upsertEpg(entities); true }
            }
            if (!written) return emptyList()
            recordFavoriteEpgDiffs(serverIndex, beforeSnapshot)
            entities
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Bulk XMLTV fetch for one merged/secondary server. The feed is downloaded and matched
     * before anything is deleted, and the delete plus insert commit together. A failed, empty,
     * or unmatched feed leaves this server's existing guide in place. Cancellation propagates.
     * Any other failure returns 0. Shared and [again] as in [fetchXmltvEpg]. */
    suspend fun fetchXmltvEpgForMergedServer(serverIndex: Int, again: Boolean = false): Int {
        val server = allConfiguredServers().firstOrNull { it.serverIndex == serverIndex }
        if (again || server == null) return loadMergedGuide(serverIndex)
        val key = listOf(server.serverIndex, server.serverUrl, server.username, server.epgUrl).joinToString("\u0000")
        return guideDownloads.of(key) { loadMergedGuide(serverIndex) }
    }

    private suspend fun loadMergedGuide(serverIndex: Int): Int = withContext(Dispatchers.IO) {
        val tag = "MergedXmltv"
        try {
            val server = allConfiguredServers().firstOrNull { it.serverIndex == serverIndex } ?: run {
                android.util.Log.w(tag, "serverIndex=$serverIndex: not in allConfiguredServers (disabled or removed)")
                return@withContext 0
            }
            if (server.serverUrl.isBlank()) {
                android.util.Log.w(tag, "serverIndex=$serverIndex (${server.nickname}): blank serverUrl")
                return@withContext 0
            }
            val ownEpg = server.epgUrl.takeIf { it.isNotBlank() }?.let(com.iptvapp.AppConstants::currentEpgUrl)
            val backupUrl = com.iptvapp.AppConstants.DEFAULT_US_EPG_URL
            val slot = mergedEpgSources(server)
            val sources = slot.map { it.url }
            val merged = db.mergedChannelDao().getAllForServer(serverIndex)
            if (merged.isEmpty()) {
                android.util.Log.w(tag, "serverIndex=$serverIndex (${server.nickname}): no cached merged_channels rows for this server — channels haven't been refreshed yet")
                return@withContext 0
            }
            val channels = merged.map { XmltvLocalChannel(it.streamId, it.name, it.epgChannelId) }
            val favoriteIds = merged.filter { it.isFavorite }.map { it.streamId }
            val identity = "${server.serverUrl}\u0000${server.username}"
            var beforeSnapshot = emptyMap<Int, List<EpgEntity>>()
            val repair = epgRepairContext(serverIndex, slot)
            xmltvEpgRefresh.loadMerged(
                serverIndex = serverIndex,
                sources = sources,
                backupUrl = backupUrl,
                backupIsPartial = ownEpg != backupUrl,
                channels = channels,
                fetch = { url ->
                    val parsed = XmltvFetcher.fetch(url)
                    android.util.Log.d(tag, "serverIndex=$serverIndex (${server.nickname}): source ${com.iptvapp.util.LogSanitizer.redactCredentials(url)} returned ${parsed.first.size} channels, ${parsed.second.size} programs")
                    parsed
                },
                stillCurrent = {
                    val now = allConfiguredServers().firstOrNull { it.serverIndex == serverIndex }
                    now != null && "${now.serverUrl}\u0000${now.username}" == identity
                },
                onBeforeCommit = { beforeSnapshot = snapshotFavoriteEpg(serverIndex, favoriteIds) },
                onCommitted = { recordFavoriteEpgDiffs(serverIndex, beforeSnapshot) },
                rulesAfterTicket = { epgRules(serverIndex, repair.salt) },
                onSource = repair.record
            ).also { forgetUnusedEpgSources(serverIndex, slot, repair.salt) }
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.e(tag, "serverIndex=$serverIndex: failed", e)
            0
        }
    }


    // Merged-channel browsing reads below drop a disabled provider's rows (kept in the table on
    // purpose so its favorites survive re-enabling), live, so disabling one in Settings takes it
    // out of Favorites, Providers and the recordings picker straight away.
    private fun Flow<List<MergedChannelEntity>>.enabledOnly(): Flow<List<MergedChannelEntity>> =
        combine(prefs.enabledExtraServerIndices) { rows, enabled ->
            // serverIndex -1 = the primary provider's own rows (e.g. favorited from the Providers tab).
            rows.filter { it.serverIndex == -1 || it.serverIndex in enabled }
        }

    fun getMergedAllFavorites(): Flow<List<MergedChannelEntity>> =
        db.mergedChannelDao().getAllFavorites().enabledOnly()
    // Movies/Series equivalents — aggregate favorites across EVERY configured secondary
    // provider, backing the "★ Favorites" entry at the top of the Providers tab's server
    // picker (see HomeViewModel.selectMergedVodAllFavoritesAcrossServers/
    // selectMergedSeriesAllFavoritesAcrossServers).
    fun getMergedVodAllFavorites(): Flow<List<MergedVodEntity>> = db.mergedVodDao().getAllFavorites()
    fun getMergedSeriesAllFavorites(): Flow<List<MergedSeriesEntity>> = db.mergedSeriesDao().getAllFavorites()
    fun getMergedFavoritesInFolder(folderId: Int): Flow<List<MergedChannelEntity>> =
        db.mergedChannelDao().getFavoritesInFolder(folderId).enabledOnly()
    fun getMergedUnfiledFavorites(): Flow<List<MergedChannelEntity>> =
        db.mergedChannelDao().getUnfiledFavorites().enabledOnly()
    fun getMergedFavoriteCountsByFolder(): Flow<List<com.iptvapp.data.local.dao.FavoriteFolderCount>> =
        db.mergedChannelDao().getFavoriteCountsByFolder()
    suspend fun setMergedChannelFavorite(serverIndex: Int, streamId: Int, favorite: Boolean) =
        db.mergedChannelDao().setFavorite(serverIndex, streamId, favorite)
    suspend fun setMergedChannelFolder(serverIndex: Int, streamId: Int, folderId: Int?) =
        db.mergedChannelDao().setFavoriteFolder(serverIndex, streamId, folderId)

    /** Bulk favorite/unfavorite for merged channels, keyed by the same "$serverIndex:$streamId"
     * composite string used throughout the merged-channel UI layer. No dedicated bulk SQL query
     * (unlike ChannelDao.bulkSetFavorite's single-column IN) since the composite key can't be
     * expressed that way without a join table — a plain loop is fine at bulk-select's scale
     * (dozens of rows, not thousands). */
    suspend fun bulkSetMergedChannelFavorite(keys: Collection<String>, favorite: Boolean) {
        keys.forEach { key ->
            val (serverIndex, streamId) = key.split(":", limit = 2).let { it[0].toInt() to it[1].toInt() }
            db.mergedChannelDao().setFavorite(serverIndex, streamId, favorite)
            android.util.Log.d("BulkRemoveDebug", "setFavorite(serverIndex=$serverIndex, streamId=$streamId, favorite=$favorite) executed")
        }
    }

    /** Builds a playback URL using the specific server a merged channel came from, not
     * whatever's currently the primary/active server. Uses "ts" rather than "m3u8" — confirmed
     * against a real provider that some Xtream panels ignore the requested extension entirely
     * and always serve raw MPEG-TS bytes regardless (curl against a ".m3u8" URL here returned
     * HTTP 200 with Content-Type video/mp2t, i.e. actual TS video data, not an HLS playlist).
     * ExoPlayer picks its parser from the URL's extension, so requesting ".m3u8" against a
     * server that responds with raw TS makes it try to parse binary video as a text playlist —
     * ERROR_CODE_PARSING_MANIFEST_MALFORMED, endless retries, channel never plays. ".ts" makes
     * ExoPlayer use the TS extractor directly, matching what these servers actually send. */
    suspend fun getMergedLiveStreamUrl(serverIndex: Int, streamId: Int): String {
        val server = allConfiguredServers().firstOrNull { it.serverIndex == serverIndex }
            ?: throw Exception("Server no longer configured")
        if (server.type == "m3u") {
            return db.mergedChannelDao().getByIndexAndId(serverIndex, streamId)?.streamUrl
                ?: throw Exception("Channel has no stored URL")
        }
        return XtreamUrlBuilder(server.serverUrl, server.username, server.password).liveStreamUrl(streamId, "ts")
    }

    /**
     * Live-stream URLs for many channels on ONE provider, resolving that provider's credentials
     * a single time.
     *
     * getLiveStreamUrl/getMergedLiveStreamUrl each re-read the configured servers (and so the
     * preferences store) per call, which is unnoticeable for one channel and wasteful for a
     * couple of hundred — which is exactly what building a cast's channel pack does.
     *
     * Returns a streamId -> URL map; ids whose URL cannot be built are simply absent.
     */
    suspend fun buildLiveStreamUrls(serverIndex: Int, streamIds: List<Int>): Map<Int, String> =
        withContext(Dispatchers.IO) {
            if (streamIds.isEmpty()) return@withContext emptyMap()
            val server = allConfiguredServers().firstOrNull { it.serverIndex == serverIndex }
                ?: return@withContext emptyMap()
            if (server.type == "m3u") {
                return@withContext db.mergedChannelDao().getByServerAndIds(serverIndex, streamIds)
                    .mapNotNull { ch -> ch.streamUrl?.let { ch.streamId to it } }
                    .toMap()
            }
            // The primary provider honours the user's preferred container; merged providers are
            // .ts everywhere else in this class, so match that rather than inventing a third rule.
            val format = if (serverIndex == -1) prefs.preferredFormat.first() else "ts"
            val b = XtreamUrlBuilder(server.serverUrl, server.username, server.password)
            streamIds.associateWith { b.liveStreamUrl(it, format) }
        }

    /**
     * Bulk version of [findFailoverChannel], for when a whole set of channels has to be
     * re-pointed at another provider at once — building the channel pack that goes with a cast,
     * for instance.
     *
     * Calling findFailoverChannel once per name would rescan every other provider's entire
     * catalogue each time; these catalogues run to tens of thousands of rows, so forty channels
     * would mean forty full scans. This scans once, indexes by normalized name, and then answers
     * each name from the map.
     *
     * Returns normalized-name -> (serverIndex, streamId, name), keeping the FIRST match for each
     * name so provider order decides ties, exactly as the single-channel version does when it
     * has no reliability history to rank by.
     */
    suspend fun findFailoverChannels(
        names: List<String>,
        excludeServerIndex: Int
    ): Map<String, Triple<Int, Int, String>> = withContext(Dispatchers.IO) {
        val wanted = names.mapNotNull { n ->
            com.iptvapp.util.ChannelNameMatcher.normalize(n).takeIf { it.isNotEmpty() }
        }.toSet()
        if (wanted.isEmpty()) return@withContext emptyMap()

        val out = mutableMapOf<String, Triple<Int, Int, String>>()
        for (server in allConfiguredServers().filter { it.serverIndex != excludeServerIndex }) {
            val candidates = if (server.serverIndex == -1) {
                db.channelDao().getAllChannels().first().map { Triple(-1, it.streamId, it.name) }
            } else {
                db.mergedChannelDao().getAllForServer(server.serverIndex)
                    .map { Triple(it.serverIndex, it.streamId, it.name) }
            }
            for (c in candidates) {
                val n = com.iptvapp.util.ChannelNameMatcher.normalize(c.third)
                if (n.isEmpty() || n !in wanted) continue
                if (n !in out) out[n] = c
            }
            if (out.size == wanted.size) break     // every name placed; no point scanning further
        }
        out
    }

    /** Live-playback failover match, found by com.iptvapp.util.ChannelNameMatcher's normalized-
     * name comparison — see its kdoc for why name comparison is the only cross-provider signal
     * available at all (no shared per-channel ID exists across different Xtream panels). Excludes
     * excludeServerIndex (the channel that just failed) so it never "fails over" back to the same
     * dead provider.
     *
     * Collects every name match across all other configured servers and ranks them by FeedScore.
     * @return (serverIndex, streamId, name) of the best match, or null if no other provider has it. */
    suspend fun findFailoverChannel(
        name: String,
        excludeServerIndex: Int,
        protectRecordings: Boolean = false,
        /** Copies that were just left because they failed too. */
        tried: Set<Pair<Int, Int>> = emptySet(),
    ): Triple<Int, Int, String>? {
        val servers = allConfiguredServers().filter { it.serverIndex != excludeServerIndex }
        val primaryMatches = mutableListOf<Triple<Int, Int, String>>()
        val mergedMatches = mutableListOf<Triple<Int, Int, String>>()
        for (server in servers) {
            val candidates = if (server.serverIndex == -1) {
                db.channelDao().getAllChannels().first().map { Triple(-1, it.streamId, it.name) }
            } else {
                db.mergedChannelDao().getAllForServer(server.serverIndex).map { Triple(it.serverIndex, it.streamId, it.name) }
            }
            val hits = candidates.filter { sameChannel(it.third, name) }
            if (server.serverIndex == -1) primaryMatches += hits else mergedMatches += hits
        }
        // Feed scores now cover every provider, so a merged copy with a clean record can beat a
        // flaky primary one. With no history anywhere, every copy ties and config order wins.
        val ranked = rankFeeds((primaryMatches + mergedMatches).filter { (it.first to it.second) !in tried })
        // Automatic failover skips accounts busy recording or at their limit (BackupCapacity).
        val pick = if (!protectRecordings) ranked.firstOrNull()
            else firstAllowed(ranked, excludeServerIndex)
        return pick?.let { Triple(it.serverIndex, it.streamId, it.name) }
    }

    /**
     * Copies of one channel across providers. A name in a script ChannelNameMatcher drops entirely
     * (Chinese, Arabic...) normalises to nothing and would match nothing, not even itself, so an
     * exact name counts too.
     */
    private fun sameChannel(a: String, b: String): Boolean =
        com.iptvapp.util.ChannelNameMatcher.matches(a, b) || (a.isNotBlank() && a.trim().equals(b.trim(), ignoreCase = true))

    /** One provider's copy of a channel, with its [com.iptvapp.util.FeedScore]. */
    data class RankedFeed(
        val serverIndex: Int,
        val streamId: Int,
        val name: String,
        val score: Int,
        val providerName: String,
        /** The history behind [score], or null for a copy never played. */
        val stats: com.iptvapp.data.local.entities.FeedStatsEntity? = null,
    )

    /** Best first. Ties keep the order given, which is primary then extra providers in config order. */
    private suspend fun rankFeeds(candidates: List<Triple<Int, Int, String>>): List<RankedFeed> {
        if (candidates.isEmpty()) return emptyList()
        val now = System.currentTimeMillis()
        val names = allConfiguredServers().associate { it.serverIndex to it.nickname }
        val rows = feedRows(candidates.map { it.first to it.second })
        return candidates.map { (server, id, name) ->
            val row = rows[server to id]
            RankedFeed(server, id, name, com.iptvapp.util.FeedScore.score(row, now), names[server].orEmpty(), row)
        }.sortedByDescending { it.score }
    }

    /**
     * Feed history for each (serverIndex, streamId) copy that has any. Queried in chunks, since a broad search can hold more ids than SQLite
     * allows in one IN list.
     */
    private suspend fun feedRows(keys: Collection<Pair<Int, Int>>): Map<Pair<Int, Int>, com.iptvapp.data.local.entities.FeedStatsEntity> =
        withContext(Dispatchers.IO) {
            val profile = prefs.activeProfileId.first()
            val out = HashMap<Pair<Int, Int>, com.iptvapp.data.local.entities.FeedStatsEntity>()
            keys.groupBy({ it.first }, { it.second }).forEach { (server, ids) ->
                ids.distinct().chunked(500).forEach { chunk ->
                    db.feedStatsDao().getForServer(profile, server, chunk).forEach { out[it.serverIndex to it.streamId] = it }
                }
            }
            out
        }

    /** This source has a good record of its own lately (FeedScore.proven). */
    suspend fun provenFeed(serverIndex: Int, streamId: Int): Boolean =
        com.iptvapp.util.FeedScore.proven(feedRows(listOf(serverIndex to streamId))[serverIndex to streamId], System.currentTimeMillis())

    /** Feed score per copy, for ranking search results. Copies with no history are left out. */
    suspend fun feedQuality(keys: Collection<Pair<Int, Int>>): Map<Pair<Int, Int>, com.iptvapp.data.search.SearchHit.Feed> {
        val now = System.currentTimeMillis()
        return feedRows(keys).mapValues { (_, row) ->
            com.iptvapp.data.search.SearchHit.Feed(com.iptvapp.util.FeedScore.score(row, now), rated = true)
        }
    }

    /** The catalog name of one provider's copy, without any display decoration. */
    suspend fun feedCatalogName(serverIndex: Int, streamId: Int): String? = withContext(Dispatchers.IO) {
        if (streamId < 0) return@withContext null
        if (serverIndex == -1) db.channelDao().getChannelById(streamId)?.name
        else db.mergedChannelDao().getByIndexAndId(serverIndex, streamId)?.name
    }

    /** The day each profile's records were last tidied up. */
    private val feedStatsPruned = HashMap<String, Long>()

    /** One source's record in [profile] (the one watching, if not said), changed by [change]. Called under feedStatsLock. */
    private suspend fun changeFeed(profile: String?, serverIndex: Int, streamId: Int, change: (com.iptvapp.data.local.entities.FeedStatsEntity) -> com.iptvapp.data.local.entities.FeedStatsEntity) {
        val whose = profile ?: prefs.activeProfileId.first()
        val row = db.feedStatsDao().get(whose, serverIndex, streamId)
            ?: com.iptvapp.data.local.entities.FeedStatsEntity(serverIndex, streamId, profileId = whose)
        db.feedStatsDao().upsert(change(row))
        val now = System.currentTimeMillis()
        if (feedStatsPruned.put(whose, now / 86_400_000L) != now / 86_400_000L) {
            db.feedStatsDao().prune(whose, now - com.iptvapp.util.FeedScore.KEEP_MS, com.iptvapp.util.FeedScore.KEEP_ROWS)
        }
    }

    suspend fun forgetFeedScores(profileId: String) = feedStatsLock.withLock { db.feedStatsDao().deleteProfile(profileId) }

    /**
     * A channel start on one provider's copy. [tuneMs] is open to first picture. [profile] is who
     * was watching when it began. [log] false: a start in Home's small player, which Watch stats
     * doesn't count.
     */
    suspend fun recordFeedStart(serverIndex: Int, streamId: Int, played: Boolean, tuneMs: Long, profile: String? = null, log: Boolean = true) = withContext(Dispatchers.IO) {
        if (streamId < 0) return@withContext
        feedStatsLock.withLock {
            changeFeed(profile, serverIndex, streamId) { com.iptvapp.util.FeedScore.afterStart(it, played, tuneMs, System.currentTimeMillis()) }
            if (log) logWatch(serverIndex, streamId) { it.copy(starts = it.starts + 1, failures = it.failures + if (played) 0 else 1) }
        }
    }

    private var watchLogPrunedDay: String? = null

    /** Today's watch_log row for one copy, changed by [change]. Called under feedStatsLock. */
    private suspend fun logWatch(serverIndex: Int, streamId: Int, change: (com.iptvapp.data.local.entities.WatchLogEntity) -> com.iptvapp.data.local.entities.WatchLogEntity) {
        try {
            val today = com.iptvapp.util.WatchStats.day(System.currentTimeMillis())
            if (watchLogPrunedDay != today) {
                db.watchLogDao().pruneBefore(com.iptvapp.util.WatchStats.day(System.currentTimeMillis() - 400L * 86_400_000L))
                watchLogPrunedDay = today
            }
            val row = db.watchLogDao().get(today, serverIndex, streamId)
                ?: com.iptvapp.data.local.entities.WatchLogEntity(today, serverIndex, streamId)
            val name = feedCatalogName(serverIndex, streamId) ?: row.name
            db.watchLogDao().upsert(change(row).copy(name = name))
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: Exception) {
            // Stats are a nicety; the feed record above is what playback relies on.
            android.util.Log.w("XtreamRepository", "watch log failed: ${e.javaClass.simpleName}")
        }
    }

    /** One provider's copy played and then failed for good. */
    suspend fun recordFeedLost(serverIndex: Int, streamId: Int, profile: String? = null) = withContext(Dispatchers.IO) {
        if (streamId < 0) return@withContext
        feedStatsLock.withLock {
            changeFeed(profile, serverIndex, streamId) { com.iptvapp.util.FeedScore.afterLost(it, System.currentTimeMillis()) }
            logWatch(serverIndex, streamId) { it.copy(failures = it.failures + 1) }
        }
    }

    /** [minutes] watched on one provider's copy, with [stalls] rebuffers in them. */
    suspend fun recordFeedWatching(serverIndex: Int, streamId: Int, minutes: Float, stalls: Int, profile: String? = null) = withContext(Dispatchers.IO) {
        if (streamId < 0 || minutes <= 0f) return@withContext
        feedStatsLock.withLock {
            changeFeed(profile, serverIndex, streamId) { com.iptvapp.util.FeedScore.afterWatching(it, minutes, stalls, System.currentTimeMillis()) }
            logWatch(serverIndex, streamId) { it.copy(minutes = it.minutes + minutes, stalls = it.stalls + stalls) }
        }
    }

    /**
     * The best other copy of [name] for a channel that keeps stalling: any provider, including
     * another copy on the current one, but never the copy playing now or one in [tried].
     * Null when nothing else exists or every other copy has a record worse than [MIN_BACKUP_SCORE],
     * since swapping one bad feed for another only adds an interruption.
     * [failed]: this copy doesn't stall, it is dead. Then its provider may be too, so another
     * provider's copy goes first unless this one's other copy is clearly better; and with
     * [anyRecord] even a poor one is better than nothing. [notOn]: a provider in trouble as a whole.
     */
    suspend fun findBackupFeed(
        name: String,
        currentServerIndex: Int,
        currentStreamId: Int,
        tried: Set<Pair<Int, Int>>,
        failed: Boolean = false,
        anyRecord: Boolean = false,
        notOn: Int? = null,
    ): RankedFeed? = withContext(Dispatchers.IO) {
        val candidates = mutableListOf<Triple<Int, Int, String>>()
        for (server in allConfiguredServers()) {
            if (server.serverIndex == notOn) continue
            val rows = if (server.serverIndex == -1) {
                db.channelDao().getAllChannels().first().filter { !it.isHidden }.map { Triple(-1, it.streamId, it.name) }
            } else {
                db.mergedChannelDao().getAllForServer(server.serverIndex).filter { !it.isHidden }.map { Triple(it.serverIndex, it.streamId, it.name) }
            }
            candidates += rows.filter {
                (it.first to it.second) != (currentServerIndex to currentStreamId) &&
                    (it.first to it.second) !in tried &&
                    sameChannel(it.third, name)
            }
        }
        val ranked = rankFeeds(candidates).filter { anyRecord || it.score >= MIN_BACKUP_SCORE }
        firstAllowed(
            if (!failed) ranked else ranked.sortedByDescending { it.score - if (it.serverIndex == currentServerIndex) SAME_PROVIDER_COSTS else 0 },
            currentServerIndex,
        )
    }

    /** The best copy whose account can take it, asking each account at most once. */
    private suspend fun firstAllowed(ranked: List<RankedFeed>, from: Int): RankedFeed? {
        val asked = HashMap<Int, Boolean>()
        for (feed in ranked) {
            val ok = asked[feed.serverIndex] ?: backupTargetAllowed(feed.serverIndex, from).also { asked[feed.serverIndex] = it }
            if (ok) return feed
        }
        return null
    }

    /**
     * Channel names and guide ids for Smart Channel grouping. Stream addresses are not copied
     * into the result. This reads the catalog already stored on the device.
     */
    suspend fun smartChannelSources(): List<com.iptvapp.util.SmartChannels.Source> = withContext(Dispatchers.IO) {
        val out = ArrayList<com.iptvapp.util.SmartChannels.Source>()
        for (server in allConfiguredServers()) {
            if (server.serverIndex == -1) {
                db.channelDao().getAllChannels().first().forEach { row ->
                    if (row.isHidden) return@forEach
                    out += com.iptvapp.util.SmartChannels.Source(
                        -1, row.streamId, row.name, row.epgChannelId.orEmpty(), "",
                    )
                }
            } else {
                db.mergedChannelDao().getAllForServer(server.serverIndex).forEach { row ->
                    if (row.isHidden) return@forEach
                    out += com.iptvapp.util.SmartChannels.Source(
                        row.serverIndex, row.streamId, row.name, row.epgChannelId.orEmpty(), row.categoryName.orEmpty(),
                    )
                }
            }
        }
        out
    }

    /** One catalog row for a membership check. Null when that stream id is gone. No stream address. */
    suspend fun smartSource(serverIndex: Int, streamId: Int): com.iptvapp.util.SmartChannels.Source? =
        withContext(Dispatchers.IO) {
            if (streamId < 0) return@withContext null
            if (serverIndex == -1) {
                val row = db.channelDao().getChannelById(streamId) ?: return@withContext null
                if (row.isHidden) return@withContext null
                com.iptvapp.util.SmartChannels.Source(-1, row.streamId, row.name, row.epgChannelId.orEmpty(), "")
            } else {
                val row = db.mergedChannelDao().getByIndexAndId(serverIndex, streamId) ?: return@withContext null
                if (row.isHidden) return@withContext null
                com.iptvapp.util.SmartChannels.Source(
                    row.serverIndex, row.streamId, row.name, row.epgChannelId.orEmpty(), row.categoryName.orEmpty(),
                )
            }
        }

    /** Every copy of [name] on every provider, best first, for the All Sources list. */
    suspend fun channelSources(name: String): List<RankedFeed> = withContext(Dispatchers.IO) {
        val candidates = mutableListOf<Triple<Int, Int, String>>()
        for (server in allConfiguredServers()) {
            val rows = if (server.serverIndex == -1) {
                db.channelDao().getAllChannels().first().filter { !it.isHidden }.map { Triple(-1, it.streamId, it.name) }
            } else {
                db.mergedChannelDao().getAllForServer(server.serverIndex).filter { !it.isHidden }.map { Triple(it.serverIndex, it.streamId, it.name) }
            }
            candidates += rows.filter { sameChannel(it.third, name) }
        }
        rankFeeds(candidates)
    }

    /** One provider's block in Provider Health. */
    data class ProviderDashboardRow(
        val serverIndex: Int,
        val nickname: String,
        /** Null for an M3U playlist, which has no login to test. */
        val reachable: Boolean?,
        val responseMs: Long?,
        val error: String?,
        val feeds: com.iptvapp.util.ProviderDashboard.FeedSummary,
        val catalogRefreshedAt: Long,
        val guideEndsAt: Long?,
    )

    /**
     * Every provider, checked live and summed from its feed scores, in config order. [probe] false
     * skips the live check (reachable stays null): only what playback already recorded.
     */
    suspend fun providerDashboard(probe: Boolean = true): List<ProviderDashboardRow> = coroutineScope {
        val now = System.currentTimeMillis()
        val reach = async { if (probe) checkAllProviderHealth().associateBy { it.serverIndex } else emptyMap() }
        val primaryFetched = prefs.lastChannelsFetchTime.first()
        val rows = allConfiguredServers().map { server ->
            val feeds = withContext(Dispatchers.IO) {
                com.iptvapp.util.ProviderDashboard.summarize(db.feedStatsDao().getAllForServer(prefs.activeProfileId.first(), server.serverIndex), now)
            }
            val refreshed = if (server.serverIndex == -1) primaryFetched
                else withContext(Dispatchers.IO) { db.mergedChannelDao().lastCachedAt(server.serverIndex) } ?: 0L
            val guide = withContext(Dispatchers.IO) { db.epgDao().guideEndsAt(server.serverIndex) }
            Triple(server, feeds, refreshed to guide)
        }
        val live = reach.await()
        rows.map { (server, feeds, times) ->
            val status = live[server.serverIndex]
            ProviderDashboardRow(
                serverIndex = server.serverIndex,
                nickname = server.nickname,
                reachable = status?.reachable,
                responseMs = status?.responseMs,
                error = status?.error,
                feeds = feeds,
                catalogRefreshedAt = times.first,
                guideEndsAt = times.second,
            )
        }
    }

    companion object {
        /** A group opened again within this isn't asked for again. */
        private const val FOUND_FRESH_MS = 60_000L
        private const val FIND_TIMEOUT_MS = 15_000L
        private const val COUNT_TIMEOUT_MS = 8_000L
        private const val FIND_LIMIT = 50
        private const val PART = 500
        private const val GROUP_FRESH_MS = 30 * 60 * 1000L
        /** How much of a Roost library Movie Channels load by themselves: a TV box keeps and reads it. */
        private const val ROOST_MOVIES_KEPT = 60_000
        private const val ROOST_SERIES_KEPT = 15_000
        private const val ROOST_GROUP_DAY_MS = 24 * 3600_000L

        /**
         * [groups] (id to name) without those another of Roost's providers already has earlier in the list: the same name
         * and, within a twentieth, as many titles. Two logins at one company list the same films twice.
         * A group whose provider or count Roost doesn't tell stays.
         */
        internal fun withoutCopies(groups: List<Pair<String, String>>, source: Map<String, String>, titles: Map<String, Int>): List<Pair<String, String>> {
            val kept = HashMap<String, MutableList<String>>()
            return groups.filter { (id, name) ->
                val from = source[id]?.ifEmpty { null }; val count = titles[id]
                if (from == null || count == null) return@filter true
                val same = kept.getOrPut(name.trim().uppercase().replace(Regex("\\s+"), " ")) { ArrayList() }
                val copy = same.any { other -> source[other] != from && kotlin.math.abs(titles.getValue(other) - count) * 20 <= maxOf(titles.getValue(other), count) }
                if (!copy) same += id
                !copy
            }
        }

        /** Whether the extra providers' movies and series should download now. */
        fun extraCatalogDue(now: Long, lastSuccess: Long, lastAttempt: Long, missing: Boolean): Boolean {
            val day = 24 * 60 * 60 * 1000L
            // A clock set back makes the stamps "future": treat those as due.
            if (lastSuccess > now || now - lastSuccess >= day) return lastAttempt > now || now - lastAttempt >= 30 * 60 * 1000L
            return missing && (lastAttempt > now || now - lastAttempt >= 30 * 60 * 1000L)
        }

        /** A provider's failure in a few words, never with a URL or login in it. */
        fun shortReason(error: String): String = when {
            error == "Timed out" -> "timed out"
            Regex("""^Server returned \d{3}$""").matches(error) -> error.replaceFirst("Server", "server")
            error.startsWith("Too many ") -> "list too big for this device"
            else -> "didn't download"
        }

        /** testProviderConnection's note when the account's connections are all in use. */
        const val MAX_CONNECTIONS_PREFIX = "Max connections reached"

        /** Why a channel download stopped part way: the provider was changed meanwhile. */
        const val PROVIDER_CHANGED = "Provider changed, so the old channel download was stopped"

        /** A copy scoring below this has failed or stalled enough that it is not worth moving to. */
        const val MIN_BACKUP_SCORE = 35
        private const val SAME_PROVIDER_COSTS = 20
        /** A backup check waits this long for the panel, then counts as unknown. */
        const val BACKUP_LIMITS_TIMEOUT_MS = 5_000L

        // recordFeedStart and recordFeedWatching read a row and write it back. Reports arrive from
        // separate coroutines (a start and the exit flush can land together), so they take turns.
        private val feedStatsLock = Mutex()
    }
}
