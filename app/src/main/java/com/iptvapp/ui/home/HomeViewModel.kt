package com.iptvapp.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.local.entities.CategoryEntity
import com.iptvapp.data.local.entities.ChannelEntity
import com.iptvapp.data.local.entities.EpgEntity
import com.iptvapp.data.local.entities.SeriesEntity
import com.iptvapp.data.local.entities.VodEntity
import com.iptvapp.data.repository.keptCatalogMessage
import com.iptvapp.data.repository.wasSuperseded
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.ui.guide.GuideRow
import com.iptvapp.ui.player.BandwidthBudgetManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

// Guide top-ups for the channel lists (see HomeViewModel.startEpgLoad): how many channels from the
// top of a list may be fetched, how far ahead a stored guide must reach to count as enough, and
// how long before a channel (or a provider's whole feed) is tried again.
private const val EPG_FETCH_WINDOW = 50
private const val EPG_COVERAGE_AHEAD_SEC = 2 * 60 * 60L
/** How far ahead the channel lists read the guide for "now" and "next" (past EPG_COVERAGE_AHEAD_SEC). */
private const val LIST_GUIDE_MS = 12 * 60 * 60_000L
/** What the guide reads when it opens: what its grid shows, and enough coming shows for the phone's list. */
internal const val GUIDE_BACK_MS = 4 * 60 * 60_000L
internal const val GUIDE_AHEAD_MS = 24 * 60 * 60_000L
private const val EPG_RETRY_AFTER_MS = 30 * 60_000L

private fun EpgEntity.startMs() = if (startTimestamp < 100_000_000_000L) startTimestamp * 1000L else startTimestamp
private fun EpgEntity.stopMs()  = if (stopTimestamp  < 100_000_000_000L) stopTimestamp  * 1000L else stopTimestamp
private fun List<EpgEntity>.nowProgram(): EpgEntity? {
    val now = System.currentTimeMillis()
    return firstOrNull { it.startMs() <= now && it.stopMs() > now }
}
private fun List<EpgEntity>.nextProgram(current: EpgEntity?): EpgEntity? {
    if (current == null) return null
    return firstOrNull { it.startMs() > current.stopMs() }
}

// A TV Movies search result (HomeViewModel.searchMoviesEverywhere): a main-provider movie, or
// another provider's. providerLabel is the main provider's nickname ("Primary" if unset) or the
// other provider's serverNickname. Everything else searches through UniversalSearch.
sealed class GlobalSearchResult {
    abstract val providerLabel: String
    data class Vod(val entity: VodEntity, override val providerLabel: String) : GlobalSearchResult()
    data class MergedVod(val entity: com.iptvapp.data.local.entities.MergedVodEntity) : GlobalSearchResult() {
        override val providerLabel get() = entity.serverNickname
    }
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val repository: XtreamRepository,
    private val prefs: PreferencesManager,
    private val db: IptvDatabase,
    private val smartChannels: com.iptvapp.data.smart.SmartChannelStore,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context
) : ViewModel() {

    private val bandwidthBudgetManager by lazy { BandwidthBudgetManager(db, prefs) }

    /**
     * Anything that reshapes Smart Channel rows: a saved group change, or the preferred-source
     * setting (it picks which copy a group row plays), so lists already open follow both.
     */
    private val smartShapeChanges = kotlinx.coroutines.flow.combine(smartChannels.changes, prefs.smartPreferHealthy) { rev, prefer -> rev to prefer }

    /** Feature A gating: true only when the "Auto-preview movies on focus" Settings toggle is on
     * AND BandwidthBudgetManager says this provider isn't near/over its monthly cap. VOD grid
     * adapters call the url-provider lambda that wraps this (see HomeActivity/TvHomeActivity's
     * adapter construction) before ever resolving a stream URL for a focus-preview. */
    suspend fun shouldAutoPreviewVod(serverIndex: Int): Boolean {
        if (!prefs.vodAutoPreviewEnabled.first()) return false
        if (bandwidthBudgetManager.isNearOrOverBudget(serverIndex)) return false
        return previewHasRoom(serverIndex)
    }

    /** Live-channel focus-preview gating — same shape as shouldAutoPreviewVod, opt-in setting
     * (default off, see PreferencesManager.liveChannelPreviewEnabled's kdoc) plus the same
     * bandwidth-budget check. Channel list adapters call the url-provider lambda that wraps this
     * before ever resolving a live stream URL for LiveChannelPreviewPlayer. */
    suspend fun shouldPreviewLiveChannel(serverIndex: Int): Boolean {
        if (!prefs.liveChannelPreviewEnabled.first()) return false
        if (bandwidthBudgetManager.isNearOrOverBudget(serverIndex)) return false
        return previewHasRoom(serverIndex)
    }

    /**
     * An optional preview needs the normal performance level and a known spare connection on its
     * account, after what this device already holds there (full player or PiP, recordings). The
     * account check is the cached panel answer (a minute old at most), never a probe stream.
     */
    private suspend fun previewHasRoom(serverIndex: Int): Boolean {
        val ok = com.iptvapp.perf.AdaptivePerformance.allowsPreviews() && run {
            val limits = repository.accountLimits(serverIndex)
            // The full player or PiP, live or a movie/episode, counts once.
            val playerHere = prefs.livePlaybackActiveServerIndex.first() == serverIndex ||
                com.iptvapp.perf.AdaptivePerformance.playerStreamServer() == serverIndex
            val local = (if (playerHere) 1 else 0) +
                db.recordingDao().recordingServerIndexesNow().count { it == serverIndex }
            com.iptvapp.perf.PreviewCapacity.allows(limits?.maxConnections, limits?.activeConnections, limits?.isActive, local)
        }
        if (!ok) com.iptvapp.perf.AdaptivePerformance.Counters.previewsSkipped.incrementAndGet()
        return ok
    }

    /** Real playable stream URL for a live channel's focus-preview, or null if preview should be
     * skipped (toggle off, bandwidth budget). Mirrors getVodPreviewUrl/getMergedVodPreviewUrl. */
    suspend fun getLiveChannelPreviewUrl(channel: ChannelEntity): String? {
        if (!shouldPreviewLiveChannel(-1)) return null
        return repository.getLiveStreamUrl(channel.streamId)
    }

    suspend fun getMergedLiveChannelPreviewUrl(channel: com.iptvapp.data.local.entities.MergedChannelEntity): String? {
        if (!shouldPreviewLiveChannel(channel.serverIndex)) return null
        return repository.getMergedLiveStreamUrl(channel.serverIndex, channel.streamId)
    }

    // Plain fields, not StateFlow — this only needs to survive HomeActivity being recreated
    // on rotation (the ViewModel outlives that), not to be observed. HomeActivity reads this
    // once in onCreate to restore what was in the mini player, and writes it in onPause
    // before a rotation-triggered recreation would otherwise reset the mini player to
    // whatever channel was last watched.
    data class MiniPlayerState(
        val url: String, val title: String, val streamId: Int, val isVod: Boolean, val positionMs: Long,
        // -1/-1 means "primary provider channel" (same sentinel convention as everywhere else
        // merged-channel identity is tracked) — a merged channel needs both to resolve back to
        // its folder after a rotation-triggered HomeActivity recreation.
        val serverIndex: Int = -1, val mergedStreamId: Int = -1,
        // False: only shown, not playing (a phone in Cinematic, where nothing starts by itself).
        val wanted: Boolean = true
    )
    /** Where the viewer is on a phone in Cinematic (CinePhoneHome). */
    val phoneState = CinePhoneHome.State()
    var savedMiniPlayerState: MiniPlayerState? = null
    // Listen from the mini player (HomeActivity.startMiniListening) — kept here so a rotation
    // doesn't lose it and restart video under the audio.
    var miniListening = false
    var miniListeningTitle: String? = null

    private val _liveCategories = MutableStateFlow<List<CategoryEntity>>(emptyList())
    val liveCategories: StateFlow<List<CategoryEntity>> = _liveCategories

    private val _channels = MutableStateFlow<List<ChannelEntity>>(emptyList())
    val channels: StateFlow<List<ChannelEntity>> = _channels

    private val _favoriteLiveCategories = MutableStateFlow<List<CategoryEntity>>(emptyList())
    val favoriteLiveCategories: StateFlow<List<CategoryEntity>> = _favoriteLiveCategories

    // Combined Favorites tab: primary-server favorites plus any other configured provider's
    // (Providers/merged-channel) favorites, shown together and auto-classified by genre. Kept as
    // an always-live StateFlow (populated in loadAll(), like liveCategories) rather than a Flow
    // built per-call, so both platforms just collect one ready value instead of each re-deriving
    // the same cold-start timing race that the primary-only genre chips hit before this existed.
    private val _combinedFavorites = MutableStateFlow<List<CombinedFavorite>>(emptyList())
    val combinedFavorites: StateFlow<List<CombinedFavorite>> = _combinedFavorites

    // Interleaves primary + merged favorites by their shared favOrder value (see
    // MergedChannelEntity.favOrder kdoc) instead of the old "primary block, then merged block"
    // concatenation — lets a drag-reorder freely mix channels from any provider into one list.
    private fun mergeByFavOrder(
        primary: List<CombinedFavorite.Primary>,
        merged: List<CombinedFavorite.Merged>
    ): List<CombinedFavorite> = (primary + merged).sortedBy { it.favOrder }

    private val _vodCategories = MutableStateFlow<List<CategoryEntity>>(emptyList())
    val vodCategories: StateFlow<List<CategoryEntity>> = _vodCategories

    // ── Movies and series from Roost, loaded one group at a time (XtreamRepository.openGroup) ──
    private val _seriesGroups = MutableStateFlow<List<CategoryEntity>>(emptyList())
    /** The main provider's series groups, for choosing one; its Series screens otherwise go by genre. */
    val seriesGroups: StateFlow<List<CategoryEntity>> = _seriesGroups
    private val _groupTitles = MutableStateFlow<Map<String, Map<String, Int>>>(emptyMap())
    /** "vod" and "series" to each group's number of titles, where the main provider says so (Roost). */
    val groupTitles: StateFlow<Map<String, Map<String, Int>>> = _groupTitles

    /** Asks Roost for titles that aren't on this device; found ones are stored, so a screen that lists a search shows them by itself. */
    suspend fun findOnRoost(query: String, movies: Boolean = false, series: Boolean = false): XtreamRepository.RoostFound {
        if (query.isBlank() || !repository.canFindOnRoost()) return XtreamRepository.RoostFound()
        // Not at every letter.
        kotlinx.coroutines.delay(500)
        return repository.findOnRoost(query, movies, series)
    }

    private val _loadsByGroup = MutableStateFlow(false)
    val loadsByGroup: StateFlow<Boolean> = _loadsByGroup
    private var openMovieGroup: String? = null
    private var openSeriesGroup: String? = null
    private var groupJob: Job? = null
    private var groupsLoading = 0

    /** Loads one of the main provider's groups that a screen shows; [kind] is "vod" or "series". */
    fun openGroup(kind: String, categoryId: String) {
        if (kind == "vod") openMovieGroup = categoryId else openSeriesGroup = categoryId
        groupJob?.cancel()
        groupJob = viewModelScope.launch { loadGroup(-1, kind, categoryId) }
    }

    /** The busy sign while a group loads, and why when it didn't. Another group opened meanwhile cancels this one. */
    private suspend fun loadGroup(serverIndex: Int, kind: String, categoryId: String) {
        if (!repository.opensByGroup(serverIndex)) return
        groupsLoading++
        _loading.value = true
        try {
            repository.openGroup(serverIndex, kind, categoryId)?.let { _channelLoadError.trySend(it) }
        } finally {
            if (--groupsLoading == 0) _loading.value = false
        }
    }

    private val _vod = MutableStateFlow<List<VodEntity>>(emptyList())
    val vod: StateFlow<List<VodEntity>> = _vod

    // Fast first paint for TvHomeActivity's full-screen Movies grid — see VodDao.getVodFirstPage's
    // kdoc. Only ever read once by showMoviesFullScreen, as a placeholder shown until _vod's own
    // full-catalog collector (already running, see loadAll below) replaces it.
    private val _vodFirstPage = MutableStateFlow<List<VodEntity>>(emptyList())
    val vodFirstPage: StateFlow<List<VodEntity>> = _vodFirstPage

    private val _series = MutableStateFlow<List<SeriesEntity>>(emptyList())
    val series: StateFlow<List<SeriesEntity>> = _series

    private val _guideRows = MutableStateFlow<List<GuideRow>>(emptyList())
    val guideRows: StateFlow<List<GuideRow>> = _guideRows

    private val _continueWatching = MutableStateFlow<List<VodEntity>>(emptyList())
    val continueWatching: StateFlow<List<VodEntity>> = _continueWatching

    private val _inProgressSeries = MutableStateFlow<List<com.iptvapp.data.local.dao.InProgressSeriesRow>>(emptyList())
    val inProgressSeries: StateFlow<List<com.iptvapp.data.local.dao.InProgressSeriesRow>> = _inProgressSeries

    private val _watchHistoryVod = MutableStateFlow<List<VodEntity>>(emptyList())
    val watchHistoryVod: StateFlow<List<VodEntity>> = _watchHistoryVod

    private val _watchHistoryEpisodes = MutableStateFlow<List<com.iptvapp.data.local.dao.WatchedEpisodeRow>>(emptyList())
    val watchHistoryEpisodes: StateFlow<List<com.iptvapp.data.local.dao.WatchedEpisodeRow>> = _watchHistoryEpisodes

    // Backs the TV home landing screen's "Recently Added" row and hero rotation — primary +
    // every configured other provider's newest movies/series, each already sorted newest-first
    // by its own DAO query (see VodDao.getRecentlyAddedVod/MergedVodDao.getRecentlyAdded kdocs).
    private val _recentlyAddedVod = MutableStateFlow<List<VodEntity>>(emptyList())
    val recentlyAddedVod: StateFlow<List<VodEntity>> = _recentlyAddedVod
    private val _recentlyAddedMergedVod = MutableStateFlow<List<com.iptvapp.data.local.entities.MergedVodEntity>>(emptyList())
    val recentlyAddedMergedVod: StateFlow<List<com.iptvapp.data.local.entities.MergedVodEntity>> = _recentlyAddedMergedVod

    // Backs the TV home landing screen's "On Now" row — one entry per favorited channel that
    // currently has a program airing, across primary and every configured other provider at
    // once. Refreshed on demand (refreshOnNowFavorites) rather than kept perpetually live like
    // combinedFavorites, since it depends on the current wall-clock time, not just favorites data.
    data class OnNowFavorite(val favorite: CombinedFavorite, val programTitle: String, val progressPercent: Int)
    private val _onNowFavorites = MutableStateFlow<List<OnNowFavorite>>(emptyList())
    val onNowFavorites: StateFlow<List<OnNowFavorite>> = _onNowFavorites

    fun refreshOnNowFavorites() {
        viewModelScope.launch {
            val favorites = combinedFavorites.value
            val primaryIds = favorites.mapNotNull { (it as? CombinedFavorite.Primary)?.channel?.streamId }
            val mergedPairs = favorites.mapNotNull { (it as? CombinedFavorite.Merged)?.channel }
                .map { it.serverIndex to it.streamId }
            val readAt = System.currentTimeMillis()
            val primaryEpg = repository.guideBetween(primaryIds.map { -1 to it }, readAt, readAt)
            val mergedEpg = repository.guideBetween(mergedPairs, readAt, readAt)
            val nowSecs = readAt / 1000
            // The one program per channel whose window contains the current time, same "now"
            // definition EpgDao.getCurrentlyAiring uses for its single-server equivalent.
            val nowByPrimaryStreamId = primaryEpg
                .filter { it.startTimestamp <= nowSecs && it.stopTimestamp >= nowSecs }
                .associateBy { it.streamId }
            val nowByMergedKey = mergedEpg
                .filter { it.startTimestamp <= nowSecs && it.stopTimestamp >= nowSecs }
                .associateBy { "${it.serverIndex}:${it.streamId}" }
            _onNowFavorites.value = favorites.mapNotNull { fav ->
                val program = when (fav) {
                    is CombinedFavorite.Primary -> nowByPrimaryStreamId[fav.channel.streamId]
                    is CombinedFavorite.Merged -> nowByMergedKey["${fav.channel.serverIndex}:${fav.channel.streamId}"]
                }
                if (program == null) return@mapNotNull null
                val total = program.stopTimestamp - program.startTimestamp
                val pct = if (total > 0) (((nowSecs - program.startTimestamp) * 100L) / total).coerceIn(0, 100).toInt() else 0
                OnNowFavorite(fav, program.title, pct)
            }
        }
    }

    // User-created groups for organizing favorites (e.g. "Sports", "News") — same drill-down
    // shape as Live/Movies categories, but user-named instead of provider-supplied.
    private val _favoriteFolders = MutableStateFlow<List<com.iptvapp.data.local.entities.FavoriteFolderEntity>>(emptyList())
    val favoriteFolders: StateFlow<List<com.iptvapp.data.local.entities.FavoriteFolderEntity>> = _favoriteFolders

    private val _favoriteFolderCounts = MutableStateFlow<List<com.iptvapp.data.local.dao.FavoriteFolderCount>>(emptyList())
    val favoriteFolderCounts: StateFlow<List<com.iptvapp.data.local.dao.FavoriteFolderCount>> = _favoriteFolderCounts

    // null = "All Favorites" (every favorite, unfiltered — the original flat view),
    // -1 = "Unsorted" (favorites not yet assigned to any folder), >=0 = a real folder id.
    var selectedFavoriteFolder: Int? = null; private set

    // Reuses the same channelJob every other Favorites/Live channel-list load already uses
    // (searchFavorites, showFavoriteChannels) so switching between them cancels correctly.
    // Folder-scoped Favorites views (Unsorted / a named folder) used to only ever populate
    // _channels (primary-provider only) — merged/secondary-provider favorites only showed up
    // in the unfiltered "All Favorites" view (loadAll()'s separate combine block into
    // _combinedFavorites). Rebuilt to populate _combinedFavorites here too, since merged
    // channels already support favoriteFolderId the same way primary channels do.
    fun selectFavoriteFolderView(folderId: Int?) {
        inFavoritesMode = true
        selectedFavoriteFolder = folderId
        replacePresentedGroups(emptyMap())
        searchJob?.cancel()
        channelJob?.cancel()
        channelJob = viewModelScope.launch {
            val primaryFlow = when (folderId) {
                null -> repository.getFavoriteChannels()
                -1 -> repository.getUnfiledFavorites()
                else -> repository.getFavoritesInFolder(folderId)
            }
            val mergedFlow = when (folderId) {
                null -> repository.getMergedAllFavorites()
                -1 -> repository.getMergedUnfiledFavorites()
                else -> repository.getMergedFavoritesInFolder(folderId)
            }
            combine(primaryFlow, mergedFlow) { primary, merged -> primary to merged }
                .combine(_liveCategories) { pair, cats -> Triple(pair.first, pair.second, cats) }
                .combine(prefs.smartChannelDisplay) { triple, smart -> triple to smart }
                .combine(smartShapeChanges) { state, _ -> state }
                .collectLatest { (state, smart) ->
                    val (primary, merged, cats) = state
                    val namesById = cats.associate { it.categoryId to it.categoryName }
                    _channels.value = primary
                    val liveNicknames = repository.getMergedServerNicknames()
                    val primaryNickname = primaryNicknameLabel()
                    val rows = mergeByFavOrder(
                        primary.map { CombinedFavorite.Primary(it, namesById[it.categoryId], primaryNickname) },
                        merged.map { CombinedFavorite.Merged(it, liveNicknames[it.serverIndex]) },
                    )
                    _combinedFavorites.value = if (smart == com.iptvapp.util.SmartChannels.DISPLAY_GROUP && folderId == null) {
                        rows + groupFavoriteEntries(namesById, primaryNickname, liveNicknames)
                    } else {
                        rows
                    }
                }
        }
    }

    fun createFavoriteFolder(name: String) {
        viewModelScope.launch { repository.createFavoriteFolder(name) }
    }

    suspend fun createFavoriteFolderAndGetId(name: String): Int = repository.createFavoriteFolder(name)

    // Waits for the live favoriteFolders StateFlow to actually reflect a just-created folder
    // before returning it — createFavoriteFolderAndGetId's insert and this StateFlow's Room-Flow
    // re-emission happen on different coroutines, so reading favoriteFolders.value immediately
    // after insert can still be the pre-insert list. See HomeActivity's buildNewFolderChip kdoc.
    suspend fun awaitFavoriteFoldersContaining(folderId: Int): List<com.iptvapp.data.local.entities.FavoriteFolderEntity> =
        favoriteFolders.first { list -> list.any { it.id == folderId } }

    fun renameFavoriteFolder(id: Int, name: String) {
        viewModelScope.launch { repository.renameFavoriteFolder(id, name) }
    }

    fun deleteFavoriteFolder(id: Int) {
        viewModelScope.launch { repository.deleteFavoriteFolder(id) }
    }

    // Waits for the delete to actually land AND for favoriteFolders' Flow to catch up (same race
    // as awaitFavoriteFoldersContaining, just the removal direction) before returning, so a
    // caller re-rendering the chip row right after doesn't briefly show the just-deleted chip.
    suspend fun deleteFavoriteFolderAndAwait(id: Int) {
        repository.deleteFavoriteFolder(id)
        favoriteFolders.first { list -> list.none { it.id == id } }
    }

    fun setChannelFavoriteFolder(streamId: Int, folderId: Int?) {
        viewModelScope.launch { repository.setChannelFavoriteFolder(streamId, folderId) }
    }

    fun setChannelsFavoriteFolder(streamIds: List<Int>, folderId: Int?) {
        viewModelScope.launch { streamIds.forEach { repository.setChannelFavoriteFolder(it, folderId) } }
    }

    // "All Providers" is a 3-level drill-down (server -> category -> channels), same shape as
    // Live's category drilldown — a single provider can itself have tens of thousands of
    // channels, so neither a cross-server nor a per-server flat list is usable.
    private val _mergedServers = MutableStateFlow<List<com.iptvapp.data.local.entities.MergedServerSummary>>(emptyList())
    val mergedServers: StateFlow<List<com.iptvapp.data.local.entities.MergedServerSummary>> = _mergedServers

    private val _mergedCategories = MutableStateFlow<List<com.iptvapp.data.local.entities.MergedCategorySummary>>(emptyList())
    val mergedCategories: StateFlow<List<com.iptvapp.data.local.entities.MergedCategorySummary>> = _mergedCategories

    private val _mergedChannels = MutableStateFlow<List<com.iptvapp.data.local.entities.MergedChannelEntity>>(emptyList())
    val mergedChannels: StateFlow<List<com.iptvapp.data.local.entities.MergedChannelEntity>> = _mergedChannels

    private var mergedCategoriesJob: Job? = null
    private var mergedChannelsJob: Job? = null
    var selectedMergedServerIndex: Int? = null; private set
    // Tracks whether selectMergedCategory has actually been called (as opposed to just being
    // on the category-list level for a selected server) — nullable String alone can't
    // distinguish "no category chosen yet" from "chose the null/uncategorized category", so a
    // separate flag is needed for the Providers tab to know whether to restore to the
    // channel-list level or just the category-list level when re-selected.
    var selectedMergedCategoryId: String? = null; private set
    var hasMergedCategorySelected: Boolean = false; private set

    // Guards against two overlapping refreshMergedChannels() calls — e.g. the cold-start auto-
    // refresh (HomeActivity.onCreate, which also re-fires on every orientation-triggered
    // recreation) still in flight when the user impatiently taps the manual refresh button, or
    // rotates again. Each call independently snapshots current favorites (getUserData()) before
    // its network fetch, then clearForServer+upsertAll once done — two overlapping calls race
    // that snapshot-fetch-write cycle, and whichever finishes last silently overwrites the
    // other's more up-to-date favorite state with its own (now-stale) snapshot. This is the
    // confirmed root cause of merged-provider favorites occasionally reverting after an update
    // (the exact moment cold-start refresh and reopening the app coincide). Joining an in-flight
    // call instead of starting a second one removes the race entirely, and avoids a wasted
    // duplicate network fetch as a side benefit.
    private var mergedChannelsRefreshJob: Job? = null

    /** Fetches every configured server's live channels in parallel for the "All Providers"
     * browse-and-play view — called either from a manual Refresh tap, or from HomeActivity's
     * cold-start check (which only calls this when the last refresh is stale, via
     * [PreferencesManager.lastMergedChannelsRefresh]). Stamps the refresh time on completion
     * either way, since both call sites count as "freshened the cache" equally. */
    suspend fun mergedListsUsaOnlyChanged() = repository.mergedListsUsaOnlyChanged()

    /** No other provider's channels stored (a provider edit clears them): reload now, not after 6 hours. */
    suspend fun mergedChannelsMissing() = repository.getMergedChannelCount() == 0

    fun refreshMergedChannels(targetServerIndex: Int? = null) {
        mergedChannelsRefreshJob?.takeIf { it.isActive }?.let { return }
        // _syncProgress drives the same visible blue bar + "N/Total" text the primary
        // provider's first-run sync already shows — refreshing a merged/secondary provider
        // previously only toggled the small spinner (_loading), easy to miss and with no count
        // at all. Each merged-provider fetch is one bulk API call per server (not paginated),
        // so "items" here means running total across servers, and progress advances per-server-
        // completed rather than per-item within a server — coarser than the primary provider's
        // true streamed progress, but still shows real movement instead of a bare spinner.
        mergedChannelsRefreshJob = viewModelScope.launch {
            _loading.value = true
            _lastMergedChannelsRefreshError.value = null
            try {
                val errors = repository.refreshMergedChannels(targetServerIndex) { completed, total, itemsSoFar ->
                    _syncProgress.value = "Loading channels… $completed/$total providers ($itemsSoFar channels)" to (completed * 100 / total.coerceAtLeast(1))
                }
                if (errors.isNotEmpty()) {
                    _lastMergedChannelsRefreshError.value = errors.values.first()
                }
                // Only overwrite the count for a full refresh (targetServerIndex == null) — a
                // single-server manual retry shouldn't zero out failures the last full pass
                // already found for every OTHER server it didn't just re-check.
                if (targetServerIndex == null) _providersDownCount.value = errors.size
                prefs.setLastMergedChannelsRefresh(System.currentTimeMillis())
                rebuildSmartGroupsAfterCatalog()
            } finally {
                _syncProgress.value = null
                _loading.value = false
            }
        }
    }

    // ─── Combined Live tab (primary + every configured secondary provider) ──────────────────
    // Merges the primary provider's categories with every OTHER configured provider's
    // categories into one flat list (each category stays its own row, tagged by provider for
    // color-coding — categories are never combined across providers even if same-named).
    /** Whose each group is, for the headings between providers one server joins. */
    val groupHeadings: StateFlow<com.iptvapp.data.repository.GroupHeadings> = repository.groupHeadings()
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, com.iptvapp.data.repository.GroupHeadings())

    private val _combinedLiveCategories = MutableStateFlow<List<LiveCategoryRow>>(emptyList())
    val combinedLiveCategories: StateFlow<List<LiveCategoryRow>> = _combinedLiveCategories

    private val _combinedFavoriteLiveCategories = MutableStateFlow<List<LiveCategoryRow>>(emptyList())
    val combinedFavoriteLiveCategories: StateFlow<List<LiveCategoryRow>> = _combinedFavoriteLiveCategories

    private var combinedLiveCategoriesJob: Job? = null

    /** Rebuilds the combined category list whenever the primary's categories, the set of
     * configured servers, or any individual server's categories change. Re-launched (not just
     * combine()'d once) each time the server list itself changes, since the number of merged
     * category flows to combine is dynamic — simplest correct way to handle "combine N flows
     * where N itself changes" without a custom Flow operator. */
    private fun startCombinedLiveCategories() {
        combinedLiveCategoriesJob?.cancel()
        combinedLiveCategoriesJob = viewModelScope.launch {
            // A disabled provider's merged_channels rows are deliberately left untouched on disable (see
            // SettingsActivity's provider-enable toggle) so its favorites/folders survive being
            // re-enabled, so this list filters them out itself. It used to read the enabled set only
            // when merged data changed, so a provider disabled in Settings stayed in Live until the
            // app restarted; combining with the live enabled-set Flow re-filters it immediately.
            repository.getMergedServerSummaries().combine(prefs.enabledExtraServerIndices) { all, enabled ->
                all.filter { it.serverIndex in enabled }
            }.collectLatest { servers ->
                val mergedCategoryFlows = servers.map { server ->
                    repository.inGroupOrder(repository.getMergedCategorySummaries(server.serverIndex), server.serverIndex, "live") { it.categoryId }
                        .combine(prefs.usaOnlyChannels) { cats, usaOnly ->
                            (if (usaOnly) cats.filter { isUsCategory(it.categoryName) } else cats)
                                .map { LiveCategoryRow.fromMerged(server.serverIndex, it) }
                        }
                }
                if (mergedCategoryFlows.isEmpty()) {
                    _liveCategories.collectLatest { primary ->
                        val rows = primary.map { LiveCategoryRow.fromPrimary(it) }
                        _combinedLiveCategories.value = sortCombinedCategories(rows)
                        _combinedFavoriteLiveCategories.value = filterFavoriteCombinedCategories(rows)
                    }
                } else {
                    combine(mergedCategoryFlows) { arrays -> arrays.toList().flatten() }
                        .combine(_liveCategories) { mergedRows, primaryCats ->
                            primaryCats.map { LiveCategoryRow.fromPrimary(it) } + mergedRows
                        }
                        .collectLatest { rows ->
                            _combinedLiveCategories.value = sortCombinedCategories(rows)
                            _combinedFavoriteLiveCategories.value = filterFavoriteCombinedCategories(rows)
                        }
                }
            }
        }
    }

    private suspend fun sortCombinedCategories(rows: List<LiveCategoryRow>): List<LiveCategoryRow> {
        val favPrimary = repository.getFavoriteLiveCategoryIds().first()
        val favMerged = repository.getFavoriteMergedCategoryIds().first()
        return rows.sortedByDescending { it.favoriteKey in favPrimary || it.favoriteKey in favMerged }
    }

    private suspend fun filterFavoriteCombinedCategories(rows: List<LiveCategoryRow>): List<LiveCategoryRow> {
        val favPrimary = repository.getFavoriteLiveCategoryIds().first()
        val favMerged = repository.getFavoriteMergedCategoryIds().first()
        return rows.filter { it.favoriteKey in favPrimary || it.favoriteKey in favMerged }
    }

    private var selectedCombinedCategory: LiveCategoryRow? = null
    private val _combinedLiveChannels = MutableStateFlow<List<LiveChannelRow>>(emptyList())
    /** Bumped when Channel order changes, so whatever list is open (category or search) re-sorts in place. */
    private val sortChanges = MutableStateFlow(0)
    val combinedLiveChannels: StateFlow<List<LiveChannelRow>> = _combinedLiveChannels

    /** "+N" counts and the exact list they were computed for. */
    /**
     * "+N" counts, the list they were computed for, and the job loading that category. A search,
     * favorites or another category cancels the job, and the counts stop applying, even when the
     * new list happens to hold the same rows.
     */
    private class Counted<T>(val list: List<T>, val counts: Map<String, Int>, val owner: Job? = null)
    private val combinedCounts = MutableStateFlow<Counted<*>?>(null)
    private val primaryCounts = MutableStateFlow<Counted<*>?>(null)
    private val mergedCounts = MutableStateFlow<Counted<*>?>(null)

    /**
     * How many more copies each collapsed row of [list] stands for, by the row id convention
     * LiveChannelRow uses ("primary:12", "3:45"); adapters show it as "+N". Only a list that is
     * exactly one of the collapsed category lists gets counts: a search or favorites list showing
     * every copy gets none, whatever was browsed before.
     */
    private val _duplicateCountsChanged = MutableStateFlow(0)
    /**
     * Ticks when any list's counts change. A refresh can change only how many copies hide behind
     * a row; the rows stay equal and StateFlow drops them, so adapters re-read on this instead.
     */
    val duplicateCountsChanged: StateFlow<Int> = _duplicateCountsChanged

    fun duplicateCountsFor(list: List<*>): Map<String, Int> =
        listOf(combinedCounts.value, primaryCounts.value, mergedCounts.value)
            .firstOrNull { it != null && it.owner?.isActive == true && it.list.isNotEmpty() && it.list == list }
            ?.counts.orEmpty()

    /** A category job ending (search, favorites, another category) tells adapters to re-read. */
    private fun Job.retiresDuplicateCounts(): Job = also { it.invokeOnCompletion { _duplicateCountsChanged.value++ } }

    private fun copyId(serverIndex: Int, streamId: Int) = if (serverIndex == -1) "primary:$streamId" else "$serverIndex:$streamId"

    /**
     * One row per channel for a category list (Settings > Combine duplicate channels): copies
     * with the same name collapse into the one that has played best. See DuplicateChannels.
     * Returns the list to show and its "+N" counts.
     */
    private suspend fun <T> collapseDuplicates(
        items: List<T>,
        enabled: Boolean,
        keyOf: (T) -> Pair<Int, Int>,
        nameOf: (T) -> String,
    ): Counted<T> {
        if (!enabled || items.size < 2) return Counted(items, emptyMap())
        val scores = try { repository.feedQuality(items.map(keyOf)) } catch (_: Exception) { emptyMap() }
        val collapsed = withContext(Dispatchers.Default) {
            com.iptvapp.util.DuplicateChannels.collapse(items, nameOf) { scores[keyOf(it)]?.score }
        }
        val extra = collapsed.filter { it.extraCopies > 0 }
            .associate { c -> keyOf(c.item).let { (s, id) -> copyId(s, id) } to c.extraCopies }
        return Counted(collapsed.map { it.item }, extra)
    }

    /**
     * Group Verified shows one row per saved verified or manual group and leaves every other
     * channel as itself. Combine duplicate channels is unchanged while Smart Channels is off.
     */
    private suspend fun <T> shapeCategory(
        items: List<T>,
        combineOn: Boolean,
        smartOn: Boolean,
        keyOf: (T) -> Pair<Int, Int>,
        nameOf: (T) -> String,
        epgOf: (T) -> String = { "" },
        decorate: (T, String?, Boolean) -> T,
    ): Counted<T> {
        if (!smartOn) return collapseDuplicates(items, combineOn, keyOf, nameOf)
        val groups = try {
            smartChannels.playbackGroups()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emptyList()
        }
        if (groups.none { it.reviewState == com.iptvapp.util.SmartChannels.VERIFIED || it.reviewState == com.iptvapp.util.SmartChannels.MANUAL }) {
            return Counted(items, emptyMap())
        }
        val scores = try {
            repository.feedQuality(items.map(keyOf))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emptyMap()
        }
        val preferSelected = prefs.smartPreferHealthyNow() == com.iptvapp.util.SmartChannels.PREFER_SELECTED
        val shown = withContext(Dispatchers.Default) {
            com.iptvapp.util.SmartChannels.present(
                items,
                groups,
                { pair -> com.iptvapp.util.SmartChannels.Key(keyOf(pair).first, keyOf(pair).second) },
                { scores[keyOf(it)]?.score },
                preferSelected,
            ) { item ->
                val (server, stream) = keyOf(item)
                com.iptvapp.util.SmartChannels.Source(server, stream, nameOf(item), epgOf(item))
            }
        }
        val extra = shown.filter { it.extraSources > 0 }.associate { row ->
            keyOf(row.item).let { (server, id) -> copyId(server, id) } to row.extraSources
        }
        return Counted(shown.map { decorate(it.item, it.groupId, it.groupFavorite) }, extra)
    }

    private val presentedGroupByKey = HashMap<String, String>()

    private fun replacePresentedGroups(entries: Map<String, String>) {
        presentedGroupByKey.clear()
        presentedGroupByKey.putAll(entries)
    }

    /** Only the row currently shown as a Smart Channel. A source favorite keeps its own star. */
    private suspend fun togglePresentedGroup(serverIndex: Int, streamId: Int): Boolean {
        if (prefs.smartChannelDisplayNow() != com.iptvapp.util.SmartChannels.DISPLAY_GROUP) return false
        val groupId = presentedGroupByKey["$serverIndex:$streamId"] ?: return false
        smartChannels.toggleGroupFavorite(groupId)
        return true
    }
    private var combinedLiveChannelsJob: Job? = null

    fun hasSelectedCombinedCategory(): Boolean = selectedCombinedCategory != null
    fun selectedCombinedCategoryRow(): LiveCategoryRow? = selectedCombinedCategory

    /** Selecting a combined-list category row resolves to that ONE provider's channels —
     * categories are never merged across providers (see LiveCategoryRow kdoc), so this is just
     * a dispatch to the right existing per-provider channel query, not new fetch logic. */
    fun selectCombinedCategory(row: LiveCategoryRow) {
        selectedCombinedCategory = row
        // Keep the plain primary-only _channels/selectedLiveCategoryId in sync too — a handful
        // of other call sites (fullscreen multi-channel streamIds, showWhatsOnNow's live-guide
        // dialog) still read viewModel.channels.value directly and are out of scope for this
        // merge; this keeps them working exactly as before without duplicating their logic here.
        if (row.category != null) selectedLiveCategoryId = row.category.categoryId
        combinedLiveChannelsJob?.cancel()
        // Every channel in this list belongs to the ONE category being browsed, so its display
        // name is a single value known up front from the row that was tapped — not something
        // each individual channel needs to resolve/carry separately.
        val categoryName = row.category?.categoryName ?: row.mergedCategoryName
        combinedLiveChannelsJob = viewModelScope.launch {
            val owner = coroutineContext[Job]
            val flow = if (row.category != null) {
                repository.getChannelsByCategory(row.category.categoryId)
                    .map { list -> list.map { LiveChannelRow(channel = it, categoryName = categoryName) } }
            } else {
                repository.getMergedChannelsByCategory(row.serverIndex, row.mergedCategoryId)
                    .map { list -> list.map { LiveChannelRow(mergedChannel = it, categoryName = categoryName) } }
            }
            // The setting is part of the list: switching it reshapes the category already open.
            flow.combine(prefs.combineDuplicates) { rows, on -> rows to on }
                .combine(prefs.smartChannelDisplay) { pair, smart -> Triple(pair.first, pair.second, smart) }
                .combine(smartShapeChanges) { state, _ -> state }
                .combine(sortChanges) { state, _ -> state }
                .collectLatest { (rows, on, smart) ->
                // Collapse, then sort: the copy kept may sort elsewhere than the group's first copy.
                val collapsed = shapeCategory(
                    rows,
                    on,
                    smart == com.iptvapp.util.SmartChannels.DISPLAY_GROUP,
                    { it.serverIndex to it.streamId },
                    { it.name },
                    { it.epgChannelId },
                ) { row, groupId, favorite ->
                    if (groupId == null) row else row.copy(smartGroupId = groupId, groupFavorite = favorite)
                }
                val shown = applySortToLiveRows(collapsed.list)
                replacePresentedGroups(
                    shown.mapNotNull { row -> row.smartGroupId?.let { "${row.serverIndex}:${row.streamId}" to it } }.toMap(),
                )
                combinedCounts.value = Counted(shown, collapsed.counts, owner)
                _duplicateCountsChanged.value++
                _combinedLiveChannels.value = shown
                if (row.category != null) _channels.value = applySortToChannels(shown.mapNotNull { it.channel })
            }
        }
        combinedLiveChannelsJob?.retiresDuplicateCounts()
    }

    // Search for the combined Live/Categories tabs — these two tabs render from
    // combinedLiveChannels (see selectCombinedCategory), not the plain primary-only _channels
    // searchChannels() writes to, so dispatchSearch's old fallback to searchChannels() silently
    // produced results nothing on screen was actually listening to. Same "search every configured
    // server at once, respect USA Only" shape as searchMergedChannels.
    fun searchCombinedLive(query: String) {
        combinedLiveChannelsJob?.cancel()
        combinedLiveChannelsJob = viewModelScope.launch {
            combine(
                repository.searchChannels(query),
                repository.searchMergedChannels(query).combine(prefs.usaOnlyChannels) { channels, usaOnly ->
                    if (usaOnly) channels.filter { isUsCategory(it.categoryName) } else channels
                }.combine(prefs.enabledExtraServerIndices) { channels, enabled ->
                    channels.filter { it.serverIndex == -1 || it.serverIndex in enabled }
                }
            ) { primary, merged ->
                primary.map { LiveChannelRow(channel = it) } + merged.map { LiveChannelRow(mergedChannel = it) }
            }.combine(sortChanges) { rows, _ -> rows }.collectLatest { rows ->
                _combinedLiveChannels.value = applySortToLiveRows(rows)
                _channels.value = applySortToChannels(rows.mapNotNull { it.channel })
            }
        }
    }

    private fun applySortToLiveRows(rows: List<LiveChannelRow>): List<LiveChannelRow> {
        // Only meaningful for primary rows today (viewCount/lastWatched/reliability are all
        // primary-only tracked data) — merged rows just keep provider order within the list,
        // same as the old Providers tab did.
        return when (_channelSort.value) {
            ChannelSort.DEFAULT -> rows
            ChannelSort.NAME_AZ -> rows.sortedBy { it.name.lowercase() }
            ChannelSort.MOST_WATCHED -> rows.sortedByDescending { it.channel?.viewCount ?: -1 }
            ChannelSort.RECENTLY_WATCHED -> rows.sortedByDescending { it.channel?.lastWatched ?: 0L }
            ChannelSort.MOST_RELIABLE -> rows.sortedByDescending { r -> r.channel?.let { reliabilityCache[it.streamId] } ?: 100 }
        }
    }

    fun toggleCombinedCategoryFavorite(row: LiveCategoryRow) {
        if (row.category != null) {
            toggleLiveCategoryFavorite(row.category.categoryId)
        } else {
            toggleMergedCategoryFavorite(row.favoriteKey)
        }
    }

    // True while the Providers tab (Live mode) is showing the aggregate "★ Favorites" view —
    // every merged-favorited live channel across ALL configured secondary providers at once,
    // reached by tapping the Favorites entry at the top of the server picker rather than
    // picking a specific provider. See selectMergedAllFavoritesAcrossServers.
    var isViewingMergedFavorites: Boolean = false; private set

    fun resetMergedSelection() {
        selectedMergedServerIndex = null
        selectedMergedCategoryId = null
        hasMergedCategorySelected = false
        selectedMergedFavoriteFolder = null
        isViewingMergedFavorites = false
        mergedCategoriesJob?.cancel()
        mergedChannelsJob?.cancel()
        _mergedCategories.value = emptyList()
        _mergedChannels.value = emptyList()
    }

    // Aggregate favorites across every configured secondary provider at once — no category
    // level (there's nothing to drill into), straight to the flat item list. Reuses the same
    // repository query the Favorites tab's "All Favorites" merged-channel view already uses.
    fun selectMergedAllFavoritesAcrossServers() {
        isViewingMergedFavorites = true
        selectedMergedServerIndex = null
        selectedMergedCategoryId = null
        hasMergedCategorySelected = false
        mergedCategoriesJob?.cancel()
        mergedChannelsJob?.cancel()
        _mergedCategories.value = emptyList()
        mergedChannelsJob = viewModelScope.launch {
            repository.getMergedAllFavorites().collectLatest { _mergedChannels.value = it }
        }
    }

    fun selectMergedServer(serverIndex: Int) {
        isViewingMergedFavorites = false
        selectedMergedServerIndex = serverIndex
        selectedMergedCategoryId = null
        hasMergedCategorySelected = false
        mergedCategoriesJob?.cancel()
        mergedCategoriesJob = viewModelScope.launch {
            repository.inGroupOrder(repository.getMergedCategorySummaries(serverIndex), serverIndex, "live") { it.categoryId }
                .combine(prefs.usaOnlyChannels) { categories, usaOnly ->
                    if (usaOnly) categories.filter { isUsCategory(it.categoryName) } else categories
                }
                .collectLatest { _mergedCategories.value = it }
        }
    }

    fun selectMergedCategory(categoryId: String?) {
        val serverIndex = selectedMergedServerIndex ?: return
        selectedMergedCategoryId = categoryId
        hasMergedCategorySelected = true
        mergedChannelsJob?.cancel()
        mergedChannelsJob = viewModelScope.launch {
            val owner = coroutineContext[Job]
            repository.getMergedChannelsByCategory(serverIndex, categoryId).combine(prefs.combineDuplicates) { list, on -> list to on }
                .combine(prefs.smartChannelDisplay) { pair, smart -> Triple(pair.first, pair.second, smart) }
                .combine(smartShapeChanges) { state, _ -> state }
                .collectLatest { (list, on, smart) ->
                val presented = HashMap<String, String>()
                val result = shapeCategory(
                    list,
                    on,
                    smart == com.iptvapp.util.SmartChannels.DISPLAY_GROUP,
                    { m -> m.serverIndex to m.streamId },
                    { m -> m.name },
                    { m -> m.epgChannelId.orEmpty() },
                ) { row, groupId, favorite ->
                    if (groupId != null) presented["${row.serverIndex}:${row.streamId}"] = groupId
                    if (groupId == null) row else row.copy(isFavorite = favorite)
                }
                replacePresentedGroups(presented)
                mergedCounts.value = Counted(result.list, result.counts, owner)
                _duplicateCountsChanged.value++
                _mergedChannels.value = result.list
            }
        }
        mergedChannelsJob?.retiresDuplicateCounts()
    }

    // Searches across every configured server at once, ignoring whatever server/category is
    // currently drilled into — matches how search already works on every other tab. Also
    // respects "USA Only" so a search doesn't resurface channels the filter is meant to hide.
    fun searchMergedChannels(query: String) {
        replacePresentedGroups(emptyMap())
        mergedChannelsJob?.cancel()
        mergedChannelsJob = viewModelScope.launch {
            repository.searchMergedChannels(query)
                .combine(prefs.usaOnlyChannels) { channels, usaOnly ->
                    if (usaOnly) channels.filter { isUsCategory(it.categoryName) } else channels
                }
                .collectLatest { _mergedChannels.value = it }
        }
    }

    suspend fun getMergedLiveStreamUrl(serverIndex: Int, streamId: Int): String =
        repository.getMergedLiveStreamUrl(serverIndex, streamId)

    // Merged-channel favorites — a separate browse view from the primary Favorites tab (see
    // MergedChannelEntity kdoc), but sharing the same FavoriteFolderEntity rows/counts already
    // exposed above (favoriteFolders). null = "All Favorites", -1 = "Unsorted", >=0 = a folder.
    private val _mergedFavoriteFolderCounts = MutableStateFlow<List<com.iptvapp.data.local.dao.FavoriteFolderCount>>(emptyList())
    val mergedFavoriteFolderCounts: StateFlow<List<com.iptvapp.data.local.dao.FavoriteFolderCount>> = _mergedFavoriteFolderCounts
    var selectedMergedFavoriteFolder: Int? = null; private set

    fun selectMergedFavoriteFolderView(folderId: Int?) {
        selectedMergedFavoriteFolder = folderId
        mergedChannelsJob?.cancel()
        val flow = when (folderId) {
            null -> repository.getMergedAllFavorites()
            -1 -> repository.getMergedUnfiledFavorites()
            else -> repository.getMergedFavoritesInFolder(folderId)
        }
        mergedChannelsJob = viewModelScope.launch {
            flow.collectLatest { _mergedChannels.value = it }
        }
    }

    // Movies-tab equivalent of the merged-channel browse state above — same server -> category
    // -> items drill-down shape, but a separate "mode" within the Providers tab (see
    // HomeActivity's Live/Movies toggle) rather than merged into the primary Movies tab, since
    // VOD catalogs are large enough that combining them the way Live already does would risk
    // real perf/complexity cost for comparatively little benefit at this stage.
    private val _mergedVodServers = MutableStateFlow<List<com.iptvapp.data.local.entities.MergedVodServerSummary>>(emptyList())
    val mergedVodServers: StateFlow<List<com.iptvapp.data.local.entities.MergedVodServerSummary>> = _mergedVodServers

    private val _mergedVodCategories = MutableStateFlow<List<com.iptvapp.data.local.entities.MergedVodCategorySummary>>(emptyList())
    val mergedVodCategories: StateFlow<List<com.iptvapp.data.local.entities.MergedVodCategorySummary>> = _mergedVodCategories

    private val _mergedVod = MutableStateFlow<List<com.iptvapp.data.local.entities.MergedVodEntity>>(emptyList())
    val mergedVod: StateFlow<List<com.iptvapp.data.local.entities.MergedVodEntity>> = _mergedVod

    private var mergedVodCategoriesJob: Job? = null
    private var mergedVodItemsJob: Job? = null
    var selectedMergedVodServerIndex: Int? = null; private set
    var selectedMergedVodCategoryId: String? = null; private set
    private var mergedVodServersJob: Job? = null
    // Same aggregate-favorites-view flag as isViewingMergedFavorites, for Movies mode.
    var isViewingMergedVodFavorites: Boolean = false; private set

    fun startObservingMergedVodServers() {
        if (mergedVodServersJob != null) return
        mergedVodServersJob = viewModelScope.launch {
            repository.getMergedVodServerSummaries().collectLatest { _mergedVodServers.value = it }
        }
    }

    fun resetMergedVodSelection() {
        selectedMergedVodServerIndex = null
        selectedMergedVodCategoryId = null
        isViewingMergedVodFavorites = false
        mergedVodCategoriesJob?.cancel()
        mergedVodItemsJob?.cancel()
        _mergedVodCategories.value = emptyList()
        _mergedVod.value = emptyList()
    }

    fun selectMergedVodAllFavoritesAcrossServers() {
        isViewingMergedVodFavorites = true
        selectedMergedVodServerIndex = null
        selectedMergedVodCategoryId = null
        mergedVodCategoriesJob?.cancel()
        mergedVodItemsJob?.cancel()
        _mergedVodCategories.value = emptyList()
        mergedVodItemsJob = viewModelScope.launch {
            repository.getMergedVodAllFavorites()
                .combine(prefs.englishOnlyMovies) { vod, englishOnly ->
                    if (englishOnly) vod.filter { isEnglishCategory(it.categoryName) } else vod
                }
                .combine(_mergedVodSort) { vod, _ -> applyMergedVodSort(vod) }
                .collectLatest { _mergedVod.value = it }
        }
    }

    fun selectMergedVodServer(serverIndex: Int) {
        isViewingMergedVodFavorites = false
        selectedMergedVodServerIndex = serverIndex
        selectedMergedVodCategoryId = null
        mergedVodCategoriesJob?.cancel()
        mergedVodCategoriesJob = viewModelScope.launch {
            // Same "English Movies & Series Only" setting the primary Movies tab already uses —
            // merged/Providers Movies had no such filter at all before this.
            repository.inGroupOrder(repository.getMergedVodCategorySummaries(serverIndex), serverIndex, "vod") { it.categoryId }
                .combine(prefs.englishOnlyMovies) { categories, englishOnly ->
                    if (englishOnly) categories.filter { isEnglishCategory(it.categoryName) } else categories
                }
                .collectLatest { _mergedVodCategories.value = it }
        }
    }

    fun selectMergedVodCategory(categoryId: String?) {
        val serverIndex = selectedMergedVodServerIndex ?: return
        selectedMergedVodCategoryId = categoryId
        mergedVodItemsJob?.cancel()
        mergedVodItemsJob = viewModelScope.launch {
            if (categoryId != null) launch { loadGroup(serverIndex, "vod", categoryId) }
            repository.getMergedVodByCategory(serverIndex, categoryId)
                .combine(prefs.englishOnlyMovies) { vod, englishOnly ->
                    if (englishOnly) vod.filter { isEnglishCategory(it.categoryName) } else vod
                }
                .combine(_mergedVodSort) { vod, _ -> applyMergedVodSort(vod) }
                .collectLatest { _mergedVod.value = it }
        }
    }

    fun searchMergedVod(query: String) {
        mergedVodItemsJob?.cancel()
        mergedVodItemsJob = viewModelScope.launch {
            launch { findOnRoost(query, movies = true) }
            repository.searchMergedVod(query)
                .combine(prefs.englishOnlyMovies) { vod, englishOnly ->
                    if (englishOnly) vod.filter { isEnglishCategory(it.categoryName) } else vod
                }
                .combine(_mergedVodSort) { vod, _ -> applyMergedVodSort(vod) }
                .collectLatest { _mergedVod.value = it }
        }
    }

    fun setMergedVodFavorite(vod: com.iptvapp.data.local.entities.MergedVodEntity, favorite: Boolean) {
        viewModelScope.launch { repository.setMergedVodFavorite(vod, favorite) }
    }

    suspend fun getMergedVodStreamUrl(serverIndex: Int, streamId: Int, containerExtension: String): String =
        repository.getMergedVodStreamUrl(serverIndex, streamId, containerExtension)

    // Same overlapping-refresh race as mergedChannelsRefreshJob above, same fix.
    private var mergedVodRefreshJob: Job? = null

    fun refreshMergedVod(serverIndex: Int? = null, onDone: (errors: Map<Int, String>) -> Unit = {}) {
        mergedVodRefreshJob?.takeIf { it.isActive }?.let { return }
        mergedVodRefreshJob = viewModelScope.launch {
            _loading.value = true
            try {
                val errors = repository.refreshMergedVod(serverIndex) { completed, total, itemsSoFar ->
                    _syncProgress.value = "Loading movies… $completed/$total providers ($itemsSoFar movies)" to (completed * 100 / total.coerceAtLeast(1))
                }
                onDone(errors)
            } finally {
                _syncProgress.value = null
                _loading.value = false
            }
        }
    }

    // Series-mode equivalent of the merged-VOD browse state above — same shape, see
    // MergedSeriesEntity kdoc. Episode browsing itself (season/episode list, playback) happens
    // in SeriesDetailActivity, not here — this ViewModel only owns the server/category/series
    // list drill-down, same division of responsibility as the primary Series tab.
    private val _mergedSeriesServers = MutableStateFlow<List<com.iptvapp.data.local.entities.MergedSeriesServerSummary>>(emptyList())
    val mergedSeriesServers: StateFlow<List<com.iptvapp.data.local.entities.MergedSeriesServerSummary>> = _mergedSeriesServers

    private val _mergedSeriesCategories = MutableStateFlow<List<com.iptvapp.data.local.entities.MergedSeriesCategorySummary>>(emptyList())
    val mergedSeriesCategories: StateFlow<List<com.iptvapp.data.local.entities.MergedSeriesCategorySummary>> = _mergedSeriesCategories

    private val _mergedSeries = MutableStateFlow<List<com.iptvapp.data.local.entities.MergedSeriesEntity>>(emptyList())
    val mergedSeries: StateFlow<List<com.iptvapp.data.local.entities.MergedSeriesEntity>> = _mergedSeries

    private var mergedSeriesCategoriesJob: Job? = null
    private var mergedSeriesItemsJob: Job? = null
    var selectedMergedSeriesServerIndex: Int? = null; private set
    var selectedMergedSeriesCategoryId: String? = null; private set
    private var mergedSeriesServersJob: Job? = null
    // Same aggregate-favorites-view flag as isViewingMergedFavorites, for Series mode.
    var isViewingMergedSeriesFavorites: Boolean = false; private set

    fun startObservingMergedSeriesServers() {
        if (mergedSeriesServersJob != null) return
        mergedSeriesServersJob = viewModelScope.launch {
            repository.getMergedSeriesServerSummaries().collectLatest { _mergedSeriesServers.value = it }
        }
    }

    fun resetMergedSeriesSelection() {
        selectedMergedSeriesServerIndex = null
        selectedMergedSeriesCategoryId = null
        isViewingMergedSeriesFavorites = false
        mergedSeriesCategoriesJob?.cancel()
        mergedSeriesItemsJob?.cancel()
        _mergedSeriesCategories.value = emptyList()
        _mergedSeries.value = emptyList()
    }

    fun selectMergedSeriesAllFavoritesAcrossServers() {
        isViewingMergedSeriesFavorites = true
        selectedMergedSeriesServerIndex = null
        selectedMergedSeriesCategoryId = null
        mergedSeriesCategoriesJob?.cancel()
        mergedSeriesItemsJob?.cancel()
        _mergedSeriesCategories.value = emptyList()
        mergedSeriesItemsJob = viewModelScope.launch {
            repository.getMergedSeriesAllFavorites()
                .combine(prefs.englishOnlyMovies) { series, englishOnly ->
                    if (englishOnly) series.filter { isEnglishCategory(it.categoryName) } else series
                }
                .collectLatest { _mergedSeries.value = it }
        }
    }

    fun selectMergedSeriesServer(serverIndex: Int) {
        isViewingMergedSeriesFavorites = false
        selectedMergedSeriesServerIndex = serverIndex
        selectedMergedSeriesCategoryId = null
        mergedSeriesCategoriesJob?.cancel()
        mergedSeriesCategoriesJob = viewModelScope.launch {
            // Same "English Movies & Series Only" setting the primary Series tab already uses —
            // merged/Providers Series had no such filter at all before this, even though the
            // toggle's own label promised "Series" everywhere.
            repository.inGroupOrder(repository.getMergedSeriesCategorySummaries(serverIndex), serverIndex, "series") { it.categoryId }
                .combine(prefs.englishOnlyMovies) { categories, englishOnly ->
                    if (englishOnly) categories.filter { isEnglishCategory(it.categoryName) } else categories
                }
                .collectLatest { _mergedSeriesCategories.value = it }
        }
    }

    fun selectMergedSeriesCategory(categoryId: String?) {
        val serverIndex = selectedMergedSeriesServerIndex ?: return
        selectedMergedSeriesCategoryId = categoryId
        mergedSeriesItemsJob?.cancel()
        mergedSeriesItemsJob = viewModelScope.launch {
            if (categoryId != null) launch { loadGroup(serverIndex, "series", categoryId) }
            repository.getMergedSeriesByCategory(serverIndex, categoryId)
                .combine(prefs.englishOnlyMovies) { series, englishOnly ->
                    if (englishOnly) series.filter { isEnglishCategory(it.categoryName) } else series
                }
                .collectLatest { _mergedSeries.value = it.sortedByDescending { s -> s.isFavorite } }
        }
    }

    fun searchMergedSeries(query: String) {
        mergedSeriesItemsJob?.cancel()
        mergedSeriesItemsJob = viewModelScope.launch {
            launch { findOnRoost(query, series = true) }
            repository.searchMergedSeries(query)
                .combine(prefs.englishOnlyMovies) { series, englishOnly ->
                    if (englishOnly) series.filter { isEnglishCategory(it.categoryName) } else series
                }
                .collectLatest { _mergedSeries.value = it.sortedByDescending { s -> s.isFavorite } }
        }
    }

    fun setMergedSeriesFavorite(series: com.iptvapp.data.local.entities.MergedSeriesEntity, favorite: Boolean) {
        viewModelScope.launch { repository.setMergedSeriesFavorite(series, favorite) }
    }

    // Same overlapping-refresh race as mergedChannelsRefreshJob above, same fix.
    private var mergedSeriesRefreshJob: Job? = null

    fun refreshMergedSeries(serverIndex: Int? = null, onDone: (errors: Map<Int, String>) -> Unit = {}) {
        mergedSeriesRefreshJob?.takeIf { it.isActive }?.let { return }
        mergedSeriesRefreshJob = viewModelScope.launch {
            _loading.value = true
            try {
                val errors = repository.refreshMergedSeries(serverIndex) { completed, total, itemsSoFar ->
                    _syncProgress.value = "Loading series… $completed/$total providers ($itemsSoFar shows)" to (completed * 100 / total.coerceAtLeast(1))
                }
                onDone(errors)
            } finally {
                _syncProgress.value = null
                _loading.value = false
            }
        }
    }

    fun setMergedChannelFavorite(channel: com.iptvapp.data.local.entities.MergedChannelEntity, favorite: Boolean) {
        viewModelScope.launch {
            if (togglePresentedGroup(channel.serverIndex, channel.streamId)) return@launch
            repository.setMergedChannelFavorite(channel.serverIndex, channel.streamId, favorite)
        }
    }

    fun setMergedChannelFolder(channel: com.iptvapp.data.local.entities.MergedChannelEntity, folderId: Int?) {
        viewModelScope.launch {
            repository.setMergedChannelFolder(channel.serverIndex, channel.streamId, folderId)
            // If a favorites folder view is open, re-select it AFTER the write lands so the
            // moved channel visibly leaves/joins the list immediately — the Room flow does
            // re-emit on its own, but re-selecting guarantees it even when the flow conflates
            // an unchanged-list emission, and makes the movement feel instant.
            selectedMergedFavoriteFolder?.let { if (mergedChannelsJob?.isActive == true) selectMergedFavoriteFolderView(it) }
        }
    }

    // ── Merged-channel EPG + health (Providers tab parity with the primary channel list) ──
    // Keyed by "serverIndex:streamId" since bare streamIds collide across servers.
    private val _mergedEpgText = MutableStateFlow<Map<String, String>>(emptyMap())
    val mergedEpgText: StateFlow<Map<String, String>> = _mergedEpgText

    private val _mergedHealth = MutableStateFlow<Map<String, Boolean?>>(emptyMap())
    val mergedHealth: StateFlow<Map<String, Boolean?>> = _mergedHealth

    private var mergedEpgJob: Job? = null
    private val mergedXmltvLastAttemptMs = HashMap<String, Long>()
    // The list the merged guide was last loaded for, and whether that load ran to the end — one
    // cut short by the screen leaving (cancelEpgLoads) is resumed by refreshEpgDisplay.
    private var mergedEpgChannels: List<com.iptvapp.data.local.entities.MergedChannelEntity> = emptyList()
    private var mergedEpgFinished = true

    /** Now/next text per merged channel. Previously fired one get_short_epg network call per
     * channel (paced 150ms apart) with nothing shown until each one landed — a category of 30+
     * channels could take 10-20+ seconds to finish populating, which read as "Providers Live
     * takes forever to load" even though the channel list itself rendered instantly. Providers
     * Live never used fetchXmltvEpgForMergedServer/the persisted epg_entries cache at all
     * (only the Guide tab did) despite both already existing — this now shows whatever's
     * already cached immediately (same "instant from DB, refresh in background" shape as the
     * primary list's loadEpgForChannels/publishEpgDisplay), then does ONE bulk XMLTV request
     * per distinct server instead of one request per channel. The old per-channel
     * fetchMergedShortEpgText loop is kept as a fallback afterward, still paced, only for
     * whatever channels XMLTV didn't cover — so the rate-limit safety margin is unchanged. */
    fun loadEpgForMergedChannels(channels: List<com.iptvapp.data.local.entities.MergedChannelEntity>) {
        // Same list, its load still going (a re-emission, the phone's 60 s refresh): leave it be —
        // restarting would cancel a slow feed download every time and starve the fallback after it.
        val keys = channels.map { it.serverIndex to it.streamId }
        if (mergedEpgJob?.isActive == true && keys == mergedEpgChannels.map { it.serverIndex to it.streamId }) return
        mergedEpgJob?.cancel()
        mergedEpgChannels = channels
        mergedEpgFinished = channels.isEmpty()
        if (channels.isEmpty()) return
        mergedEpgJob = viewModelScope.launch {
            val pairs = channels.map { it.serverIndex to it.streamId }
            suspend fun nowAndNext() = System.currentTimeMillis().let { repository.guideBetween(pairs, it, it + LIST_GUIDE_MS) }
            val cached = nowAndNext()
            if (cached.isNotEmpty()) {
                publishMergedEpgDisplay(channels, cached)
            }

            // One whole-feed download per provider, at most every EPG_RETRY_AFTER_MS (v7.19): this
            // ran on every call — every list emission, and the phone's 60 s Favorites refresh — so a
            // provider's full XMLTV feed was downloaded over and over, each new call cancelling the
            // last part-way. Finished before the per-channel fallback below, which only exists for
            // what the feed didn't cover (it used to run at once, before the feed had landed).
            // Keyed by the provider's server address as well as its slot, since a switch can reuse the slot.
            val logins = repository.getMergedServerUrls()
            coroutineScope {
                channels.map { it.serverIndex }.distinct().forEach { serverIndex ->
                    val key = "$serverIndex|${logins[serverIndex].orEmpty()}"
                    if (System.currentTimeMillis() - (mergedXmltvLastAttemptMs[key] ?: 0L) < EPG_RETRY_AFTER_MS) return@forEach
                    launch {
                        repository.fetchXmltvEpgForMergedServer(serverIndex)
                        // Not marked when cancelled part-way: it's tried again on the next call.
                        ensureActive()
                        mergedXmltvLastAttemptMs[key] = System.currentTimeMillis()
                    }
                }
            }
            val refreshed = nowAndNext()
            if (refreshed.isNotEmpty()) {
                publishMergedEpgDisplay(channels, refreshed)
            }

            // Fallback for whatever channels XMLTV had no match for — same pacing as before.
            val coveredKeys = repository.withStoredGuide(pairs).map { "${it.first}:${it.second}" }.toSet()
            channels.take(50).forEach { ch ->
                val key = "${ch.serverIndex}:${ch.streamId}"
                if (key !in coveredKeys && !_mergedEpgText.value.containsKey(key)) {
                    val text = repository.fetchMergedShortEpgText(ch.serverIndex, ch.streamId)
                    if (text != null) _mergedEpgText.value = _mergedEpgText.value + (key to text)
                    kotlinx.coroutines.delay(150)
                }
            }
            mergedEpgFinished = true
        }
    }

    /** Formats persisted EpgEntity rows into the same "NOW: x (Ym)  •  NEXT: y" text
     * publishEpgDisplay produces for the primary list, keyed "serverIndex:streamId". */
    private fun publishMergedEpgDisplay(
        channels: List<com.iptvapp.data.local.entities.MergedChannelEntity>,
        epgEntries: List<com.iptvapp.data.local.entities.EpgEntity>
    ) {
        val nowSecs = System.currentTimeMillis() / 1000
        val byKey = epgEntries.groupBy { "${it.serverIndex}:${it.streamId}" }
        val updates = channels.mapNotNull { ch ->
            val key = "${ch.serverIndex}:${ch.streamId}"
            val programs = byKey[key].orEmpty().sortedBy { it.startTimestamp }
            val now = programs.firstOrNull { it.stopTimestamp > nowSecs }
            val next = programs.firstOrNull { it.startTimestamp > (now?.stopTimestamp ?: Long.MAX_VALUE) }
            if (now == null) return@mapNotNull null
            airTimes[key] = now.startTimestamp..now.stopTimestamp
            val minutesLeft = ((now.stopTimestamp - nowSecs) / 60).coerceAtLeast(0)
            val timeStr = if (minutesLeft > 0) " (${minutesLeft}m)" else ""
            val text = if (next != null) "NOW: ${now.title}$timeStr  •  NEXT: ${next.title}" else "NOW: ${now.title}$timeStr"
            key to text
        }
        if (updates.isNotEmpty()) _mergedEpgText.value = _mergedEpgText.value + updates
    }

    /** Live HEAD-check of every favorited merged channel, mirroring checkFavoritesHealth() —
     * grey dot while checking, then green/red. Runs when the merged ★ Favorites view opens. */
    fun checkMergedFavoritesHealth() {
        viewModelScope.launch {
            val favorites = repository.getMergedAllFavorites().first()
            _mergedHealth.value = favorites.associate { "${it.serverIndex}:${it.streamId}" to null }
            // Same rate-limit-avoidance pacing as checkFavoritesHealth — see its comment.
            favorites.forEach { ch ->
                launch {
                    // A favorited channel whose provider is currently disabled (its
                    // merged_channels row is deliberately kept around now — see the v5.41 fix for
                    // why disabling no longer deletes favorites) has no live server to build a
                    // stream URL from; getMergedLiveStreamUrl throws for exactly this case. That
                    // used to be effectively impossible (disabling used to wipe the row first) —
                    // now that it's reachable, treat it as "unhealthy" instead of letting an
                    // uncaught exception here crash the whole app.
                    val alive = try {
                        val url = repository.getMergedLiveStreamUrl(ch.serverIndex, ch.streamId)
                        repository.checkStreamHealth(url)
                    } catch (_: Exception) {
                        false
                    }
                    _mergedHealth.value = _mergedHealth.value + ("${ch.serverIndex}:${ch.streamId}" to alive)
                }
                kotlinx.coroutines.delay(150)
            }
        }
    }

    private val _channelEpgText = MutableStateFlow<Map<Int, String>>(emptyMap())
    val channelEpgText: StateFlow<Map<Int, String>> = _channelEpgText

    private val _channelEpgProgress = MutableStateFlow<Map<Int, Int>>(emptyMap())
    val channelEpgProgress: StateFlow<Map<Int, Int>> = _channelEpgProgress

    // Favorites' "What's On Now" strip — one entry per favorited primary channel that currently
    // has a program airing (channels with no EPG data at all are omitted rather than shown with
    // blank text, since a card with nothing to say isn't useful). Deliberately its own StateFlow
    // rather than reusing channelEpgText/channelEpgProgress above: those are keyed by streamId
    // for the currently-DISPLAYED channel list on any tab, so a card list needs its own ordered
    // structure and needs to stay populated specifically while Favorites is the active tab,
    // independent of whatever list happens to be showing underneath it.
    data class WhatsOnNowEntry(val channel: ChannelEntity, val programTitle: String, val progressPercent: Int)

    private val _whatsOnNow = MutableStateFlow<List<WhatsOnNowEntry>>(emptyList())
    val whatsOnNow: StateFlow<List<WhatsOnNowEntry>> = _whatsOnNow

    fun loadWhatsOnNow(channels: List<ChannelEntity>) {
        viewModelScope.launch {
            if (channels.isEmpty()) {
                _whatsOnNow.value = emptyList()
                return@launch
            }
            val ids = channels.map { it.streamId }
            val readAt = System.currentTimeMillis()
            val epgEntries = repository.guideBetween(ids.map { -1 to it }, readAt, readAt)
            val epgByStream = epgEntries.groupBy { it.streamId }
            val nowSecs = readAt / 1000
            // Was epgByStream[id]?.firstOrNull() — getEpgForStreams orders by startTimestamp ASC
            // (oldest first), so that grabbed whichever program happened to have the earliest
            // start time in the table, not whatever's actually airing right now. A show that
            // already ended (and hadn't been purged by deleteExpiredEpg yet) or a far-future
            // entry could win outright, which is exactly why the card could show a program with
            // no real relationship to the current time, and why its progress bar (computed
            // against THAT program's start/stop window) didn't line up with anything real.
            // Explicitly filtering to startTimestamp <= now < stopTimestamp fixes both at once.
            _whatsOnNow.value = channels.mapNotNull { channel ->
                val now = epgByStream[channel.streamId]
                    ?.firstOrNull { it.startTimestamp <= nowSecs && it.stopTimestamp > nowSecs }
                    ?: return@mapNotNull null
                val progress = if (now.stopTimestamp > now.startTimestamp) {
                    val elapsed = (nowSecs - now.startTimestamp).coerceAtLeast(0)
                    val total = now.stopTimestamp - now.startTimestamp
                    ((elapsed * 100L) / total).coerceIn(0, 100).toInt()
                } else 0
                WhatsOnNowEntry(channel, now.title, progress)
            }
        }
    }

    private val _channelEpgNextText = MutableStateFlow<Map<Int, String>>(emptyMap())
    val channelEpgNextText: StateFlow<Map<Int, String>> = _channelEpgNextText

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading

    // refreshMergedChannels() used to just discard the per-server error map it gets back —
    // every call site showed a generic "Refreshing all providers…" toast with no way to tell
    // a real failure (bad/expired credentials, provider returning HTML instead of JSON, a
    // timeout) from success. Exposed here so HomeActivity's refresh toast can show the real
    // reason instead. Null means "no error to show" (either still loading, or the last refresh
    // succeeded for every configured provider).
    private val _lastMergedChannelsRefreshError = MutableStateFlow<String?>(null)
    val lastMergedChannelsRefreshError: StateFlow<String?> = _lastMergedChannelsRefreshError

    // Count of configured providers that failed their last refreshMergedChannels() pass — the
    // same errors map lastMergedChannelsRefreshError collapses to one string for a toast, kept
    // here as a count for the TV sidebar's Providers badge (see TvHomeActivity). 0 means either
    // "no configured providers failed" or "hasn't refreshed yet this session" — both read the
    // same as "nothing to warn about", which is the right default before any check has run.
    private val _providersDownCount = MutableStateFlow(0)
    val providersDownCount: StateFlow<Int> = _providersDownCount

    /** Null when hidden. Pair of (status text, 0-100 percent) while a large catalog syncs. */
    private val _syncProgress = MutableStateFlow<Pair<String, Int>?>(null)
    val syncProgress: StateFlow<Pair<String, Int>?> = _syncProgress

    val showMovies = prefs.showMovies
    val showSeries = prefs.showSeries
    val showWatching = prefs.showWatching
    val showProviders = prefs.showProviders
    val externalPlayer = prefs.externalPlayer
    val preWarmOnFocus = prefs.preWarmOnFocus

    private val _channelHealth = MutableStateFlow<Map<Int, Boolean?>>(emptyMap())
    val channelHealth: StateFlow<Map<Int, Boolean?>> = _channelHealth

    suspend fun recordChannelOutcome(streamId: Int, success: Boolean) {
        repository.recordChannelOutcome(streamId, success)
        repository.recordFeedStart(-1, streamId, success, 0L, log = false)
    }

    suspend fun getReliabilityLabel(streamId: Int): String? =
        repository.getReliabilityLabel(streamId)

    data class UpNextEntry(val channel: ChannelEntity, val title: String, val startTimestamp: Long)

    // A single chronological feed of what's coming up next across ALL favorite channels —
    // most IPTV apps only show "now/next" per channel one at a time, requiring you to check
    // each favorite individually. This merges them so you can see what's worth switching to
    // without hunting channel by channel.
    // Some rows store startTimestamp in seconds, others in milliseconds (a pre-existing
    // inconsistency elsewhere in this codebase's EPG data) — normalize to ms before comparing.
    private fun epgStartMs(e: EpgEntity) = if (e.startTimestamp < 100_000_000_000L) e.startTimestamp * 1000L else e.startTimestamp

    suspend fun getUpNextTicker(): List<UpNextEntry> {
        val favorites = repository.getFavoriteChannels().first()
        if (favorites.isEmpty()) return emptyList()
        val ids = favorites.map { it.streamId }
        val epg = repository.getEpgForStreams(ids).first()
        val nowMs = System.currentTimeMillis()
        val byChannel = favorites.associateBy { it.streamId }
        return epg
            .filter { epgStartMs(it) > nowMs && byChannel.containsKey(it.streamId) }
            .groupBy { it.streamId }
            // Nearest upcoming program per channel only — otherwise one channel with a full
            // day of EPG data would flood the feed and bury every other channel's "next".
            .mapNotNull { (streamId, programs) ->
                val soonest = programs.minByOrNull { epgStartMs(it) } ?: return@mapNotNull null
                UpNextEntry(byChannel.getValue(streamId), soonest.title, epgStartMs(soonest))
            }
            .sortedBy { it.startTimestamp }
    }

    data class ContinueSeriesEntry(
        val series: SeriesEntity,
        val nextSeason: Int,
        val nextEpisode: Int,
        val nextEpisodeTitle: String,
        val episodeId: String,
        val containerExtension: String,
        val resumeMs: Long
    )

    // Companion to getUpNextTicker (live channels) but for series — "what unwatched/in-progress
    // episode should I pick up next" across every series with any watch history, instead of
    // opening each show individually to check. Needs a live per-series episode-list fetch (not
    // just local watch-progress data) to know season/episode ordering, so this is a separate,
    // on-demand entry point rather than folded into the always-available live-channel ticker.
    suspend fun getSeriesEpisodeUrl(episodeId: String, containerExtension: String): String =
        repository.getSeriesEpisodeUrl(episodeId, containerExtension)

    /** Voice tune: what was said -> a channel (util/VoiceTuner), over the main provider's channels
     * and the enabled other providers' (a disabled provider's rows stay in the table). */
    suspend fun resolveVoice(phrases: List<String>): com.iptvapp.util.VoiceTuner.Target? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val enabled = prefs.enabledExtraServerIndices.first()
            val merged = db.mergedChannelDao().getAll().first().filter { it.serverIndex == -1 || it.serverIndex in enabled }
            com.iptvapp.util.VoiceTuner.resolve(db, phrases, repository.getAllChannels().first(), merged)
        }

    suspend fun getMergedChannelByIndexAndId(serverIndex: Int, streamId: Int) =
        repository.getMergedChannelByIndexAndId(serverIndex, streamId)

    suspend fun getContinueSeriesTicker(): List<ContinueSeriesEntry> = coroutineScope {
        val seriesIds = repository.getSeriesIdsWithProgress().first()
        if (seriesIds.isEmpty()) return@coroutineScope emptyList()

        seriesIds.map { seriesId ->
            async {
                val series = repository.getSeriesById(seriesId) ?: return@async null
                val progress = repository.getEpisodeWatchedForSeries(seriesId)
                if (progress.isEmpty()) return@async null
                // Furthest point reached so far — highest (season, episode) with either a
                // completed-watch marker or any resume position, whichever is further along.
                val furthest = progress
                    .filter { it.watchedAt > 0 || it.watchedMs > 0 }
                    .maxWithOrNull(compareBy({ it.season }, { it.episode }))
                    ?: return@async null

                val info = repository.fetchSeriesInfo(seriesId)
                val episodesBySeason = (info as? com.iptvapp.util.Resource.Success)?.data?.episodes ?: return@async null
                val allEpisodes = episodesBySeason.values.flatten()
                    .sortedWith(compareBy({ it.season }, { it.episodeNum }))
                if (allEpisodes.isEmpty()) return@async null

                val furthestIdx = allEpisodes.indexOfFirst { it.season == furthest.season && it.episodeNum == furthest.episode }
                if (furthestIdx < 0) return@async null
                val furthestIsFinished = furthest.watchedAt > 0
                // Finished the furthest episode reached — pick up at the next one in the
                // series; otherwise resume that same episode where it left off.
                val target = (if (furthestIsFinished) allEpisodes.getOrNull(furthestIdx + 1) else allEpisodes[furthestIdx])
                    ?: return@async null
                val resumeMs = if (furthestIsFinished) 0L else furthest.watchedMs

                ContinueSeriesEntry(
                    series = series,
                    nextSeason = target.season,
                    nextEpisode = target.episodeNum,
                    nextEpisodeTitle = target.title,
                    episodeId = target.id,
                    containerExtension = target.containerExtension,
                    resumeMs = resumeMs
                )
            }
        }.awaitAll().filterNotNull()
    }

    fun checkFavoritesHealth() {
        viewModelScope.launch {
            val favorites = repository.getFavoriteChannels().first()
            // Reset to null (checking) for all favorites
            _channelHealth.value = favorites.associate { it.streamId to null }
            // Firing one check per favorite all at once used to blow through some providers'
            // per-window rate limit (observed: a Cloudflare-fronted provider returning
            // x-ratelimit-remaining: 0 after a burst of requests), after which further requests
            // on that connection got dropped/reset — read by checkStreamHealth as "unhealthy",
            // turning every dot red even though the channels themselves play fine. Same small
            // pacing delay already used for merged-channel EPG fetches (loadEpgForMergedChannels)
            // avoids tripping the limit in the first place.
            favorites.forEach { channel ->
                launch {
                    val url = repository.getLiveStreamUrl(channel.streamId)
                    val alive = repository.checkStreamHealth(url)
                    _channelHealth.value = _channelHealth.value + (channel.streamId to alive)
                    // Offline, a failed check is the connection's, not the channel's.
                    if (alive || !com.iptvapp.util.ConnectionGate.excused(appContext)) {
                        repository.recordChannelOutcome(channel.streamId, alive)
                    }
                }
                kotlinx.coroutines.delay(150)
            }
        }
    }

    private var selectedLiveCategoryId: String? = null
    private var selectedVodCategoryId: String? = null
    var inFavoritesMode: Boolean = true
    var lastTabPosition: Int = 0

    private val _currentlyPlayingStreamId = MutableStateFlow<Int>(-1)
    val currentlyPlayingStreamId: StateFlow<Int> = _currentlyPlayingStreamId

    fun setCurrentlyPlaying(streamId: Int) {
        _currentlyPlayingStreamId.value = streamId
    }

    private var channelJob: Job? = null
    private var vodJob: Job? = null
    private var searchJob: Job? = null
    private var seriesSearchJob: Job? = null
    private var guideJob: Job? = null
    private var observerJob: Job? = null

    // Not private — TvHomeActivity needs this to decide whether a long-pressed channel is
    // eligible for the "set custom channel number" dialog (US channels only, see
    // ChannelEntity.customNum's kdoc for why).
    fun isUsCategory(name: String?): Boolean = com.iptvapp.util.CategoryFilters.isUsCategory(name)

    // Matched as a whole token (not just a prefix) — avoids matching category names that
    // merely start with those letters, like "ENTERTAINMENT", "ENCORE", or "USA NETWORK".
    // Experimental: depends entirely on the provider's own naming convention, which varies
    // a lot — "US" added after "EN" alone didn't match anything on this provider's catalog.
    private fun isEnglishCategory(name: String?): Boolean = com.iptvapp.util.CategoryLanguage.isEnglish(name)

    fun loadAll() {
        // Start DB observers immediately so cached data shows at once
        observerJob?.cancel()
        startCombinedLiveCategories()
        observerJob = viewModelScope.launch {
            launch {
                repository.inGroupOrder(repository.getLiveCategories(), -1, "live") { it.categoryId }
                    .combine(prefs.usaOnlyChannels) { categories, usaOnly ->
                        if (usaOnly) categories.filter { isUsCategory(it.categoryName) }
                        else categories
                    }
                    .collectLatest { filtered ->
                        val favCategoryIds = repository.getFavoriteLiveCategoryIds().first()
                        val sorted = filtered.sortedWith(compareByDescending { it.categoryId in favCategoryIds })
                        _liveCategories.value = sorted
                        updateFavoriteCategories(filtered)
                        if (!inFavoritesMode && filtered.isNotEmpty()) {
                            val currentValid = filtered.any { it.categoryId == selectedLiveCategoryId }
                            if (!currentValid) selectLiveCategory(filtered.first().categoryId)
                        }
                    }
            }
            launch {
                combine(
                    repository.getFavoriteChannels(),
                    repository.getMergedAllFavorites(),
                    _liveCategories
                ) { primary, merged, cats ->
                    val namesById = cats.associate { it.categoryId to it.categoryName }
                    // Live nicknames, not each row's own (possibly stale) serverNickname column —
                    // see CombinedFavorite.Merged's kdoc for why.
                    val liveNicknames = repository.getMergedServerNicknames()
                    val primaryNickname = primaryNicknameLabel()
                    mergeByFavOrder(
                        primary.map { CombinedFavorite.Primary(it, namesById[it.categoryId], primaryNickname) },
                        merged.map { CombinedFavorite.Merged(it, liveNicknames[it.serverIndex]) }
                    )
                }.collectLatest { rows ->
                    if (!inFavoritesMode) _combinedFavorites.value = rows
                }
            }
            launch {
                // "USA Channels Only" is a live-TV concept (categories tagged "US|..." by the
                // provider) — movie/series categories aren't tagged that way at all, so
                // applying the same filter here was wiping out the entire VOD category list
                // whenever the toggle was on.
                repository.inGroupOrder(repository.getVodCategories(), -1, "vod") { it.categoryId }
                    .combine(prefs.englishOnlyMovies) { categories, englishOnly ->
                        if (englishOnly) categories.filter { isEnglishCategory(it.categoryName) }
                        else categories
                    }
                    .collectLatest { _vodCategories.value = it }
            }
            launch { repository.loadsByGroup().collectLatest { _loadsByGroup.value = it } }
            launch { combine(repository.groupTitles("vod"), repository.groupTitles("series")) { v, s -> mapOf("vod" to v, "series" to s) }.collect { _groupTitles.value = it } }
            launch {
                repository.inGroupOrder(repository.getSeriesCategories(), -1, "series") { it.categoryId }
                    .combine(prefs.englishOnlyMovies) { categories, englishOnly ->
                        if (englishOnly) categories.filter { isEnglishCategory(it.categoryName) } else categories
                    }
                    .collectLatest { _seriesGroups.value = it }
            }
            launch {
                // First page only. The full movie and series catalogs are tens of thousands of
                // rows; pulling them in here made every cold start pay for screens the user
                // has not opened. ensureVodCatalog / ensureSeriesCatalog start those when a
                // Movies or Series screen actually opens.
                repository.getVodFirstPage().collectLatest { _vodFirstPage.value = it }
            }
            launch {
                repository.getInProgressVod().collectLatest { _continueWatching.value = it }
            }
            launch {
                repository.getInProgressSeries().collectLatest { _inProgressSeries.value = it }
            }
            launch {
                repository.getWatchHistoryVod().collectLatest { _watchHistoryVod.value = it }
            }
            launch {
                repository.getWatchHistoryEpisodes().collectLatest { _watchHistoryEpisodes.value = it }
            }
            launch {
                repository.getRecentlyAddedVod().collectLatest { _recentlyAddedVod.value = it }
            }
            launch {
                repository.getRecentlyAddedMergedVod().collectLatest { _recentlyAddedMergedVod.value = it }
            }
            launch {
                repository.getSeriesIdsWithProgress().collectLatest { seriesIdsWithProgress = it.toSet() }
            }
            launch {
                repository.getRecentChannels().collectLatest { _recentChannels.value = it }
            }
            launch {
                repository.getMergedServerSummaries().collectLatest { _mergedServers.value = it }
            }
            launch {
                repository.getFavoriteFolders().collectLatest { _favoriteFolders.value = it }
            }
            launch {
                repository.getFavoriteCountsByFolder().collectLatest { _favoriteFolderCounts.value = it }
            }
            launch {
                repository.getMergedFavoriteCountsByFolder().collectLatest { _mergedFavoriteFolderCounts.value = it }
            }
        }

        // Network sync: always fetch if cache is empty; skip if fetched within last 4 hours.
        // VOD/series catalogs can be huge (100k+ items on some providers) — only auto-fetch
        // those on first run (table empty), never repeatedly in the background. Manual
        // refresh (refreshNow) always re-fetches everything since that's an explicit ask.
        viewModelScope.launch {
            // No categories with channels present: a provider change cleared them and they were
            // never fetched again, which left Live and its categories empty. Treat as empty.
            val isEmpty = repository.getChannelCount() == 0 || repository.getLiveCategoryCount() == 0
            val isStale = repository.isChannelCacheStale()
            // First-time setup loaded the live channels itself (so they could be watched at once)
            // and left the rest of the first load — movie / series categories and catalogs — here.
            val setupLeftRest = prefs.firstSetupCatalogPendingNow()
            if (!isEmpty && !isStale && !setupLeftRest) return@launch
            if (isEmpty) _loading.value = true
            // Setup stays pending until every download worked, so a failed one is retried at the
            // next Home launch instead of waiting for the cache to go stale (a few times; see
            // PreferencesManager.finishFirstSetupCatalogTry).
            val failed = java.util.concurrent.atomic.AtomicBoolean(false)
            fun note(r: com.iptvapp.util.Resource<*>) {
                // Too big for this device: said once, and not tried again on its own for a week.
                if ((r as? com.iptvapp.util.Resource.Error)?.cause is com.iptvapp.data.api.CatalogTooBig) r.keptCatalogMessage()?.let { _channelLoadError.trySend(it) }
                else if (r !is com.iptvapp.util.Resource.Success) failed.set(true)
            }
            if (!isEmpty && !isStale) {
                try {
                    coroutineScope {
                        launch { note(repository.fetchVodCategories()) }
                        launch { note(repository.fetchSeriesCategories()) }
                    }
                    rebuildSmartGroupsAfterCatalog()
                    if (repository.getVodCount() == 0 && !repository.catalogWasTooBig("movie")) {
                        note(repository.fetchVodStreams { saved, total ->
                            _syncProgress.value = "Loading movies… $saved/$total" to (saved * 100 / total.coerceAtLeast(1))
                        })
                    }
                    if (repository.getSeriesCount() == 0 && !repository.catalogWasTooBig("series")) {
                        note(repository.fetchSeries { saved, total ->
                            _syncProgress.value = "Loading series… $saved/$total" to (saved * 100 / total.coerceAtLeast(1))
                        })
                    }
                    prefs.finishFirstSetupCatalogTry(failed.get())
                } finally {
                    _syncProgress.value = null
                    _loading.value = false
                }
                return@launch
            }
            try {
                // fetchLiveStreams/fetchLiveCategories/fetchVodCategories/fetchSeriesCategories
                // are each a single unpaginated API call with no per-item progress callback (see
                // fetchVodStreams/fetchSeries below, which DO report progress once their own
                // fetch starts) — without this, _syncProgress stayed null for the whole channel-
                // loading phase, so a user watching this bar saw nothing at all until the Movies
                // fetch began, indistinguishable from the sync not having started/being stuck.
                _syncProgress.value = "Loading channels…" to 0
                coroutineScope {
                    launch { repository.fetchLiveCategories() }
                    launch { reportChannelLoadError(repository.fetchLiveStreams()) }
                    launch { note(repository.fetchVodCategories()) }
                    launch { note(repository.fetchSeriesCategories()) }
                }
                rebuildSmartGroupsAfterCatalog()
                // Run sequentially, after the smaller fetches above finish and their memory
                // is freed — parsing a 100k+ item catalog concurrently with everything else
                // spikes peak memory and can OOM-crash the whole app.
                if (repository.getVodCount() == 0 && !repository.catalogWasTooBig("movie")) {
                    note(repository.fetchVodStreams { saved, total ->
                        _syncProgress.value = "Loading movies… $saved/$total" to (saved * 100 / total.coerceAtLeast(1))
                    })
                }
                if (repository.getSeriesCount() == 0 && !repository.catalogWasTooBig("series")) {
                    note(repository.fetchSeries { saved, total ->
                        _syncProgress.value = "Loading series… $saved/$total" to (saved * 100 / total.coerceAtLeast(1))
                    })
                }
                _syncProgress.value = null
                if (setupLeftRest) prefs.finishFirstSetupCatalogTry(failed.get())
            } finally {
                _loading.value = false
            }
        }
    }

    // A failed channel fetch used to leave an empty list with no explanation — e.g. a provider
    // whose server answers 403 to everything right after switching to it. Emitted once per
    // failed fetch; HomeActivity / TvHomeActivity show it.
    // A Channel, not a SharedFlow: the first fetch runs from init, possibly before the screen collects.
    private val _channelLoadError = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.BUFFERED)
    val channelLoadError: kotlinx.coroutines.flow.Flow<String> = _channelLoadError.receiveAsFlow()

    private suspend fun reportChannelLoadError(result: com.iptvapp.util.Resource<*>) {
        if (result !is com.iptvapp.util.Resource.Error) return
        result.keptCatalogMessage()?.let { _channelLoadError.trySend(it); return }
        val nick = prefs.serverNickname.first().ifBlank { "your provider" }
        _channelLoadError.trySend("Couldn't load channels from $nick (${result.message}). Check its server address and login in Settings → Channels & Guide.")
    }

    // Manual "↻ Refresh" on the Live tab — deliberately live-channels-only. Movies/Series have
    // their own dedicated refresh buttons (Settings' btnRefreshMovies/btnRefreshSeries, and TV's
    // equivalents); bundling a full VOD/series re-fetch into every live-channel refresh made
    // this button silently do far more than its label/toast ("Refreshing channels…") implied.
    fun refreshNow() {
        viewModelScope.launch {
            _loading.value = true
            try {
                coroutineScope {
                    launch { repository.fetchLiveCategories() }
                    launch { reportChannelLoadError(repository.fetchLiveStreams()) }
                }
                rebuildSmartGroupsAfterCatalog()
            } finally {
                _loading.value = false
            }
        }
    }

    // Backs the refresh button on TvHomeActivity's full-screen Movies grid — same fetch pair
    // TvSettingsActivity's "Show Movies Tab" row and phone Settings' btnRefreshMovies already use
    // (fetchVodCategories + fetchVodStreams), just reachable from within Movies itself instead of
    // requiring a trip to Settings. onDone reports the same "N titles"/failure outcome those two
    // already show via a toast, so the caller doesn't need to know Resource's shape.
    fun refreshMovies(onDone: (message: String) -> Unit) {
        viewModelScope.launch {
            _loading.value = true
            try {
                // Replaced by a newer refresh or a provider switch: not a failure, and the titles
                // download it led to is now someone else's job.
                val result = repository.fetchVodCategories().takeIf { it.wasSuperseded() }
                    ?: repository.fetchVodStreams()
                val msg = if (result is com.iptvapp.util.Resource.Success)
                    "Movies refreshed (${result.data?.size ?: 0} titles)"
                else if (result.wasSuperseded()) "Movies refresh replaced by a newer one"
                else result.keptCatalogMessage() ?: "Failed — server timeout or no content"
                onDone(msg)
            } finally {
                _loading.value = false
            }
            if (_loadsByGroup.value) openMovieGroup?.let { openGroup("vod", it) }
        }
    }

    // Same shape as refreshMovies — backs the refresh button on TvHomeActivity's full-screen
    // Series grid, reusing the same fetchSeries() call TvSettingsActivity's "Show Series Tab"
    // row and phone Settings already use (a single call handles both categories and streams for
    // series, unlike Movies' fetchVodCategories/fetchVodStreams pair).
    fun refreshSeries(onDone: (message: String) -> Unit) {
        viewModelScope.launch {
            _loading.value = true
            try {
                val result = repository.fetchSeries()
                val msg = if (result is com.iptvapp.util.Resource.Success)
                    "Series refreshed (${result.data?.size ?: 0} titles)"
                else if (result.wasSuperseded()) "Series refresh replaced by a newer one"
                else result.keptCatalogMessage() ?: "Failed — server timeout or no content"
                onDone(msg)
            } finally {
                _loading.value = false
            }
            if (_loadsByGroup.value) openSeriesGroup?.let { openGroup("series", it) }
        }
    }

    private suspend fun updateFavoriteCategories(categories: List<CategoryEntity>) {
        val favoriteIds = repository.getFavoriteLiveCategoryIds().first()
        _favoriteLiveCategories.value = categories.filter { it.categoryId in favoriteIds }
    }

    enum class ChannelSort { DEFAULT, NAME_AZ, MOST_WATCHED, RECENTLY_WATCHED, MOST_RELIABLE }

    private val _channelSort = MutableStateFlow(ChannelSort.DEFAULT)
    val channelSort: StateFlow<ChannelSort> = _channelSort

    // Cached synchronously so applySortToChannels (called inline from collectLatest blocks)
    // doesn't need to suspend — refreshed whenever reliability sort is selected and whenever
    // new outcome data is recorded, so it doesn't need a full app restart to catch up.
    private var reliabilityCache: Map<Int, Int> = emptyMap()

    private suspend fun refreshReliabilityCache() {
        reliabilityCache = repository.getAllReliabilityPercents()
    }

    init {
        // Followed, not read once: the order is chosen in Personalize MKTV while Home stays open.
        viewModelScope.launch {
            var first = true
            prefs.channelSortMode.distinctUntilChanged().collect { saved ->
                val sort = ChannelSort.values().getOrElse(saved) { ChannelSort.DEFAULT }
                val changed = sort != _channelSort.value
                _channelSort.value = sort
                if (sort == ChannelSort.MOST_RELIABLE) refreshReliabilityCache()
                if (!first && changed) {
                    // The combined Live/Categories list (category or search) re-sorts itself and
                    // keeps what's open; only the plain primary list needs reloading.
                    if (combinedLiveChannelsJob?.isActive == true) sortChanges.value++ else reloadCurrentLiveCategory()
                }
                first = false
            }
        }
        // One-time backfill for channels favorited before v5.65's auto-numbering existed — see
        // XtreamRepository.backfillFavoriteChannelNumbers's kdoc. Flag ensures this never repeats.
        viewModelScope.launch {
            if (!prefs.favoriteNumbersBackfilled.first()) {
                repository.backfillFavoriteChannelNumbers()
                prefs.setFavoriteNumbersBackfilled(true)
            }
        }
        viewModelScope.launch {
            combine(prefs.smartChannelDisplay, prefs.smartAutoBackup) { display, backup ->
                display == com.iptvapp.util.SmartChannels.DISPLAY_GROUP ||
                    backup == com.iptvapp.util.SmartChannels.BACKUP_ON
            }.distinctUntilChanged().collectLatest { needed ->
                if (needed) smartChannels.scheduleRebuild(viewModelScope)
                else smartChannels.cancelRebuild()
            }
        }
    }

    fun cycleSort() {
        val next = ChannelSort.values().let { it[(it.indexOf(_channelSort.value) + 1) % it.size] }
        _channelSort.value = next
        viewModelScope.launch {
            prefs.setChannelSortMode(ChannelSort.values().indexOf(next))
            if (next == ChannelSort.MOST_RELIABLE) refreshReliabilityCache()
            reloadCurrentLiveCategory()
        }
    }

    fun setSortMode(index: Int) {
        _channelSort.value = ChannelSort.values().getOrElse(index) { ChannelSort.DEFAULT }
        viewModelScope.launch {
            if (_channelSort.value == ChannelSort.MOST_RELIABLE) refreshReliabilityCache()
            reloadCurrentLiveCategory()
        }
    }

    private fun applySortToChannels(list: List<ChannelEntity>): List<ChannelEntity> = when (_channelSort.value) {
        ChannelSort.DEFAULT -> list
        ChannelSort.NAME_AZ -> list.sortedBy { it.name.lowercase() }
        ChannelSort.MOST_WATCHED -> list.sortedByDescending { it.viewCount }
        ChannelSort.RECENTLY_WATCHED -> list.sortedByDescending { it.lastWatched ?: 0L }
        // Channels with no recorded outcomes yet default to 100 (treated as good) so a
        // channel simply hasn't been tried isn't unfairly buried below ones proven flaky.
        ChannelSort.MOST_RELIABLE -> list.sortedByDescending { reliabilityCache[it.streamId] ?: 100 }
    }

    enum class VodSort { DEFAULT, RATING_DESC, YEAR_NEWEST, YEAR_OLDEST, RECENTLY_ADDED }

    private val _vodSort = MutableStateFlow(VodSort.DEFAULT)
    val vodSort: StateFlow<VodSort> = _vodSort

    fun setVodSort(mode: VodSort) { _vodSort.value = mode }

    // Merged/Providers Movies had no sort concept at all before this — same VodSort enum/options
    // (Rating/Year Newest/Year Oldest/Recently Added), kept as a separate state flow from
    // primary Movies' _vodSort since they're independent lists a user could want sorted
    // differently.
    private val _mergedVodSort = MutableStateFlow(VodSort.DEFAULT)
    val mergedVodSort: StateFlow<VodSort> = _mergedVodSort

    fun setMergedVodSort(mode: VodSort) { _mergedVodSort.value = mode }

    fun applyMergedVodSort(list: List<com.iptvapp.data.local.entities.MergedVodEntity>): List<com.iptvapp.data.local.entities.MergedVodEntity> {
        val (favorited, rest) = list.partition { it.isFavorite }
        val (started, untouched) = rest.partition { it.watchedMs > 0 }
        val sortedFavorited = favorited.sortedByDescending { it.watchedMs }
        val sortedStarted = started.sortedByDescending { it.watchedMs }
        val sortedRest = when (_mergedVodSort.value) {
            VodSort.DEFAULT -> untouched
            VodSort.RATING_DESC -> untouched.sortedByDescending { it.rating?.toDoubleOrNull() ?: -1.0 }
            VodSort.YEAR_NEWEST -> untouched.sortedByDescending { yearFromTitle(it.name) ?: -1 }
            VodSort.YEAR_OLDEST -> untouched.sortedBy { yearFromTitle(it.name) ?: Int.MAX_VALUE }
            VodSort.RECENTLY_ADDED -> untouched.sortedByDescending { it.added?.toLongOrNull() ?: 0L }
        }
        return sortedFavorited + sortedStarted + sortedRest
    }

    /** Best-effort year parse from a title like "Jurassic Park (1993)" — providers embed it
     * in the name; there's no separate year field. Returns null if the title has none. */
    fun yearFromTitle(name: String): Int? =
        Regex("""\((\d{4})\)\s*$""").find(name.trim())?.groupValues?.get(1)?.toIntOrNull()

    // Quick-access primary-provider connection check (Favorites' long-press-Refresh) — reuses
    // the exact same multi-provider test Settings > Provider Speed Test runs, just filtered to
    // serverIndex -1. A dedicated single-server test wasn't worth building since the primary is
    // already included in every runSpeedTestForAllProviders() call.
    suspend fun testPrimaryProviderSpeed(): XtreamRepository.ProviderSpeedTestResult {
        val results = repository.runSpeedTestForAllProviders()
        return results.firstOrNull { it.serverIndex == -1 }
            ?: XtreamRepository.ProviderSpeedTestResult(-1, "Primary", "", null, 0, null, "Not configured")
    }

    // Favorited movies float to the very top (a favorite is a deliberate bookmark, so it
    // outranks "you happened to start watching this"), then movies with any watch progress
    // (started or finished), then everything else — the chosen sort only orders within each
    // bucket. Most recently watched comes first within the "in progress" bucket so a movie
    // picked up again stays near the top instead of jumping around. Favoriting previously did
    // nothing visible anywhere in the list — this was the missing half of that feature.
    fun applyVodSort(list: List<VodEntity>): List<VodEntity> {
        val (favorited, rest) = list.partition { it.isFavorite }
        val (started, untouched) = rest.partition { it.watchedMs > 0 }
        val sortedFavorited = favorited.sortedByDescending { it.watchedMs }
        val sortedStarted = started.sortedByDescending { it.watchedMs }
        val sortedRest = when (_vodSort.value) {
            VodSort.DEFAULT -> untouched
            VodSort.RATING_DESC -> untouched.sortedByDescending { it.rating?.toDoubleOrNull() ?: -1.0 }
            VodSort.YEAR_NEWEST -> untouched.sortedByDescending { yearFromTitle(it.name) ?: -1 }
            VodSort.YEAR_OLDEST -> untouched.sortedBy { yearFromTitle(it.name) ?: Int.MAX_VALUE }
            VodSort.RECENTLY_ADDED -> untouched.sortedByDescending { it.added?.toLongOrNull() ?: 0L }
        }
        return sortedFavorited + sortedStarted + sortedRest
    }

    enum class SeriesSort { DEFAULT, RATING_DESC, YEAR_NEWEST, YEAR_OLDEST, RECENTLY_ADDED }

    private val _seriesSort = MutableStateFlow(SeriesSort.DEFAULT)
    val seriesSort: StateFlow<SeriesSort> = _seriesSort

    fun setSeriesSort(mode: SeriesSort) { _seriesSort.value = mode }

    // Populated from EpisodeWatchedDao.getSeriesIdsWithProgress() — series-level watch progress
    // now lives per-episode (episode_watched), not on SeriesEntity itself, so this cache is
    // what applySeriesSort uses to float watching/watched shows to the top.
    private var seriesIdsWithProgress: Set<Int> = emptySet()

    // Series has no "added" timestamp field from the provider (unlike VOD) — cachedAt (when
    // this app synced the row) is the closest available proxy for "recently added".
    // Same favorites-first priority as applyVodSort — favoriting previously did nothing visible
    // here either.
    fun applySeriesSort(list: List<SeriesEntity>): List<SeriesEntity> {
        val (favorited, rest) = list.partition { it.isFavorite }
        val (started, untouched) = rest.partition { it.seriesId in seriesIdsWithProgress }
        val sortedRest = when (_seriesSort.value) {
            SeriesSort.DEFAULT -> untouched
            SeriesSort.RATING_DESC -> untouched.sortedByDescending { it.rating?.toDoubleOrNull() ?: -1.0 }
            SeriesSort.YEAR_NEWEST -> untouched.sortedByDescending { yearFromTitle(it.name) ?: -1 }
            SeriesSort.YEAR_OLDEST -> untouched.sortedBy { yearFromTitle(it.name) ?: Int.MAX_VALUE }
            SeriesSort.RECENTLY_ADDED -> untouched.sortedByDescending { it.cachedAt }
        }
        return favorited + started + sortedRest
    }

    fun hasSelectedCategory(): Boolean = selectedLiveCategoryId != null

    fun selectLiveCategory(categoryId: String) {
        inFavoritesMode = false
        selectedLiveCategoryId = categoryId
        searchJob?.cancel()
        channelJob?.cancel()
        channelJob = viewModelScope.launch {
            val owner = coroutineContext[Job]
            repository.getChannelsByCategory(categoryId).combine(prefs.combineDuplicates) { list, on -> list to on }
                .combine(prefs.smartChannelDisplay) { pair, smart -> Triple(pair.first, pair.second, smart) }
                .combine(smartShapeChanges) { state, _ -> state }
                .collectLatest { (list, on, smart) ->
                val presented = HashMap<String, String>()
                val collapsed = shapeCategory(
                    list,
                    on,
                    smart == com.iptvapp.util.SmartChannels.DISPLAY_GROUP,
                    { c -> -1 to c.streamId },
                    { c -> c.name },
                    { c -> c.epgChannelId.orEmpty() },
                ) { row, groupId, favorite ->
                    if (groupId != null) presented["-1:${row.streamId}"] = groupId
                    if (groupId == null) row else row.copy(isFavorite = favorite)
                }
                replacePresentedGroups(presented)
                val shown = applySortToChannels(collapsed.list)
                primaryCounts.value = Counted(shown, collapsed.counts, owner)
                _duplicateCountsChanged.value++
                _channels.value = shown
            }
        }
        channelJob?.retiresDuplicateCounts()
    }

    fun selectFavCategory(categoryId: String) {
        inFavoritesMode = true
        searchJob?.cancel()
        channelJob?.cancel()
        channelJob = viewModelScope.launch {
            repository.getChannelsByCategory(categoryId).collectLatest {
                _channels.value = it
            }
        }
    }

    private var vodCatalogJob: Job? = null
    private var seriesCatalogJob: Job? = null

    /** Full movie catalog. Not started at boot — see loadAll. */
    fun ensureVodCatalog() {
        if (vodCatalogJob?.isActive == true) return
        vodJob?.cancel()
        vodCatalogJob = viewModelScope.launch {
            repository.getAllVod().collectLatest { _vod.value = it }
        }
    }

    /** Full series catalog, with the English-only filter applied the same way loadAll used to. */
    fun ensureSeriesCatalog() {
        if (seriesCatalogJob?.isActive == true) return
        seriesSearchJob?.cancel()
        seriesCatalogJob = viewModelScope.launch {
            combine(
                repository.getAllSeries(), repository.getSeriesCategories(), prefs.englishOnlyMovies
            ) { series, categories, englishOnly ->
                if (!englishOnly) return@combine series
                val englishCategoryIds = categories.filter { isEnglishCategory(it.categoryName) }
                    .map { it.categoryId }.toSet()
                series.filter { it.categoryId in englishCategoryIds }
            }.collectLatest { _series.value = it }
        }
    }

    fun selectVodCategory(categoryId: String) {
        selectedVodCategoryId = categoryId
        openGroup("vod", categoryId)
        vodCatalogJob?.cancel()
        vodJob?.cancel()
        vodJob = viewModelScope.launch {
            repository.getVodByCategory(categoryId).collectLatest {
                _vod.value = it
            }
        }
    }

    // Pinned "★ Favorites" entry at the top of the primary Movies category list — same concept
    // as merged/Providers Movies' own top-level Favorites row (selectMergedVodAllFavoritesAcrossServers),
    // just adapted for primary Movies' flat category-list UI instead of a server picker.
    fun selectVodFavorites() {
        selectedVodCategoryId = null
        vodCatalogJob?.cancel()
        vodJob?.cancel()
        vodJob = viewModelScope.launch {
            repository.getFavoriteVod().collectLatest {
                _vod.value = it
            }
        }
    }

    // Pinned "★ Watched" entry alongside "★ Favorites" above — same mechanism, backed by
    // watchHistoryVod (movies >=95% watched) instead of favorited movies.
    fun selectVodWatched() {
        selectedVodCategoryId = null
        vodCatalogJob?.cancel()
        vodJob?.cancel()
        vodJob = viewModelScope.launch {
            watchHistoryVod.collectLatest {
                _vod.value = it
            }
        }
    }

    // "Because You Watched" — recommends unwatched movies sharing a provider category with
    // whatever's in watch history, most-recently-watched category first. VodEntity has no
    // separate genre field (unlike SeriesEntity), so categoryId is the closest available
    // matching signal — two movies filed under the same provider category are the strongest
    // "similar" signal actually available locally, without a network call. Pinned alongside
    // "★ Favorites"/"★ Watched" the same way, only shown once there's real watch history to
    // build recommendations from.
    fun selectVodBecauseYouWatched() {
        selectedVodCategoryId = null
        vodCatalogJob?.cancel()
        vodJob?.cancel()
        vodJob = viewModelScope.launch {
            combine(watchHistoryVod, repository.getAllVod()) { history, catalog -> history to catalog }
                .collectLatest { (history, catalog) ->
                    _vod.value = computeBecauseYouWatchedVod(history, catalog)
                }
        }
    }

    // Not private — TvHomeActivity's Movies full-screen browse (a chip-filtered grid rather
    // than phone's pinned-category-row UI) calls this directly with current snapshots to build
    // its own "Because You Watched" chip, same as it already does for watchHistoryVod/Episodes.
    fun computeBecauseYouWatchedVod(history: List<VodEntity>, catalog: List<VodEntity>): List<VodEntity> {
        if (history.isEmpty()) return emptyList()
        // Most-recently-watched category first (history is already ordered newest-first).
        val watchedCategoryIds = history.mapNotNull { it.categoryId }.distinct()
        val watchedStreamIds = history.map { it.streamId }.toSet()
        if (watchedCategoryIds.isEmpty()) return emptyList()
        val byCategory = catalog.filter { it.categoryId in watchedCategoryIds && it.streamId !in watchedStreamIds }
            .groupBy { it.categoryId }
        return watchedCategoryIds.flatMap { byCategory[it].orEmpty() }.distinctBy { it.streamId }
    }

    // Series equivalent — SeriesEntity DOES have a real "genre" field (comma-separated tags
    // straight from the provider), so this uses GenreBuckets' keyword matching instead of raw
    // categoryId equality, same as the Series tab's own genre chips already do.
    fun computeBecauseYouWatchedSeries(): List<SeriesEntity> {
        val watched = watchHistoryEpisodes.value
        if (watched.isEmpty()) return emptyList()
        val watchedSeriesIds = watched.map { it.seriesId }.toSet()
        val watchedSeries = series.value.filter { it.seriesId in watchedSeriesIds }
        val watchedBuckets = watchedSeries.flatMap { com.iptvapp.util.GenreBuckets.bucketsFor(it.genre?.split(",").orEmpty()) }.toSet()
        if (watchedBuckets.isEmpty()) return emptyList()
        return series.value.filter { s ->
            s.seriesId !in watchedSeriesIds &&
                com.iptvapp.util.GenreBuckets.bucketsFor(s.genre?.split(",").orEmpty()).any { it in watchedBuckets }
        }
    }

    // ── Guide text for the primary channel list ─────────────────────────────────────────────
    // One owner for the list's guide work (v7.19): every call used to launch its own batch of up
    // to 50 provider requests that nothing tracked or cancelled. TvHome asked every 30 s and on
    // every list emission, the phone every 60 s (backgrounded too) — overlapping batches, the same
    // channels fetched again and again whether or not their guide was already there, an obsolete
    // batch overwriting the current list's text when it finished, and a failing provider retried
    // on every tick. Now:
    //  - [epgLoadJob] is the only batch; a new list cancels it, the same list leaves it be;
    //  - a channel is fetched only when its stored guide runs out within EPG_COVERAGE_AHEAD_SEC
    //    and it wasn't tried in the last EPG_RETRY_AFTER_MS (failures included, so a failing or
    //    rate-limiting provider isn't hammered); attempts are forgotten when the provider changes;
    //  - the clock ticks only redraw times and progress from the stored guide (refreshEpgDisplay).
    private var epgLoadJob: Job? = null
    private var epgLoadIds: List<Int> = emptyList()
    private var epgDisplayJob: Job? = null
    private var epgDisplayChannels: List<ChannelEntity> = emptyList()
    private val epgLastAttemptMs = HashMap<Int, Long>()
    private var epgAttemptsProvider: String? = null

    /** Shows the guide for [channels] now from what's stored, then tops up — from the provider —
     * the channels near the top of the list whose stored guide is missing or running out. */
    fun loadEpgForChannels(channels: List<ChannelEntity>) {
        epgDisplayChannels = channels
        startEpgLoad(channels)
    }

    /** For clock ticks: redraws now/next, time left and progress for the list on screen from the
     * stored guide. Reaches the provider only for channels whose guide has run out (and weren't
     * tried recently) — normally not at all — and resumes an other-provider guide load that a
     * screen leaving cut short. */
    fun refreshEpgDisplay() {
        if (!mergedEpgFinished && mergedEpgJob?.isActive != true) loadEpgForMergedChannels(mergedEpgChannels)
        if (epgDisplayChannels.isEmpty()) return
        startEpgLoad(epgDisplayChannels)
    }

    /** Leaving the screen: provider requests stop with it (the stored guide stays on show). */
    fun cancelEpgLoads() {
        epgLoadJob?.cancel()
        epgDisplayJob?.cancel()
        mergedEpgJob?.cancel()
    }

    private fun startEpgLoad(channels: List<ChannelEntity>) {
        val ids = channels.map { it.streamId }
        if (epgLoadJob?.isActive == true && ids == epgLoadIds) {
            // Same list, its batch still going (a re-emission, a tick): just redraw meanwhile.
            epgDisplayJob?.cancel()
            epgDisplayJob = viewModelScope.launch { publishEpgDisplay(channels) }
            return
        }
        if (epgLoadJob?.isActive == true && com.iptvapp.BuildConfig.DEBUG) {
            android.util.Log.d("EpgLoad", "cancelled the previous batch (list changed: ${epgLoadIds.size} -> ${ids.size} channels)")
        }
        epgLoadJob?.cancel()
        epgDisplayJob?.cancel()
        epgLoadIds = ids
        epgLoadJob = viewModelScope.launch {
            if (channels.isEmpty()) {
                _channelEpgText.value = emptyMap()
                _channelEpgProgress.value = emptyMap()
                _channelEpgNextText.value = emptyMap()
                return@launch
            }

            // Show whatever's already in the DB immediately — don't make the guide text wait
            // on the network prefetch below, which is deliberately paced and can take
            // several seconds on a slow or rate-limit-sensitive provider.
            val coveredUntil = publishEpgDisplay(channels)

            // Attempts belong to one provider: a switch (or new login) starts clean, and a batch
            // stops as soon as the provider it was built for isn't the current one.
            val provider = prefs.credentials.first().let { "${it.serverUrl}|${it.username}" }
            if (provider != epgAttemptsProvider) {
                epgLastAttemptMs.clear()
                epgAttemptsProvider = provider
            }

            // Only a bounded window near the top of the list is ever fetched per channel — one
            // API call per channel for a whole large category would flood the server; the
            // periodic XMLTV refresh keeps the rest. The DISPLAYED text above still covers every
            // channel in the list from whatever's stored.
            val nowMs = System.currentTimeMillis()
            // Under heavy pressure the stored guide is shown and the network prefetch waits for the next pass.
            if (!com.iptvapp.perf.AdaptivePerformance.allowsPrefetch()) {
                com.iptvapp.perf.AdaptivePerformance.Counters.prefetchesSkipped.incrementAndGet()
                return@launch
            }
            val window = ids.take(EPG_FETCH_WINDOW).distinct()
            val toFetch = window.filter { id ->
                (coveredUntil[id] ?: 0L) < nowMs / 1000 + EPG_COVERAGE_AHEAD_SEC &&
                    nowMs - (epgLastAttemptMs[id] ?: 0L) >= EPG_RETRY_AFTER_MS
            }
            if (com.iptvapp.BuildConfig.DEBUG) {
                android.util.Log.d("EpgLoad", "batch start: ${channels.size} channels, ${window.size} in window, ${toFetch.size} to fetch, ${window.size - toFetch.size} skipped (guide stored or tried recently)")
            }
            if (toFetch.isEmpty()) return@launch

            var fetched = 0
            for (id in toFetch) {
                if (prefs.credentials.first().let { "${it.serverUrl}|${it.username}" } != provider) {
                    if (com.iptvapp.BuildConfig.DEBUG) android.util.Log.d("EpgLoad", "batch stopped: the provider changed")
                    return@launch
                }
                repository.fetchEpg(id)
                // fetchEpg reports a cancelled request as an ordinary failure; this makes it what
                // it is — the batch ends here and the cut-off channel isn't marked as tried.
                ensureActive()
                epgLastAttemptMs[id] = System.currentTimeMillis()
                fetched++
                // A 429 storm on a real provider (tv.media4u.top) showed back-to-back calls with
                // zero pacing trip Cloudflare rate-limiting — which then also blocked a playback
                // request landing moments later. A small gap keeps this under per-IP burst limits.
                kotlinx.coroutines.delay(150)
            }
            publishEpgDisplay(channels)
            if (com.iptvapp.BuildConfig.DEBUG) android.util.Log.d("EpgLoad", "batch done: $fetched fetched")
            // New listings may hold a favorite team's game: schedule its alert (guide refresh may be off).
            if (fetched > 0) launch(kotlinx.coroutines.Dispatchers.IO) { com.iptvapp.util.GameAlerts.schedule(appContext, db, prefs) }
        }
    }

    /** Publishes now/next text, time left and progress for [channels] from the stored guide, and
     * returns how far ahead each channel's stored guide reaches (latest stop time, epoch seconds; 0
     * when nothing stored is on now). */
    // When what is on started and ends (epoch seconds), by "primary:<id>" or "<provider>:<id>": how far
    // it is, for the lists' progress bars.
    private val airTimes = java.util.concurrent.ConcurrentHashMap<String, LongRange>()

    /** 0 to 100, or null when nothing in the guide is on for that channel now. */
    fun airProgress(key: String): Int? {
        val t = airTimes[key] ?: return null
        val now = System.currentTimeMillis() / 1000
        if (now !in t || t.last <= t.first) return null
        return ((now - t.first) * 100 / (t.last - t.first)).toInt()
    }

    private suspend fun publishEpgDisplay(channels: List<ChannelEntity>): Map<Int, Long> {
        val ids = channels.map { it.streamId }
        val readAt = System.currentTimeMillis()
        val epgEntries = repository.guideBetween(ids.map { -1 to it }, readAt, readAt + LIST_GUIDE_MS)
        val epgByStream = epgEntries.groupBy { it.streamId }
        val nowSecs = readAt / 1000
        val progressMap = mutableMapOf<Int, Int>()
        val nextTextMap = mutableMapOf<Int, String>()
        _channelEpgText.value = channels.associate { channel ->
            val programs = epgByStream[channel.streamId].orEmpty().sortedBy { it.startTimestamp }
            val now = programs.firstOrNull { it.startTimestamp <= nowSecs && it.stopTimestamp > nowSecs }
            val next = programs.firstOrNull { it.startTimestamp > (now?.stopTimestamp ?: nowSecs) }

            // Compute progress 0-100 for the current program
            val prog = if (now != null && now.stopTimestamp > now.startTimestamp) {
                val elapsed = (nowSecs - now.startTimestamp).coerceAtLeast(0)
                val total = now.stopTimestamp - now.startTimestamp
                ((elapsed * 100L) / total).coerceIn(0, 100).toInt()
            } else 0
            progressMap[channel.streamId] = prog
            if (now != null) airTimes["primary:${channel.streamId}"] = now.startTimestamp..now.stopTimestamp

            // Time remaining suffix
            val minutesLeft = if (now != null) ((now.stopTimestamp - nowSecs) / 60).coerceAtLeast(0) else 0L
            val timeStr = if (now != null && minutesLeft > 0) " (${minutesLeft}m)" else ""

            if (next != null) nextTextMap[channel.streamId] = next.title

            val text = when {
                now != null && next != null -> "NOW: ${now.title}$timeStr  •  NEXT: ${next.title}"
                now != null -> "NOW: ${now.title}$timeStr"
                else -> "—"
            }
            channel.streamId to text
        }
        _channelEpgProgress.value = progressMap
        _channelEpgNextText.value = nextTextMap
        // Only a guide that has something on now counts — future shows alone leave the line blank.
        return epgByStream.mapValues { (_, programs) ->
            if (programs.any { it.startTimestamp <= nowSecs && it.stopTimestamp > nowSecs }) programs.maxOf { it.stopTimestamp } else 0L
        }
    }

    fun reloadCurrentLiveCategory() {
        val current = selectedLiveCategoryId
        if (current != null) {
            selectLiveCategory(current)
        } else {
            channelJob?.cancel()
            channelJob = viewModelScope.launch {
                repository.getAllChannels().collectLatest { _channels.value = it }
            }
        }
    }

    /** One-shot favorites read, independent of the shared `channels` StateFlow. That flow
     * conflates equal consecutive values, so re-entering Favorites without the list actually
     * changing (e.g. after just browsing Live/Categories/Guide) never redelivers it to
     * collectors — this always re-queries so the Activity can reliably scroll to what's
     * playing on every return to the tab, not just the first time. */
    suspend fun getFavoriteChannelsSnapshot(): List<ChannelEntity> = favoriteFlowForSelection().first()

    /** Same one-shot-read reasoning as [getFavoriteChannelsSnapshot], but for the combined
     * (primary + Providers) favorites list shown in the genre-classified Favorites tab. */
    suspend fun getCombinedFavoritesSnapshot(): List<CombinedFavorite> = combinedFavorites.first()

    /** Un-favoriting from the combined list needs to route to whichever underlying table the
     * item actually came from — primary channels vs. a specific server's merged_channels row. */
    fun toggleCombinedFavorite(item: CombinedFavorite) {
        val groupId = when (item) {
            is CombinedFavorite.Primary -> item.smartGroupId
            is CombinedFavorite.Merged -> item.smartGroupId
        }
        if (groupId != null) {
            viewModelScope.launch { smartChannels.toggleGroupFavorite(groupId) }
            return
        }
        when (item) {
            is CombinedFavorite.Primary -> toggleChannelFavorite(item.channel.streamId)
            is CombinedFavorite.Merged -> setMergedChannelFavorite(item.channel, !item.channel.isFavorite)
        }
    }

    fun toggleLiveRowFavorite(row: LiveChannelRow) {
        viewModelScope.launch {
            val groupId = row.smartGroupId
            if (groupId != null && prefs.smartChannelDisplayNow() == com.iptvapp.util.SmartChannels.DISPLAY_GROUP) {
                smartChannels.toggleGroupFavorite(groupId)
                return@launch
            }
            val ch = row.channel
            val merged = row.mergedChannel
            if (ch != null) {
                val wasAlreadyFavorite = repository.isChannelFavorite(ch.streamId)
                repository.toggleChannelFavorite(ch.streamId)
                if (!wasAlreadyFavorite) repository.fetchEpg(ch.streamId)
            } else if (merged != null) {
                repository.setMergedChannelFavorite(merged.serverIndex, merged.streamId, !merged.isFavorite)
            }
        }
    }

    /** Same one-shot-read reasoning as [getFavoriteChannelsSnapshot] but for a specific live
     * category — lets a caller scroll to a channel right after selecting its category without
     * racing the shared `channels` StateFlow's async collectLatest emission. */
    suspend fun getChannelsByCategorySnapshot(categoryId: String): List<ChannelEntity> =
        repository.getChannelsByCategory(categoryId).first()

    fun showFavoriteChannels() = selectFavoriteFolderView(null)

    // Same nickname-or-username fallback XtreamRepository.allConfiguredServers() uses for the
    // primary server — the Favorites tab previously never showed any tag at all on primary
    // favorites (CombinedFavorite.Primary.serverNickname was hardcoded null), which made it hard
    // to tell at a glance which provider a blue-starred favorite actually belonged to once the
    // primary login itself gets swapped between providers over time.
    private suspend fun primaryNicknameLabel(): String {
        val nick = prefs.serverNickname.first()
        return nick.ifBlank { prefs.credentials.first().username }
    }

    // One-shot snapshot of every merged/extra-provider favorite channel, across all providers —
    // used by Mosaic's channel picker so a favorite from a secondary provider can be put in a
    // tile too, not just primary-provider favorites.
    /** Any favorite channel, on any provider. */
    suspend fun hasFavorites(): Boolean = repository.getFavoriteChannels().first().isNotEmpty() || getMergedFavoriteChannelsSnapshot().isNotEmpty()

    suspend fun getMergedFavoriteChannelsSnapshot(): List<com.iptvapp.data.local.entities.MergedChannelEntity> =
        repository.getMergedAllFavorites().first()

    private suspend fun groupFavoriteEntries(
        categoryNames: Map<String, String>,
        primaryNickname: String,
        liveNicknames: Map<Int, String>,
    ): List<CombinedFavorite> {
        val groups = try {
            smartChannels.playbackGroups()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emptyList()
        }
        val out = ArrayList<CombinedFavorite>()
        for (group in groups) {
            if (!group.groupFavorite) continue
            if (group.reviewState != com.iptvapp.util.SmartChannels.VERIFIED &&
                group.reviewState != com.iptvapp.util.SmartChannels.MANUAL
            ) continue
            val member = rankedFavoriteMember(group) ?: continue
            if (member.key.serverIndex == -1) {
                val channel = repository.getChannelById(member.key.streamId) ?: continue
                out += CombinedFavorite.Primary(
                    channel.copy(isFavorite = true),
                    categoryNames[channel.categoryId],
                    primaryNickname,
                    group.id,
                )
            } else {
                val channel = repository.getMergedChannelByIndexAndId(member.key.serverIndex, member.key.streamId) ?: continue
                out += CombinedFavorite.Merged(
                    channel.copy(isFavorite = true),
                    liveNicknames[member.key.serverIndex],
                    group.id,
                )
            }
        }
        return out
    }

    /** Same order as a category row: the pin only wins when the user asked to keep their source. */
    private suspend fun rankedFavoriteMember(group: com.iptvapp.util.SmartChannels.PlaybackGroup): com.iptvapp.util.SmartChannels.Member? {
        val eligible = group.members.filter { it.eligible }
        if (eligible.isEmpty()) return null
        val scores = try {
            repository.feedQuality(eligible.map { it.key.serverIndex to it.key.streamId })
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emptyMap()
        }
        val preferSelected = prefs.smartPreferHealthyNow() == com.iptvapp.util.SmartChannels.PREFER_SELECTED
        val ranked = com.iptvapp.util.SmartChannels.rank(
            eligible.map {
                com.iptvapp.util.SmartChannels.Scored(
                    it.key,
                    it.displayName,
                    scores[it.key.serverIndex to it.key.streamId]?.score,
                    it.userPriority,
                    true,
                )
            },
            preferSelected,
            if (group.hasPreferred) group.preferred else null,
            session = null,
        )
        for (scored in ranked) {
            val member = eligible.firstOrNull { it.key == scored.key } ?: continue
            val live = if (member.key.serverIndex == -1) {
                val channel = repository.getChannelById(member.key.streamId) ?: continue
                com.iptvapp.util.SmartChannels.Source(-1, channel.streamId, channel.name, channel.epgChannelId.orEmpty())
            } else {
                val channel = repository.getMergedChannelByIndexAndId(member.key.serverIndex, member.key.streamId) ?: continue
                com.iptvapp.util.SmartChannels.Source(channel.serverIndex, channel.streamId, channel.name, channel.epgChannelId.orEmpty())
            }
            if (com.iptvapp.util.SmartChannels.isStale(member.epgChannelId, member.nameFingerprint, live)) continue
            return member
        }
        return null
    }

    private fun favoriteFlowForSelection() = when (selectedFavoriteFolder) {
        null -> repository.getFavoriteChannels()
        -1 -> repository.getUnfiledFavorites()
        else -> repository.getFavoritesInFolder(selectedFavoriteFolder!!)
    }

    private fun mergedFavoriteFlowForSelection() = when (selectedFavoriteFolder) {
        null -> repository.getMergedAllFavorites()
        -1 -> repository.getMergedUnfiledFavorites()
        else -> repository.getMergedFavoritesInFolder(selectedFavoriteFolder!!)
    }

    /** Filters within whichever favorites view (All/Unsorted/folder) is currently selected,
     * across BOTH primary and merged/secondary-provider favorites — matches
     * selectFavoriteFolderView's combined source so search never drops channels that were
     * visible a moment before typing. */
    fun searchFavorites(query: String) {
        inFavoritesMode = true
        searchJob?.cancel()
        channelJob?.cancel()
        if (query.isBlank()) {
            selectFavoriteFolderView(selectedFavoriteFolder)
            return
        }
        searchJob = viewModelScope.launch {
            combine(
                favoriteFlowForSelection(),
                mergedFavoriteFlowForSelection(),
                _liveCategories,
                prefs.smartChannelDisplay,
                smartShapeChanges,
            ) { primary, merged, cats, smart, _ ->
                val namesById = cats.associate { it.categoryId to it.categoryName }
                val q = query
                // Digits also find a favorite by the channel number its row shows ("206").
                val number = com.iptvapp.data.channel.ChannelNumbering.numberQuery(q)
                val lcnMode = prefs.lcnModeNow()
                fun primaryMatches(ch: ChannelEntity) =
                    ch.name.contains(q, ignoreCase = true) || ch.streamId.toString().contains(q) ||
                        (number != null && com.iptvapp.data.channel.ChannelNumbering.matchesNumber(lcnMode, ch, number))
                _channels.value = primary.filter(::primaryMatches)
                val liveNicknames = repository.getMergedServerNicknames()
                val primaryNickname = primaryNicknameLabel()
                val rows = mergeByFavOrder(
                    primary.filter(::primaryMatches)
                        .map { CombinedFavorite.Primary(it, namesById[it.categoryId], primaryNickname) },
                    merged.filter { it.name.contains(q, ignoreCase = true) || it.streamId.toString().contains(q) }
                        .map { CombinedFavorite.Merged(it, liveNicknames[it.serverIndex]) }
                )
                val grouped = if (selectedFavoriteFolder == null && smart == com.iptvapp.util.SmartChannels.DISPLAY_GROUP) {
                    groupFavoriteEntries(namesById, primaryNickname, liveNicknames)
                        .filter { it.name.contains(q, ignoreCase = true) }
                } else {
                    emptyList()
                }
                rows + grouped
            }.collectLatest { _combinedFavorites.value = it }
        }
    }

    private class GuideChannels(val primary: List<ChannelEntity>, val others: List<com.iptvapp.data.local.entities.MergedChannelEntity>)

    private suspend fun guideChannels(): GuideChannels {
        val favorites = repository.getFavoriteChannels().first()
        val inCategories = repository.getFavoriteLiveCategoryIds().first().flatMap { repository.getChannelsByCategory(it).first() }
        return GuideChannels((favorites + inCategories).distinctBy { it.streamId }, repository.getMergedAllFavorites().first())
    }

    /** True until the first look at the stored guide is over: nothing can be said about it before that. */
    private val _guideReading = MutableStateFlow(false)
    val guideReading: StateFlow<Boolean> = _guideReading

    // The guide's rows hold about a day around now, which is all the screen shows. The rest of what is
    // stored (another day, a show searched by its title) is read once somebody asks for it.
    private var wholeGuide = false

    /** Every stored day in [guideRows] from here on. Returns when they are there. */
    suspend fun showWholeGuide() {
        if (wholeGuide) return
        wholeGuide = true
        viewModelScope.launch { publishGuide(guideChannels()) }.join()
    }

    /** Puts the stored guide of [channels] on show. False when nothing is stored for any of them. */
    private suspend fun publishGuide(channels: GuideChannels): Boolean {
        val whole = wholeGuide
        val pairs = channels.primary.map { -1 to it.streamId } + channels.others.map { it.serverIndex to it.streamId }
        val now = System.currentTimeMillis()
        val programs = if (whole) repository.guideBetween(pairs, 0L, Long.MAX_VALUE) else repository.guideBetween(pairs, now - GUIDE_BACK_MS, now + GUIDE_AHEAD_MS)
        // Off the main thread: a big favorites list has thousands of programmes.
        val rows = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val byChannel = programs.groupBy { it.serverIndex to it.streamId }
            // A channel whose stored guide has run out still has its row: it can be watched from there.
            val runOut = repository.withStoredGuide(pairs.filter { it !in byChannel })
            fun rowOf(key: Pair<Int, Int>, channel: ChannelEntity?, other: com.iptvapp.data.local.entities.MergedChannelEntity?) =
                if (key in byChannel || key in runOut) GuideRow(channel, other, byChannel[key].orEmpty()) else null
            channels.primary.mapNotNull { rowOf(-1 to it.streamId, it, null) } +
                channels.others.mapNotNull { rowOf(it.serverIndex to it.streamId, null, it) }
        }
        // Asked for every day while this was reading one: that read has the rows.
        if (whole == wholeGuide && rows.isNotEmpty()) _guideRows.value = rows
        return rows.isNotEmpty()
    }

    // forceRefresh bypasses the staleness check below — previously there was no way to force a
    // redo at all: the check only looks at the newest cached EPG stop-timestamp ACROSS EVERY
    // provider combined, so one provider's far-future (even if wrong/mismatched) cached data
    // could mask another provider's genuinely stale or incorrectly-matched rows indefinitely,
    // with no way to force a re-fetch short of reinstalling or clearing app data.
    fun loadGuide(forceRefresh: Boolean = false) {
        guideJob?.cancel()
        _guideReading.value = true
        guideJob = viewModelScope.launch {
            val channels = guideChannels()
            val allChannels = channels.primary
            // Merged/secondary-provider favorites — categories aren't a concept there yet, so
            // just favorited channels, same as the merged "★ Favorites" view elsewhere.
            val mergedFavorites = channels.others

            // Show whatever is cached in the DB immediately — no spinner
            val nothingStored = !publishGuide(channels)

            // Check DB freshness: newest EPG stop timestamp (already in seconds or ms)
            val newestStop = repository.getNewestEpgStop()
            val newestStopMs = if (newestStop != null && newestStop < 100_000_000_000L)
                newestStop * 1000L else newestStop ?: 0L
            val stale = forceRefresh || newestStopMs < System.currentTimeMillis() + 30 * 60 * 1000L

            if (stale && nothingStored) _loading.value = true
            _guideReading.value = false
            if (stale) {
                // The first guide ever: channels appear as their listings arrive, not all at the end.
                val filling = if (!nothingStored) null else launch {
                    while (true) {
                        kotlinx.coroutines.delay(2_000)
                        publishGuide(channels)
                    }
                }
                // Same visible blue bar + "N/Total" text _syncProgress already drives for merged
                // channel/movie/series refreshes — the Guide fetch previously only had the plain
                // indeterminate spinner (_loading), giving no sense of how much was left,
                // especially noticeable with a large favorites list or several merged providers.
                val mergedServerIndices = mergedFavorites.map { it.serverIndex }.distinct()
                val totalUnits = allChannels.size + mergedServerIndices.size + mergedFavorites.size
                val completedUnits = java.util.concurrent.atomic.AtomicInteger(0)
                // Whether any request actually brought data back, so an offline refresh doesn't
                // stamp the "Guide updated" time just because cached rows are still there.
                val anyFetched = java.util.concurrent.atomic.AtomicBoolean(false)
                fun bumpGuideProgress() {
                    val done = completedUnits.incrementAndGet()
                    _syncProgress.value = "Loading guide… $done/${totalUnits.coerceAtLeast(1)}" to (done * 100 / totalUnits.coerceAtLeast(1))
                }
                try {
                    coroutineScope {
                        // Paced (150ms between launches), matching loadEpgForMergedChannels/
                        // checkFavoritesHealth elsewhere — an unpaced parallel burst here
                        // previously caused provider rate-limiting incidents (see HomeViewModel
                        // history), so both the primary and merged-provider fetch loops below
                        // deliberately space requests out instead of firing all at once.
                        allChannels.forEach { ch ->
                            launch {
                                if (repository.fetchEpg(ch.streamId) is com.iptvapp.util.Resource.Success) anyFetched.set(true)
                                bumpGuideProgress()
                            }
                            kotlinx.coroutines.delay(150)
                        }
                        mergedServerIndices.forEach { serverIndex ->
                            launch {
                                if (repository.fetchXmltvEpgForMergedServer(serverIndex) > 0) anyFetched.set(true)
                                bumpGuideProgress()
                            }
                        }
                        mergedFavorites.forEach { ch ->
                            launch {
                                if (repository.fetchMergedEpg(ch.serverIndex, ch.streamId).isNotEmpty()) anyFetched.set(true)
                                bumpGuideProgress()
                            }
                            kotlinx.coroutines.delay(150)
                        }
                    }
                } finally {
                    filling?.cancel()
                    _loading.value = false
                    _syncProgress.value = null
                }
                // Fresh listings from this refresh: check them against the show alerts too (the
                // background EpgRefreshWorker does the same after its own refreshes).
                launch(kotlinx.coroutines.Dispatchers.IO) { com.iptvapp.util.ShowAlerts.scan(appContext, db, prefs) }
                launch(kotlinx.coroutines.Dispatchers.IO) { com.iptvapp.util.GameAlerts.schedule(appContext, db, prefs) }
                // Reload from DB after network fetch and update rows
                if (publishGuide(channels)) {
                    // The guide screen's "Guide updated" time follows this fetch too, not just the worker.
                    if (anyFetched.get()) prefs.setLastEpgRefreshTime(System.currentTimeMillis())
                }
            }
        }
    }
        fun searchChannels(query: String) {
        searchJob?.cancel()
        channelJob?.cancel()
        searchJob = viewModelScope.launch {
            if (query.isBlank()) {
                selectedLiveCategoryId?.let { selectLiveCategory(it) }
            } else {
                replacePresentedGroups(emptyMap())
                repository.searchChannels(query).collectLatest { _channels.value = it }
            }
        }
    }

    fun searchVod(query: String) {
        vodCatalogJob?.cancel()
        vodJob?.cancel()
        vodJob = viewModelScope.launch {
            if (query.isBlank()) {
                selectedVodCategoryId?.let { selectVodCategory(it) }
            } else {
                launch { findOnRoost(query, movies = true) }
                repository.searchVod(query).collectLatest { _vod.value = it }
            }
        }
    }

    fun searchSeries(query: String) {
        seriesSearchJob?.cancel()
        if (query.isBlank()) {
            seriesCatalogJob?.cancel()
            ensureSeriesCatalog()
            return
        }
        seriesCatalogJob?.cancel()
        seriesSearchJob = viewModelScope.launch {
            launch { findOnRoost(query, series = true) }
            repository.searchSeries(query).collectLatest { _series.value = it }
        }
    }

    /**
     * The TV Movies search: movies from the main provider ([GlobalSearchResult.Vod]) and every
     * other provider ([GlobalSearchResult.MergedVod]), best match first. [filter] is the screen's
     * own (its chips, and the main provider's categories it shows); other providers' English-only
     * setting is added here.
     */
    suspend fun searchMoviesEverywhere(query: String, filter: XtreamRepository.MovieSearchFilter): List<GlobalSearchResult> {
        val englishOnly = prefs.englishOnlyMovies.first()
        val withLanguage = if (englishOnly && filter.includeOtherProviders && filter.otherCategoryNames == null) {
            filter.copy(otherCategoryNames = repository.otherProviderMovieCategoryNames().filter { isEnglishCategory(it) })
        } else filter
        val (primary, merged) = repository.searchMoviesEverywhere(query, withLanguage)
        val primaryLabel = prefs.serverNickname.first().ifBlank { "Primary" }
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val hits = primary.map { GlobalSearchResult.Vod(it, primaryLabel) } + merged.map { GlobalSearchResult.MergedVod(it) }
            com.iptvapp.util.MovieSearch.rank(hits, query) {
                when (it) {
                    is GlobalSearchResult.Vod -> it.entity.name
                    is GlobalSearchResult.MergedVod -> it.entity.name
                    else -> ""
                }
            }
        }
    }

    fun showContinueWatching() {
        vodJob?.cancel()
        vodJob = viewModelScope.launch {
            repository.getInProgressVod().collectLatest { _continueWatching.value = it }
        }
    }

    fun toggleChannelFavorite(streamId: Int) {
        viewModelScope.launch {
            if (togglePresentedGroup(-1, streamId)) return@launch
            val wasAlreadyFavorite = repository.isChannelFavorite(streamId)
            repository.toggleChannelFavorite(streamId)
            if (!wasAlreadyFavorite) {
                repository.fetchEpg(streamId)
            }
        }
    }

    /** Grouping reads the saved catalog. It does not start a provider refresh. */
    fun refreshSmartGroups() {
        smartChannels.scheduleRebuild(viewModelScope)
    }

    /** A catalog fetch can reuse a stream id. Rebuild saved groups from the rows now on disk. */
    private fun rebuildSmartGroupsAfterCatalog() {
        viewModelScope.launch {
            val showGroups = prefs.smartChannelDisplayNow() == com.iptvapp.util.SmartChannels.DISPLAY_GROUP
            val backupOn = prefs.smartAutoBackupNow() == com.iptvapp.util.SmartChannels.BACKUP_ON
            if (showGroups || backupOn) smartChannels.scheduleRebuild(viewModelScope)
        }
    }

    // Null clears the override, reverting the channel to sorting/number-jump by its provider num.
    fun setCustomChannelNumber(streamId: Int, customNum: Int?) {
        viewModelScope.launch {
            repository.setCustomChannelNumber(streamId, customNum)
        }
    }

    // The star icon on Movies/Series rows rendered isFavorite correctly but had no click
    // handler wired at all (VodAdapter's onFavoriteClick was a bare {} no-op, SeriesAdapter had
    // no favorite click plumbing whatsoever) — these two make the star actually toggle.
    fun toggleVodFavorite(vod: VodEntity) {
        viewModelScope.launch { repository.setVodFavorite(vod.streamId, !vod.isFavorite) }
    }

    fun toggleSeriesFavorite(series: SeriesEntity) {
        viewModelScope.launch { repository.setSeriesFavorite(series.seriesId, !series.isFavorite) }
    }

    fun setLiveCategoryFavorite(categoryId: String, isFavorite: Boolean) {
        viewModelScope.launch { repository.setLiveCategoryFavorite(categoryId, isFavorite) }
    }

    // Dismiss just hides the row from Continue Watching — resume position is preserved, and the
    // dismissal ends the next time it is watched, here or on a linked device (see WatchState), so
    // resuming playback brings the item right back.
    fun dismissVodFromContinueWatching(streamId: Int) {
        viewModelScope.launch { repository.dismissVodFromContinueWatching(streamId) }
    }

    fun dismissSeriesFromContinueWatching(seriesId: Int) {
        viewModelScope.launch { repository.dismissSeriesFromContinueWatching(seriesId) }
    }

    fun toggleLiveCategoryFavorite(categoryId: String) {
        viewModelScope.launch {
            val favoriteIds = repository.getFavoriteLiveCategoryIds().first()
            repository.setLiveCategoryFavorite(categoryId, categoryId !in favoriteIds)
            updateFavoriteCategories(_liveCategories.value)
        }
    }

    // key is "$serverIndex:$categoryId" (see CategoryAdapter/mergedCategoriesToSynthetic in
    // HomeActivity, which builds the synthetic CategoryEntity.categoryId as this same key so
    // the shared star-rendering `categoryId in favoriteCategoryIds` check works unmodified).
    fun toggleMergedCategoryFavorite(key: String) {
        viewModelScope.launch {
            val favoriteKeys = repository.getFavoriteMergedCategoryIds().first()
            repository.setMergedCategoryFavorite(key, key !in favoriteKeys)
        }
    }

    val favoriteMergedCategoryKeys: kotlinx.coroutines.flow.Flow<Set<String>> = repository.getFavoriteMergedCategoryIds()

    /** Long-press a merged-series category to favorite every series in it at once (into an
     * optional folder), rather than one show at a time. A different concept from
     * toggleMergedCategoryFavorite above (which just pins a LIVE category to the top of its own
     * list) — series has no such "pin category" concept, so long-press does something more
     * useful there: actually adds every show to your Favorites. */
    fun favoriteMergedSeriesCategory(serverIndex: Int, categoryId: String?, folderId: Int?) {
        viewModelScope.launch {
            repository.setMergedSeriesFavoriteForCategory(serverIndex, categoryId, folderId)
        }
    }

    // Hidden categories in Providers > Movies/Series — a separate concept from the favorite/pin
    // one above (hiding removes from the list entirely; favoriting just reorders to the top).
    // Independent per mode, same "$serverIndex:$categoryId" key shape.
    val hiddenMergedVodCategoryKeys: kotlinx.coroutines.flow.Flow<Set<String>> = repository.getHiddenMergedVodCategoryIds()
    val hiddenMergedSeriesCategoryKeys: kotlinx.coroutines.flow.Flow<Set<String>> = repository.getHiddenMergedSeriesCategoryIds()

    fun bulkHideMergedVodCategories(keys: Set<String>) {
        viewModelScope.launch { repository.addHiddenMergedVodCategoryIds(keys) }
    }

    fun unhideMergedVodCategory(key: String) {
        viewModelScope.launch { repository.removeHiddenMergedVodCategoryId(key) }
    }

    fun bulkHideMergedSeriesCategories(keys: Set<String>) {
        viewModelScope.launch { repository.addHiddenMergedSeriesCategoryIds(keys) }
    }

    fun unhideMergedSeriesCategory(key: String) {
        viewModelScope.launch { repository.removeHiddenMergedSeriesCategoryId(key) }
    }

    suspend fun getRecentChannel(): com.iptvapp.data.local.entities.ChannelEntity? {
        return repository.getRecentChannels().first().firstOrNull()
    }

    suspend fun markChannelWatched(streamId: Int) {
        repository.markChannelWatched(streamId)
    }

    suspend fun getEpgText(streamId: Int): String {
        repository.fetchEpg(streamId)
        val epg = repository.getEpgForStream(streamId).first()
        val now = epg.nowProgram()
        val next = epg.nextProgram(now)
        return when {
            now != null && next != null -> "NOW: ${now.title}   NEXT: ${next.title}"
            now != null -> "NOW: ${now.title}"
            else -> ""
        }
    }

    suspend fun getMiniEpgDescription(streamId: Int): String {
        val epg = repository.getEpgForStream(streamId).first()
        return epg.nowProgram()?.description?.takeIf { it.isNotBlank() } ?: ""
    }

    suspend fun getMiniEpgProgress(streamId: Int): Int {
        val epg = repository.getEpgForStream(streamId).first()
        val now = epg.nowProgram() ?: return 0
        val start = now.startMs()
        val stop = now.stopMs()
        val current = System.currentTimeMillis()
        if (stop <= start) return 0
        return ((current - start) * 100 / (stop - start)).toInt().coerceIn(0, 100)
    }

    /** Minutes until the current show ends, for the mini player readout; null when the guide
     * has no current show for this channel. */
    suspend fun getMiniEpgMinutesLeft(streamId: Int): Int? {
        val epg = repository.getEpgForStream(streamId).first()
        val now = epg.nowProgram() ?: return null
        val left = now.stopMs() - System.currentTimeMillis()
        return if (left > 0) ((left + 59_999) / 60_000).toInt() else null
    }

    // ── Mini player extras (v6.94): REC / FAV, Later on this channel, Quick Zap ──

    /** The recording in progress on this channel, or null — drives the mini player's flashing REC. */
    fun observeActiveRecording(serverIndex: Int, streamId: Int) = repository.observeActiveRecording(serverIndex, streamId)

    suspend fun getCurrentProgram(streamId: Int): EpgEntity? =
        repository.getEpgForStream(streamId).first().nowProgram()

    /** The next shows on a channel after the one on now, soonest first. */
    suspend fun getUpcomingPrograms(streamId: Int, count: Int = 3): List<EpgEntity> {
        val now = System.currentTimeMillis()
        return repository.getEpgForStream(streamId).first()
            .filter { it.startMs() > now }.sortedBy { it.startMs() }.take(count)
    }

    suspend fun isChannelFavorite(streamId: Int): Boolean = repository.isChannelFavorite(streamId)

    /** What the mini player's readout strip shows for a channel from a secondary provider
     * (merged channel). Those channels' guide rows live in epg_entries stamped with their
     * serverIndex (fetchXmltvEpgForMergedServer), not under the primary streamId lookups the
     * getMiniEpg* calls above use — so before this the strip stayed blank (or kept the previous
     * channel's show) when a Favorites / Providers merged channel was playing. Falls back to the
     * provider's own get_short_epg when its XMLTV had nothing for the channel. */
    data class MiniEpg(val text: String, val description: String, val progress: Int, val minutesLeft: Int?)

    suspend fun getMergedMiniEpg(serverIndex: Int, streamId: Int): MiniEpg? {
        val cached = repository.getEpgForServerStreams(listOf(serverIndex to streamId)).first()
            .filter { it.serverIndex == serverIndex && it.streamId == streamId }
            .sortedBy { it.startTimestamp }
        val now = cached.nowProgram()
        if (now != null) {
            val next = cached.nextProgram(now)
            return miniEpg(now.title, next?.title, now.startMs(), now.stopMs(),
                now.description.takeIf { it.isNotBlank() } ?: "")
        }
        val live = repository.fetchMergedEpgNowNext(serverIndex, streamId) ?: return null
        return miniEpg(live.nowTitle, live.nextTitle, live.nowStartMs, live.nowStopMs, "")
    }

    private fun miniEpg(nowTitle: String, nextTitle: String?, startMs: Long, stopMs: Long, description: String): MiniEpg {
        val current = System.currentTimeMillis()
        val progress = if (stopMs > startMs) ((current - startMs) * 100 / (stopMs - startMs)).toInt().coerceIn(0, 100) else 0
        val left = stopMs - current
        val text = if (nextTitle != null) "NOW: $nowTitle   NEXT: $nextTitle" else "NOW: $nowTitle"
        return MiniEpg(text, description, progress, if (left > 0) ((left + 59_999) / 60_000).toInt() else null)
    }

    suspend fun getVodProgress(streamId: Int): Pair<Long, Long> = repository.getVodProgress(streamId)

    suspend fun getLiveStreamUrl(streamId: Int): String = repository.getLiveStreamUrl(streamId)

    /** Every visible primary favorite, in the user's order — what the TV home-screen row shows. */
    fun launcherFavorites(): kotlinx.coroutines.flow.Flow<List<ChannelEntity>> = repository.getFavoriteChannels()
    suspend fun launcherFavoritesWithLogin() = repository.primaryFavoritesWithLogin()
    suspend fun findMoreReliableCopy(streamId: Int) = repository.findMoreReliableCopy(streamId)

    // Live-playback failover — see XtreamRepository.findFailoverChannel kdoc.
    suspend fun findFailoverChannel(name: String, excludeServerIndex: Int, protectRecordings: Boolean = false, tried: Set<Pair<Int, Int>> = emptySet()) =
        repository.findFailoverChannel(name, excludeServerIndex, protectRecordings, tried)

    suspend fun backupTargetAllowed(target: Int, from: Int) = repository.backupTargetAllowed(target, from, fresh = true)

    suspend fun getVodStreamUrl(streamId: Int, extension: String): String =
        repository.getVodStreamUrl(streamId, extension)

    /** Feature A: null if preview should be skipped entirely (toggle off, or this provider is
     * near/over its bandwidth budget — see shouldAutoPreviewVod), otherwise the real playable
     * stream URL for this VOD title's TilePreviewPlayer focus-preview. */
    suspend fun getVodPreviewUrl(vod: VodEntity): String? {
        if (!shouldAutoPreviewVod(-1)) return null
        return repository.getVodStreamUrl(vod.streamId, vod.containerExtension)
    }

    suspend fun getMergedVodPreviewUrl(vod: com.iptvapp.data.local.entities.MergedVodEntity): String? {
        if (!shouldAutoPreviewVod(vod.serverIndex)) return null
        return repository.getMergedVodStreamUrl(vod.serverIndex, vod.streamId, vod.containerExtension)
    }

    suspend fun getTimeshiftUrl(streamId: Int, startTimestampSec: Long, durationMinutes: Int): String =
        repository.getTimeshiftUrl(streamId, startTimestampSec, durationMinutes)

    /** A replay on any provider; see XtreamRepository.getTimeshiftUrlFor. */
    suspend fun getTimeshiftUrlFor(serverIndex: Int, streamId: Int, startTimestampSec: Long, durationMinutes: Int): String =
        repository.getTimeshiftUrlFor(serverIndex, streamId, startTimestampSec, durationMinutes)

    fun saveFavOrder(orderedIds: List<Int>) {
        viewModelScope.launch { repository.saveFavOrder(orderedIds) }
    }

    // Combined-Favorites drag-reorder commit — see XtreamRepository.saveCombinedFavOrder kdoc.
    fun saveCombinedFavOrder(orderedIds: List<String>) {
        viewModelScope.launch { repository.saveCombinedFavOrder(orderedIds) }
    }

    // Suspend variant so the caller can await the DB write finishing before re-enabling the live
    // combinedFavorites collector — see HomeActivity.exitFavoritesReorderMode's kdoc for why:
    // releasing reorder mode before the write lands lets that collector's still-stale (pre-save)
    // data flash back in first, which read as "the order resets."
    suspend fun saveCombinedFavOrderAndAwait(orderedIds: List<String>) {
        repository.saveCombinedFavOrder(orderedIds)
    }

    suspend fun getUpcomingEpg(streamId: Int): List<com.iptvapp.data.local.entities.EpgEntity> {
        val nowSec = System.currentTimeMillis() / 1000
        return repository.getEpgForStream(streamId).first()
            .filter { it.stopTimestamp > nowSec }
            .sortedBy { it.startTimestamp }
            .take(6)
    }

    // ─── Watch History ───────────────────────────────────────────────────────

    private val _recentChannels = MutableStateFlow<List<ChannelEntity>>(emptyList())
    val recentChannels: StateFlow<List<ChannelEntity>> = _recentChannels

    fun observeRecentChannels() {
        viewModelScope.launch {
            repository.getRecentChannels().collectLatest { _recentChannels.value = it }
        }
    }

    fun trackChannelPlay(streamId: Int) {
        viewModelScope.launch { repository.markChannelWatched(streamId) }
    }

    // ─── Channel Hide ────────────────────────────────────────────────────────

    private val _hiddenChannels = MutableStateFlow<List<ChannelEntity>>(emptyList())
    val hiddenChannels: StateFlow<List<ChannelEntity>> = _hiddenChannels

    fun observeHiddenChannels() {
        viewModelScope.launch {
            repository.getHiddenChannels().collectLatest { _hiddenChannels.value = it }
        }
    }

    fun hideChannel(streamId: Int) {
        viewModelScope.launch { repository.setChannelHidden(streamId, true) }
    }

    fun unhideChannel(streamId: Int) {
        viewModelScope.launch { repository.setChannelHidden(streamId, false) }
    }

    // ─── Series Hide (bulk checkbox select, primary + merged) ───────────────────

    private val _hiddenSeries = MutableStateFlow<List<SeriesEntity>>(emptyList())
    val hiddenSeries: StateFlow<List<SeriesEntity>> = _hiddenSeries

    fun observeHiddenSeries() {
        viewModelScope.launch {
            repository.getHiddenSeries().collectLatest { _hiddenSeries.value = it }
        }
    }

    fun bulkHideSeries(seriesIds: List<Int>) {
        viewModelScope.launch { repository.bulkHideSeries(seriesIds) }
    }

    fun unhideSeries(seriesId: Int) {
        viewModelScope.launch { repository.unhideSeries(seriesId) }
    }

    private val _hiddenMergedSeries = MutableStateFlow<List<com.iptvapp.data.local.entities.MergedSeriesEntity>>(emptyList())
    val hiddenMergedSeries: StateFlow<List<com.iptvapp.data.local.entities.MergedSeriesEntity>> = _hiddenMergedSeries

    fun observeHiddenMergedSeries() {
        viewModelScope.launch {
            repository.getHiddenMergedSeries().collectLatest { _hiddenMergedSeries.value = it }
        }
    }

    // Grouped by serverIndex since bulkHideMergedSeries is a per-server DAO call (composite
    // key, same reasoning as bulkSetMergedChannelFavorite) — a bulk selection can span
    // multiple merged providers' shows at once if the user selected across categories.
    fun bulkHideMergedSeries(items: List<com.iptvapp.data.local.entities.MergedSeriesEntity>) {
        viewModelScope.launch {
            items.groupBy { it.serverIndex }.forEach { (serverIndex, group) ->
                repository.bulkHideMergedSeries(serverIndex, group.map { it.seriesId })
            }
        }
    }

    fun unhideMergedSeries(serverIndex: Int, seriesId: Int) {
        viewModelScope.launch { repository.unhideMergedSeries(serverIndex, seriesId) }
    }

    // ─── Merged VOD hide (bulk checkbox select) + watch progress ────────────

    // Grouped by serverIndex — same reasoning as bulkHideMergedSeries (composite-key DAO call,
    // a bulk selection can span multiple merged providers at once).
    fun bulkHideMergedVod(items: List<com.iptvapp.data.local.entities.MergedVodEntity>) {
        viewModelScope.launch {
            items.groupBy { it.serverIndex }.forEach { (serverIndex, group) ->
                repository.bulkHideMergedVod(serverIndex, group.map { it.streamId })
            }
        }
    }

    suspend fun getMergedVodProgress(serverIndex: Int, streamId: Int): Pair<Long, Long> =
        repository.getMergedVodProgress(serverIndex, streamId)

    fun saveMergedVodProgress(serverIndex: Int, streamId: Int, watchedMs: Long, durationMs: Long) {
        viewModelScope.launch { repository.saveMergedVodProgress(serverIndex, streamId, watchedMs, durationMs) }
    }

    // ─── Bulk Favorites ──────────────────────────────────────────────────────

    fun bulkAddFavorites(streamIds: List<Int>) {
        viewModelScope.launch { repository.bulkSetFavorite(streamIds) }
    }

    fun bulkRemoveFavorites(streamIds: List<Int>) {
        viewModelScope.launch { repository.bulkClearFavorite(streamIds) }
    }

    // Merged-channel equivalent, keyed by "$serverIndex:$streamId" — see
    // XtreamRepository.bulkSetMergedChannelFavorite kdoc.
    fun bulkAddMergedFavorites(keys: Set<String>) {
        viewModelScope.launch { repository.bulkSetMergedChannelFavorite(keys, true) }
    }

    fun bulkRemoveMergedFavorites(keys: Set<String>) {
        viewModelScope.launch { repository.bulkSetMergedChannelFavorite(keys, false) }
    }

    fun clearGroupFavorites(groupIds: List<String>) {
        viewModelScope.launch { smartChannels.clearGroupFavorites(groupIds) }
    }

    fun bulkHideChannels(streamIds: List<Int>) {
        viewModelScope.launch { repository.bulkHideChannels(streamIds) }
    }

    // Grouped by serverIndex since bulkHideMergedChannels is a per-server DAO call (composite
    // key, same reasoning as bulkHideMergedVod/bulkHideMergedSeries) — a bulk selection can span
    // multiple merged providers' channels at once if the user selected across categories.
    fun bulkHideMergedChannels(items: List<com.iptvapp.data.local.entities.MergedChannelEntity>) {
        viewModelScope.launch {
            items.groupBy { it.serverIndex }.forEach { (serverIndex, group) ->
                repository.bulkHideMergedChannels(serverIndex, group.map { it.streamId })
            }
        }
    }

    // Manually assigns/clears a favorite's genre-chip override (currently only ever "Other," see
    // GenreClassifier.OTHER) — ids are CombinedFavorite.id strings, dispatched to whichever table
    // each one actually belongs to, same "primary:" prefix convention as saveCombinedFavOrder.
    // Pinning to a genre only has a visible effect if the favorite isn't already claimed by a
    // custom folder — genreFilterFavorites (HomeActivity/TvHomeActivity) excludes any
    // favoriteFolderId-assigned favorite from every built-in genre chip regardless of
    // manualGenre, so a pin used to silently no-op while a folder assignment was still set. Pin
    // to Genre now clears the folder too, so picking an actual genre (not "None/auto-classify")
    // moves the favorite there visibly, matching what picking a genre implies to the user.
    fun setCombinedFavoritesManualGenre(ids: List<String>, genre: String?) {
        viewModelScope.launch {
            val primaryIds = ids.filter { it.startsWith("primary:") }.mapNotNull { it.substringAfter("primary:").toIntOrNull() }
            if (primaryIds.isNotEmpty()) {
                repository.bulkSetChannelManualGenre(primaryIds, genre)
                if (genre != null) primaryIds.forEach { repository.setChannelFavoriteFolder(it, null) }
            }
            ids.filterNot { it.startsWith("primary:") }
                .mapNotNull { id -> id.split(":", limit = 2).let { if (it.size == 2) it[0].toIntOrNull() to it[1].toIntOrNull() else null } }
                .filter { it.first != null && it.second != null }
                .groupBy({ it.first!! }, { it.second!! })
                .forEach { (serverIndex, streamIds) ->
                    repository.bulkSetMergedChannelManualGenre(serverIndex, streamIds, genre)
                    if (genre != null) streamIds.forEach { repository.setMergedChannelFolder(serverIndex, it, null) }
                }
        }
    }

    // ─── Channels Like This ──────────────────────────────────────────────────

    private val _similarChannels = MutableStateFlow<List<ChannelEntity>>(emptyList())
    val similarChannels: StateFlow<List<ChannelEntity>> = _similarChannels

    fun loadSimilarChannels(channel: ChannelEntity) {
        val categoryId = channel.categoryId ?: return
        viewModelScope.launch {
            repository.getSimilarChannels(categoryId, channel.streamId)
                .first()
                .let { _similarChannels.value = it }
        }
    }

    fun clearSimilarChannels() { _similarChannels.value = emptyList() }

    suspend fun getChannelById(streamId: Int): ChannelEntity? =
        repository.getChannelById(streamId)

    suspend fun getChannelByNumber(num: Int): ChannelEntity? =
        repository.getChannelByNumber(num)

    // The channel a reminder named. serverIndex >= 0 is a merged provider and must not fall
    // through onto a primary row that happens to reuse the same numeric id. A reminder that
    // never recorded a server (older alarms) tries the primary table, then any merged row.
    suspend fun resolveReminderChannel(streamId: Int, serverIndex: Int): ReminderTarget? {
        if (streamId < 0) return null
        if (serverIndex >= 0) {
            repeat(8) { attempt ->
                repository.getMergedChannelByIndexAndId(serverIndex, streamId)?.let {
                    return ReminderTarget.Merged(it)
                }
                if (attempt < 7) kotlinx.coroutines.delay(200)
            }
            return null
        }
        repeat(8) { attempt ->
            repository.getChannelById(streamId)?.let { return ReminderTarget.Primary(it) }
            if (attempt < 7) kotlinx.coroutines.delay(200)
        }
        val matches = repository.getMergedChannelsByStreamId(streamId)
        if (matches.isEmpty()) return null
        val active = prefs.activeServerIndex.first()
        val pick = matches.firstOrNull { it.serverIndex == active } ?: matches.first()
        return ReminderTarget.Merged(pick)
    }
}

sealed class ReminderTarget {
    data class Primary(val channel: ChannelEntity) : ReminderTarget()
    data class Merged(val channel: com.iptvapp.data.local.entities.MergedChannelEntity) : ReminderTarget()
}
