package com.iptvapp.data.local.dao

import androidx.room.*
import com.iptvapp.data.local.entities.*
import kotlinx.coroutines.flow.Flow

data class ChannelUserData(
    val streamId: Int,
    val isFavorite: Boolean,
    val lastWatched: Long?,
    val viewCount: Int,
    val favOrder: Int,
    val isHidden: Boolean,
    val favoriteFolderId: Int?,
    val manualGenre: String?,
    // Your own channel number (Edit Channel Number, Auto-Number Favorites): kept across refreshes.
    val customNum: Int? = null
)

data class WatchHistoryEntry(
    val streamId: Int,
    val lastWatched: Long,
    val viewCount: Int
)

@Dao
interface ChannelDao {
    @Query("SELECT * FROM channels WHERE isFavorite = 1 AND isHidden = 0 ORDER BY favOrder, name LIMIT 20")
    suspend fun launcherFavorites(): List<ChannelEntity>

    @Query("SELECT * FROM channels WHERE isHidden = 0 ORDER BY COALESCE(customNum, num) ASC")
    fun getAllChannelsRaw(): Flow<List<ChannelEntity>>
    fun getAllChannels(): Flow<List<ChannelEntity>> = getAllChannelsRaw().retryOnTornRead()
    // Picks any one real channel to test actual playback against — used by the Provider Speed
    // Test's real-stream check (see XtreamRepository.checkStreamHealth call site), which needs a
    // concrete streamId, not just "the server is reachable" the ping/HTTP checks already cover.
    @Query("SELECT * FROM channels WHERE isHidden = 0 LIMIT 1")
    suspend fun getFirstChannel(): ChannelEntity?
    // customNum first (user override), falling back to the provider's own num when unset or when
    // no channel has that as a custom number — see ChannelEntity.customNum's kdoc.
    @Query("SELECT * FROM channels WHERE customNum = :num AND isHidden = 0 LIMIT 1")
    suspend fun getChannelByCustomNumber(num: Int): ChannelEntity?
    @Query("SELECT * FROM channels WHERE num = :num AND isHidden = 0 LIMIT 1")
    suspend fun getChannelByNumber(num: Int): ChannelEntity?
    @Query("SELECT * FROM channels WHERE categoryId = :categoryId AND isHidden = 0 ORDER BY COALESCE(customNum, num) ASC")
    fun getChannelsByCategoryRaw(categoryId: String): Flow<List<ChannelEntity>>
    fun getChannelsByCategory(categoryId: String): Flow<List<ChannelEntity>> = getChannelsByCategoryRaw(categoryId).retryOnTornRead()
    @Query("SELECT * FROM channels WHERE isFavorite = 1 AND isHidden = 0 ORDER BY favOrder ASC, name ASC")
    fun getFavoriteChannels(): Flow<List<ChannelEntity>>
    // One-shot list for the favorite-number backfill (see
    // XtreamRepository.backfillFavoriteChannelNumbers's kdoc) — plain suspend fetch, not a Flow,
    // since this only ever runs once as an imperative pass over already-favorited channels.
    @Query("SELECT * FROM channels WHERE isFavorite = 1 AND customNum IS NULL")
    suspend fun getUnnumberedFavorites(): List<ChannelEntity>
    @Query("UPDATE channels SET favOrder = :order WHERE streamId = :streamId")
    suspend fun updateFavOrder(streamId: Int, order: Int)
    @Query("UPDATE channels SET customNum = :customNum WHERE streamId = :streamId")
    suspend fun setCustomNum(streamId: Int, customNum: Int?)
    // Channels other than [exceptStreamId] already holding custom number [num] (hidden ones too):
    // giving a number to one channel takes it from these, so a number always means one channel.
    @Query("SELECT * FROM channels WHERE customNum = :num AND streamId != :exceptStreamId")
    suspend fun getOthersWithCustomNum(num: Int, exceptStreamId: Int): List<ChannelEntity>
    // Backups: every channel's own number, and clearing them all before a restore puts them back.
    @Query("SELECT * FROM channels WHERE customNum IS NOT NULL")
    suspend fun getCustomNumbered(): List<ChannelEntity>
    @Query("UPDATE channels SET customNum = NULL WHERE customNum IS NOT NULL")
    suspend fun clearAllCustomNums()
    // Auto-Number Favorites frees 1..:last on every channel before numbering the favorites.
    @Query("UPDATE channels SET customNum = NULL WHERE customNum BETWEEN 1 AND :last")
    suspend fun clearCustomNumsUpTo(last: Int)
    // Highest custom number assigned so far — the auto-favorite-numbering feature uses
    // this + 1 (or 2 if null) as the next number to hand out, keeping the sequence compact
    // rather than searching for gaps left by cleared/unfavorited channels.
    @Query("SELECT MAX(customNum) FROM channels")
    suspend fun getMaxCustomNum(): Int?
    // Same idea, scoped to one genre's reserved number block (see
    // XtreamRepository.genreNumberBlockStart's kdoc) — next number within [start, end], or start
    // itself if the block is still empty.
    @Query("SELECT MAX(customNum) FROM channels WHERE customNum BETWEEN :start AND :end")
    suspend fun getMaxCustomNumInRange(start: Int, end: Int): Int?
    @Query("SELECT * FROM channels WHERE lastWatched IS NOT NULL AND isHidden = 0 ORDER BY lastWatched DESC LIMIT 30")
    fun getRecentChannels(): Flow<List<ChannelEntity>>
    // FTS4 MATCH replaces the old LIKE '%query%' full-table scan (55k-112k+ row catalogs made
    // that a real per-keystroke bottleneck). The caller appends '*' to the raw query for
    // prefix-as-you-type matching (see XtreamRepository.searchChannels) — FTS4 MATCH with a
    // trailing '*' is a per-token PREFIX match, not a substring match, so "atma" will no longer
    // find "Batman" the way LIKE '%atma%' did; "bat*" still finds "Batman" fine. This is an
    // inherent FTS4 tradeoff for the large speedup, not worked around with a LIKE fallback.
    @Query("""
        SELECT channels.* FROM channels
        JOIN channels_fts ON channels.streamId = channels_fts.rowid
        WHERE channels_fts.name MATCH :query AND channels.isHidden = 0
        ORDER BY COALESCE(channels.customNum, channels.num) ASC
        LIMIT 200
    """)
    fun searchChannels(query: String): Flow<List<ChannelEntity>>
    // Search by channel number (ChannelNumbering.searchableNumber): the shown number starts with
    // the digits in :prefixPattern ("20%" finds 20, 206 and 2001). Custom first, else the
    // provider's own number when above 0. Bounded, so one digit stays quick.
    @Query("""
        SELECT * FROM channels
        WHERE CAST(COALESCE(customNum, CASE WHEN num > 0 THEN num END) AS TEXT) LIKE :prefixPattern
            AND isHidden = 0
        ORDER BY COALESCE(customNum, num) ASC
        LIMIT 100
    """)
    fun searchByShownNumber(prefixPattern: String): Flow<List<ChannelEntity>>
    // The same with the provider's numbers only (Settings → Channel Numbers → Provider).
    @Query("""
        SELECT * FROM channels
        WHERE num > 0 AND CAST(num AS TEXT) LIKE :prefixPattern AND isHidden = 0
        ORDER BY num ASC
        LIMIT 100
    """)
    fun searchByProviderNumber(prefixPattern: String): Flow<List<ChannelEntity>>
    @Query("SELECT * FROM channels WHERE streamId = :streamId")
    suspend fun getChannelById(streamId: Int): ChannelEntity?
    // Handoff's accent-tolerant fallback (AppHandoffCatalog.likePattern): a bounded LIKE, used only when FTS finds nothing.
    @Query("SELECT * FROM channels WHERE name LIKE :pattern AND isHidden = 0 LIMIT 200")
    suspend fun findByNameLike(pattern: String): List<ChannelEntity>
    @Query("SELECT * FROM channels WHERE streamId IN (:ids)")
    suspend fun getChannelsByIds(ids: List<Int>): List<ChannelEntity>
    // Home rows (HomeLayout): one category, bounded, in channel-list order.
    @Query("SELECT * FROM channels WHERE categoryId = :categoryId AND isHidden = 0 ORDER BY COALESCE(customNum, num) ASC LIMIT :limit")
    suspend fun getChannelsByCategoryLimited(categoryId: String, limit: Int): List<ChannelEntity>
    @Upsert
    suspend fun upsertChannels(channels: List<ChannelEntity>)
    @Query("UPDATE channels SET isFavorite = :isFavorite WHERE streamId = :streamId")
    suspend fun setFavorite(streamId: Int, isFavorite: Boolean)
    @Query("UPDATE channels SET isFavorite = :isFavorite WHERE categoryId = :categoryId")
    suspend fun setFavoriteForCategory(categoryId: String, isFavorite: Boolean)
    @Query("UPDATE channels SET lastWatched = :timestamp WHERE streamId = :streamId")
    suspend fun updateLastWatched(streamId: Int, timestamp: Long = System.currentTimeMillis())
    @Query("UPDATE channels SET viewCount = viewCount + 1 WHERE streamId = :streamId")
    suspend fun incrementViewCount(streamId: Int)
    @Query("SELECT COUNT(*) FROM channels")
    suspend fun getCount(): Int
    @Query("SELECT COUNT(*) FROM channels WHERE isFavorite = 1")
    suspend fun getFavoriteCount(): Int

    @Query("SELECT streamId FROM channels WHERE isFavorite = 1")
    suspend fun getFavoriteChannelIds(): List<Int>

    @Query("SELECT streamId FROM channels")
    suspend fun getAllChannelIds(): List<Int>

    @Query("UPDATE channels SET isFavorite = 0")
    suspend fun clearAllFavorites()
    @Query("SELECT COUNT(*) FROM channels WHERE isFavorite = 1")
    suspend fun countAllFavorites(): Int
    @Query("SELECT * FROM channels WHERE isFavorite = 1 ORDER BY favOrder ASC, name ASC")
    fun getFavoriteChannelsBlocking(): List<ChannelEntity>
    @Query("UPDATE channels SET isHidden = :hidden WHERE streamId = :streamId")
    suspend fun setHidden(streamId: Int, hidden: Boolean)
    @Query("UPDATE channels SET isHidden = 1 WHERE streamId IN (:streamIds)")
    suspend fun bulkSetHidden(streamIds: List<Int>)
    @Query("SELECT * FROM channels WHERE isHidden = 1 ORDER BY name ASC")
    fun getHiddenChannels(): Flow<List<ChannelEntity>>
    @Query("UPDATE channels SET isFavorite = 1 WHERE streamId IN (:streamIds)")
    suspend fun bulkSetFavorite(streamIds: List<Int>)
    @Query("UPDATE channels SET isFavorite = 0 WHERE streamId IN (:streamIds)")
    suspend fun bulkClearFavorite(streamIds: List<Int>)
    @Query("SELECT * FROM channels WHERE categoryId = :categoryId AND streamId != :excludeStreamId AND isHidden = 0 ORDER BY viewCount DESC, name ASC LIMIT 20")
    fun getSimilarChannels(categoryId: String, excludeStreamId: Int): Flow<List<ChannelEntity>>
    @Query("SELECT streamId, isFavorite, lastWatched, viewCount, favOrder, isHidden, favoriteFolderId, manualGenre, customNum FROM channels")
    suspend fun getUserDataRaw(): List<ChannelUserData>
    suspend fun getUserData(): List<ChannelUserData> = rereadIfTorn { getUserDataRaw() }
    @Query("SELECT streamId, lastWatched, viewCount FROM channels WHERE lastWatched IS NOT NULL")
    suspend fun getWatchHistoryForBackup(): List<WatchHistoryEntry>
    @Query("UPDATE channels SET lastWatched = :lastWatched, viewCount = :viewCount WHERE streamId = :streamId")
    suspend fun restoreWatchHistory(streamId: Int, lastWatched: Long, viewCount: Int)
    @Query("DELETE FROM channels WHERE categoryId LIKE 'm3u_%'")
    suspend fun deleteM3uChannels()
    // Sweeps rows the server no longer returns (see fetchLiveStreams's kdoc on why this matters
    // for stale favorites left behind by a primary-provider swap).
    @Query("DELETE FROM channels WHERE streamId IN (:streamIds)")
    suspend fun deleteChannelsByIds(streamIds: List<Int>)

    @Query("SELECT * FROM channels WHERE isFavorite = 1 AND isHidden = 0 AND favoriteFolderId = :folderId ORDER BY favOrder ASC, name ASC")
    fun getFavoritesInFolder(folderId: Int): Flow<List<ChannelEntity>>
    @Query("SELECT * FROM channels WHERE isFavorite = 1 AND isHidden = 0 AND favoriteFolderId IS NULL ORDER BY favOrder ASC, name ASC")
    fun getUnfiledFavorites(): Flow<List<ChannelEntity>>
    @Query("SELECT favoriteFolderId, COUNT(*) as channelCount FROM channels WHERE isFavorite = 1 AND isHidden = 0 GROUP BY favoriteFolderId")
    fun getFavoriteCountsByFolder(): Flow<List<FavoriteFolderCount>>
    // Assigning a folder (Unsorted counts as one) always favorites the channel too — folder
    // queries require isFavorite = 1, so a channel moved via bulk-select (which can select
    // non-favorited channels from Live/Categories, not just existing favorites) would
    // otherwise silently vanish from every folder view despite having a folder assignment.
    @Query("UPDATE channels SET favoriteFolderId = :folderId, isFavorite = 1 WHERE streamId = :streamId")
    suspend fun setFavoriteFolder(streamId: Int, folderId: Int?)
    @Query("UPDATE channels SET favoriteFolderId = NULL WHERE favoriteFolderId = :folderId")
    suspend fun clearFolderFromChannels(folderId: Int)
    @Query("UPDATE channels SET manualGenre = :genre WHERE streamId IN (:streamIds)")
    suspend fun bulkSetManualGenre(streamIds: List<Int>, genre: String?)

    // Moving favorites to another provider (FavoriteMover): the list in parts, by id.
    @Query("""SELECT streamId, name, categoryId, epgChannelId, num,
        (SELECT categoryName FROM categories WHERE categories.categoryId = channels.categoryId AND type = 'live') AS categoryName
        FROM channels WHERE isHidden = 0 AND streamId > :after ORDER BY streamId LIMIT :limit""")
    suspend fun matchPage(after: Long, limit: Int): List<ChannelMatchRow>
    @Query("UPDATE channels SET isFavorite = :favorite, favoriteFolderId = :folderId, favOrder = :order, manualGenre = :genre WHERE streamId = :streamId")
    suspend fun putFavorite(streamId: Int, favorite: Boolean, folderId: Int?, order: Int, genre: String?)
}

/** A channel as far as matching names needs it. */
data class ChannelMatchRow(val streamId: Int, val name: String, val categoryId: String?, val categoryName: String?, val epgChannelId: String?, val num: Int)

data class FavoriteFolderCount(val favoriteFolderId: Int?, val channelCount: Int)

@Dao
interface FavoriteFolderDao {
    @Query("SELECT * FROM favorite_folders ORDER BY sortOrder ASC, name ASC")
    fun getAll(): Flow<List<FavoriteFolderEntity>>
    @Insert
    suspend fun insert(folder: FavoriteFolderEntity): Long
    @Query("UPDATE favorite_folders SET name = :name WHERE id = :id")
    suspend fun rename(id: Int, name: String)
    @Query("DELETE FROM favorite_folders WHERE id = :id")
    suspend fun delete(id: Int)
}

@Dao
interface CategoryDao {
    @Query("SELECT * FROM categories WHERE type = :type ORDER BY categoryName ASC")
    fun getCategoriesByType(type: String): Flow<List<CategoryEntity>>
    @Upsert
    suspend fun upsertCategories(categories: List<CategoryEntity>)
    @Query("DELETE FROM categories WHERE type = :type")
    suspend fun deleteCategoriesByType(type: String)
    @Query("SELECT COUNT(*) FROM categories WHERE type = :type")
    suspend fun countByType(type: String): Int
    @Query("SELECT categoryId FROM categories WHERE type = :type")
    suspend fun getIdsByType(type: String): List<String>
    @Query("DELETE FROM categories WHERE type = :type AND categoryId IN (:ids)")
    suspend fun deleteByTypeAndIds(type: String, ids: List<String>)
    @Query("DELETE FROM categories WHERE categoryId LIKE 'm3u_%'")
    suspend fun deleteM3uCategories()
    @Query("SELECT * FROM categories WHERE categoryId = :categoryId LIMIT 1")
    suspend fun getCategoryById(categoryId: String): CategoryEntity?
}

@Dao
interface VodDao {
    // Concierge: movies this profile has started or watched, and its favorites (ids and names only).
    @Query("SELECT -1 AS serverIndex, streamId AS id, name FROM vod_streams WHERE watchedMs > 0 OR lastWatchedAt > 0")
    suspend fun watchedRefs(): List<com.iptvapp.data.local.entities.TitleRef>
    @Query("SELECT -1 AS serverIndex, streamId AS id, name FROM vod_streams WHERE isFavorite = 1")
    suspend fun favoriteRefs(): List<com.iptvapp.data.local.entities.TitleRef>
    @Query("SELECT * FROM vod_streams ORDER BY added DESC, name ASC")
    fun getAllVodRaw(): Flow<List<VodEntity>>
    // Large lists: Room implements the *Raw query; callers use the wrapper, which re-reads a
    // read torn by a concurrent refresh instead of crashing (see retryOnTornRead).
    fun getAllVod(): Flow<List<VodEntity>> = getAllVodRaw().retryOnTornRead()
    // Fast first paint for TvHomeActivity's full-screen Movies grid — getAllVod() above loads
    // every row (176k+ on a large merged-provider catalog observed during testing, 15-25+
    // seconds just to deserialize), leaving the grid blank that whole time on cold launch. This
    // returns instantly with enough rows to fill the screen; showMoviesFullScreen submits this
    // first, then the existing getAllVod() collector (already running for every other Movies
    // consumer — phone, old TV Movies section, favorites) seamlessly replaces it once the full
    // catalog finishes loading, with no separate loading path to maintain.
    @Query("SELECT * FROM vod_streams ORDER BY added DESC, name ASC LIMIT 100")
    fun getVodFirstPage(): Flow<List<VodEntity>>
    @Query("SELECT * FROM vod_streams WHERE categoryId = :categoryId ORDER BY added DESC, name ASC")
    fun getVodByCategoryRaw(categoryId: String): Flow<List<VodEntity>>
    fun getVodByCategory(categoryId: String): Flow<List<VodEntity>> = getVodByCategoryRaw(categoryId).retryOnTornRead()
    @Query("SELECT * FROM vod_streams WHERE categoryId IN (:categoryIds) ORDER BY added DESC, name ASC")
    fun getVodByCategoriesRaw(categoryIds: List<String>): Flow<List<VodEntity>>
    fun getVodByCategories(categoryIds: List<String>): Flow<List<VodEntity>> = getVodByCategoriesRaw(categoryIds).retryOnTornRead()
    /** Categories that hold at least one movie (Movie Channels skips empty ones). */
    @Query("SELECT DISTINCT categoryId FROM vod_streams WHERE categoryId IS NOT NULL")
    suspend fun getCategoryIdsWithVod(): List<String>
    /**
     * Movies matching a query built at run time (Movie Channels' holiday-film search, a long chain
     * of LIKEs). Raw on purpose: Room's build-time SQL checker takes exponential time on long OR
     * chains and stalled the build for over an hour.
     */
    @RawQuery
    suspend fun getVodRaw(query: androidx.sqlite.db.SupportSQLiteQuery): List<VodEntity>
    // Backs the TV home landing screen's "Recently Added" row — same added-string ordering
    // getAllVod already uses (Xtream's "added" field is a Unix-timestamp string; consistent
    // digit-length means lexicographic ORDER BY already sorts newest-first correctly), just
    // capped to a small row instead of the full catalog.
    @Query("SELECT * FROM vod_streams ORDER BY added DESC, name ASC LIMIT 20")
    fun getRecentlyAddedVod(): Flow<List<VodEntity>>
    // Home's Recently Added Movies at its chosen length (Customize Home → Smart Rows).
    @Query("SELECT * FROM vod_streams ORDER BY added DESC, name ASC LIMIT :limit")
    suspend fun getRecentlyAddedVodLimited(limit: Int): List<VodEntity>
    // My Channels movie picker with nothing typed: the newest, only from [categoryIds] (char(31)-wrapped; null = all).
    @Query("SELECT * FROM vod_streams WHERE (:categoryIds IS NULL OR instr(:categoryIds, char(31) || categoryId || char(31)) > 0) ORDER BY added DESC, name ASC LIMIT :limit")
    suspend fun getRecentlyAddedVodInCategories(categoryIds: String?, limit: Int): List<VodEntity>
    // Movie Channels' decade channels: titles stating a year as "(198_)", "[198_]" or "- 198_", from
    // [categoryIds] only, at most [limit], in a fixed scattered order so a cap doesn't favour A–M.
    @Query("""
        SELECT * FROM vod_streams
        WHERE (name LIKE :paren OR name LIKE :bracket OR name LIKE :dash)
        AND (:categoryIds IS NULL OR instr(:categoryIds, char(31) || categoryId || char(31)) > 0)
        ORDER BY (streamId * 1103515245 + 12345) % 2147483648
        LIMIT :limit
    """)
    suspend fun getVodNamedWithYear(paren: String, bracket: String, dash: String, categoryIds: String?, limit: Int): List<VodEntity>
    @Query("SELECT * FROM vod_streams WHERE isFavorite = 1 ORDER BY name ASC")
    fun getFavoriteVod(): Flow<List<VodEntity>>
    // Home rows (HomeLayout): bounded reads, never the whole catalog.
    @Query("SELECT * FROM vod_streams WHERE isFavorite = 1 ORDER BY name ASC LIMIT :limit")
    suspend fun getFavoriteVodLimited(limit: Int): List<VodEntity>
    @Query("SELECT * FROM vod_streams WHERE categoryId = :categoryId ORDER BY added DESC, name ASC LIMIT :limit")
    suspend fun getVodByCategoryLimited(categoryId: String, limit: Int): List<VodEntity>
    @Query("SELECT * FROM vod_streams WHERE streamId IN (:ids)")
    suspend fun getVodByIds(ids: List<Int>): List<VodEntity>

    /** Smart Channels: the catalog a page at a time, by id (the primary key's index), never all at once. */
    @Query("SELECT * FROM vod_streams WHERE streamId > :after ORDER BY streamId ASC LIMIT :limit")
    suspend fun getVodPageAfter(after: Int, limit: Int): List<VodEntity>
    // Single-row lookup for VodDetailActivity's favorite button — needs just this one movie's
    // current isFavorite state to render/toggle correctly, not a live-updating Flow.
    @Query("SELECT * FROM vod_streams WHERE streamId = :streamId LIMIT 1")
    suspend fun getVodByStreamId(streamId: Int): VodEntity?
    // Interactive Screensaver: a random handful of movies that have artwork, picked from later.
    @Query("SELECT * FROM vod_streams WHERE streamIcon IS NOT NULL AND streamIcon != '' ORDER BY RANDOM() LIMIT :limit")
    suspend fun randomWithArt(limit: Int): List<VodEntity>
    // Handoff's accent-tolerant fallback (AppHandoffCatalog.likePattern): a bounded LIKE, used only when FTS finds nothing.
    @Query("SELECT * FROM vod_streams WHERE name LIKE :pattern LIMIT 200")
    suspend fun findByNameLike(pattern: String): List<VodEntity>
    // See ChannelDao.searchChannels kdoc for the FTS4-vs-LIKE rationale and the prefix-vs-
    // substring matching tradeoff (caller appends '*' for prefix-as-you-type).
    @Query("""
        SELECT vod_streams.* FROM vod_streams
        JOIN vod_streams_fts ON vod_streams.streamId = vod_streams_fts.rowid
        WHERE vod_streams_fts.name MATCH :query
        ORDER BY vod_streams.name ASC
        LIMIT 200
    """)
    fun searchVod(query: String): Flow<List<VodEntity>>
    // The TV Movies search: one lookup, ranked afterwards (MovieSearch). The screen's filters are
    // applied here, before the cap, so a cap only ever drops matches nobody would see. A null
    // filter is off; [categoryIds] and [streamIds] are the allowed values, each wrapped in
    // char(31) (one bound string, so no limit on how many). Shortest titles first, so the cap
    // drops the loosest matches of a very common word: 2 letters matching all of a 176k catalog
    // took 0.4 s on the emulator, a real title ~1 ms.
    @Query("""
        SELECT vod_streams.* FROM vod_streams
        JOIN vod_streams_fts ON vod_streams.streamId = vod_streams_fts.rowid
        WHERE vod_streams_fts.name MATCH :query
        AND (:favoritesOnly = 0 OR vod_streams.isFavorite = 1)
        AND (:categoryIds IS NULL OR instr(:categoryIds, char(31) || vod_streams.categoryId || char(31)) > 0)
        AND (:streamIds IS NULL OR instr(:streamIds, char(31) || vod_streams.streamId || char(31)) > 0)
        ORDER BY LENGTH(vod_streams.name)
        LIMIT :limit
    """)
    suspend fun searchVodFiltered(
        query: String, favoritesOnly: Boolean, categoryIds: String?, streamIds: String?, limit: Int
    ): List<VodEntity>
    @Upsert
    suspend fun upsertVod(vod: List<VodEntity>)
    @Query("UPDATE vod_streams SET isFavorite = :isFavorite WHERE streamId = :streamId")
    suspend fun setFavorite(streamId: Int, isFavorite: Boolean)
    @Query("SELECT COUNT(*) FROM vod_streams")
    suspend fun getCount(): Int
    // Clears dismissedFromContinueWatching on every progress save — a dismissed movie should
    // reappear in Continue Watching once the user actually resumes it, not stay hidden forever.
    // Returns the number of rows updated (0 if streamId isn't in the local catalog yet) — a
    // cross-device sync pull for a movie this device hasn't cached the catalog row for used to
    // silently no-op while still counting as "merged" (see SyncManager.pullFromCloud's kdoc).
    @Query("UPDATE vod_streams SET watchedMs = :watchedMs, durationMs = :durationMs, dismissedFromContinueWatching = 0, lastWatchedAt = :nowMs WHERE streamId = :streamId")
    suspend fun updateWatchProgress(streamId: Int, watchedMs: Long, durationMs: Long, nowMs: Long = System.currentTimeMillis()): Int
    @Query("SELECT watchedMs FROM vod_streams WHERE streamId = :streamId")
    suspend fun getWatchedMs(streamId: Int): Long?
    @Query("SELECT durationMs FROM vod_streams WHERE streamId = :streamId")
    suspend fun getDurationMs(streamId: Int): Long?
    @Query("SELECT * FROM vod_streams WHERE watchedMs > 0 AND durationMs > 0 AND CAST(watchedMs AS REAL) / durationMs < 0.95 AND dismissedFromContinueWatching = 0 ORDER BY watchedMs DESC LIMIT 20")
    fun getInProgressVod(): Flow<List<VodEntity>>
    // Home's Continue Watching. Same unfinished rule, ordered by when you last watched so a
    // movie just started is not dropped in favor of older ones with more minutes on them.
    @Query("""
        SELECT * FROM vod_streams
        WHERE watchedMs > 0 AND durationMs > 0
          AND CAST(watchedMs AS REAL) / durationMs < 0.95
          AND dismissedFromContinueWatching = 0
        ORDER BY lastWatchedAt DESC
        LIMIT :limit
    """)
    suspend fun getInProgressVodRecent(limit: Int): List<VodEntity>
    // The same with its own cut-off ([maxRatio] of the length watched counts as finished): Home's
    // Continue Watching, where Customize Home → Smart Rows can make it 90%.
    @Query("""
        SELECT * FROM vod_streams
        WHERE watchedMs > 0 AND durationMs > 0
          AND CAST(watchedMs AS REAL) / durationMs < :maxRatio
          AND dismissedFromContinueWatching = 0
        ORDER BY lastWatchedAt DESC
        LIMIT :limit
    """)
    suspend fun getInProgressVodBelow(limit: Int, maxRatio: Double): List<VodEntity>
    // Smart Home's Recommended: unwatched movies from the categories watched most (the three
    // with the most started or finished movies), best rated and newest first.
    @Query("""
        SELECT * FROM vod_streams
        WHERE watchedMs = 0 AND categoryId IN (
            SELECT categoryId FROM vod_streams WHERE watchedMs > 0 AND categoryId IS NOT NULL
            GROUP BY categoryId ORDER BY COUNT(*) DESC LIMIT 3
        )
        ORDER BY CAST(rating AS REAL) DESC, added DESC
        LIMIT :limit
    """)
    suspend fun getRecommended(limit: Int): List<VodEntity>
    // Watched History — the complement of getInProgressVod's 0.95 threshold, movies considered
    // "finished" rather than still in progress. Not capped/limited like Continue Watching (that
    // row only ever shows a handful of recents) — this is the full log, sorted most-recent-first.
    @Query("SELECT * FROM vod_streams WHERE watchedMs > 0 AND durationMs > 0 AND CAST(watchedMs AS REAL) / durationMs >= 0.95 ORDER BY lastWatchedAt DESC")
    fun getWatchHistoryVod(): Flow<List<VodEntity>>
    @Query("UPDATE vod_streams SET dismissedFromContinueWatching = 1 WHERE streamId = :streamId")
    suspend fun dismissFromContinueWatching(streamId: Int)
    // Used by ContinueWatchingCleanupWorker — dismisses (doesn't delete the catalog row, just
    // clears it from the Continue Watching row) any in-progress movie whose last watch activity
    // is older than the cutoff, mirroring RecordingCleanupWorker's age-based retention pattern.
    @Query("UPDATE vod_streams SET dismissedFromContinueWatching = 1 WHERE watchedMs > 0 AND durationMs > 0 AND CAST(watchedMs AS REAL) / durationMs < 0.95 AND dismissedFromContinueWatching = 0 AND lastWatchedAt < :cutoffMs")
    suspend fun dismissStaleContinueWatching(cutoffMs: Long)
    // Backs fetchVodStreams' preserve-across-refresh merge — same pattern
    // ChannelDao.getUserData() already uses for live channels.
    @Query("SELECT streamId, isFavorite, watchedMs, durationMs, dismissedFromContinueWatching, lastWatchedAt FROM vod_streams")
    suspend fun getUserDataRaw(): List<VodUserData>
    suspend fun getUserData(): List<VodUserData> = rereadIfTorn { getUserDataRaw() }
    // One group's movies loaded by themselves (Roost): what is the user's on them, and what is stored of the group.
    @Query("SELECT streamId, isFavorite, watchedMs, durationMs, dismissedFromContinueWatching, lastWatchedAt FROM vod_streams WHERE streamId IN (:ids)")
    suspend fun getUserDataByIds(ids: List<Int>): List<VodUserData>
    @Query("SELECT streamId FROM vod_streams WHERE categoryId = :categoryId")
    suspend fun idsInCategory(categoryId: String): List<Int>
    @Query("SELECT COUNT(*) FROM vod_streams WHERE categoryId = :categoryId")
    suspend fun countInCategory(categoryId: String): Int
    // Rows the provider no longer returns. Chunked by the caller: SQLite bounds ~999 variables.
    // Only rows with nothing of the user's on them, checked here at delete time: a title favorited,
    // started or watched since the candidates were read keeps its row.
    @Query("""
        DELETE FROM vod_streams WHERE streamId IN (:streamIds)
        AND isFavorite = 0 AND watchedMs = 0 AND durationMs = 0 AND lastWatchedAt = 0
    """)
    suspend fun deleteStaleByIds(streamIds: List<Int>)
}

data class VodUserData(
    val streamId: Int, val isFavorite: Boolean, val watchedMs: Long, val durationMs: Long,
    val dismissedFromContinueWatching: Boolean = false, val lastWatchedAt: Long = 0L,
)

@Dao
interface SeriesDao {
    // Concierge: shown series a page at a time, by id (no whole-catalog read).
    @Query("SELECT * FROM series WHERE isHidden = 0 AND seriesId > :after ORDER BY seriesId LIMIT :limit")
    suspend fun page(after: Int, limit: Int): List<SeriesEntity>
    // Interactive Screensaver: a random handful of shown series that have a cover.
    @Query("SELECT * FROM series WHERE isHidden = 0 AND cover IS NOT NULL AND cover != '' ORDER BY RANDOM() LIMIT :limit")
    suspend fun randomWithArt(limit: Int): List<SeriesEntity>
    @Query("SELECT s.* FROM series s INNER JOIN (SELECT seriesId, MAX(rowid) AS recent FROM episode_watched GROUP BY seriesId) w ON s.seriesId = w.seriesId WHERE s.isHidden = 0 AND s.dismissedFromContinueWatching = 0 ORDER BY s.lastWatchedAt DESC, w.recent DESC LIMIT 200")
    suspend fun launcherRecent(): List<SeriesEntity>

    @Query("SELECT * FROM series WHERE isHidden = 0 ORDER BY name ASC")
    fun getAllSeriesRaw(): Flow<List<SeriesEntity>>
    fun getAllSeries(): Flow<List<SeriesEntity>> = getAllSeriesRaw().retryOnTornRead()
    @Query("SELECT * FROM series WHERE categoryId = :categoryId AND isHidden = 0 ORDER BY name ASC")
    fun getSeriesByCategoryRaw(categoryId: String): Flow<List<SeriesEntity>>
    fun getSeriesByCategory(categoryId: String): Flow<List<SeriesEntity>> = getSeriesByCategoryRaw(categoryId).retryOnTornRead()
    /** Categories that hold at least one shown series (Movie Channels skips empty ones). */
    @Query("SELECT DISTINCT categoryId FROM series WHERE categoryId IS NOT NULL AND isHidden = 0")
    suspend fun getCategoryIdsWithSeries(): List<String>
    @Query("SELECT * FROM series WHERE isFavorite = 1 AND isHidden = 0 ORDER BY name ASC")
    fun getFavoriteSeries(): Flow<List<SeriesEntity>>
    // Home rows (HomeLayout): bounded reads, never the whole catalog.
    @Query("SELECT * FROM series WHERE isFavorite = 1 AND isHidden = 0 ORDER BY name ASC LIMIT :limit")
    suspend fun getFavoriteSeriesLimited(limit: Int): List<SeriesEntity>
    // My Channels series picker with nothing typed yet: favorites, then a short A–Z list, never the
    // whole table; only from [categoryIds] (char(31)-wrapped; null = all).
    @Query("SELECT * FROM series WHERE isFavorite = 1 AND isHidden = 0 AND (:categoryIds IS NULL OR instr(:categoryIds, char(31) || categoryId || char(31)) > 0) ORDER BY name ASC LIMIT :limit")
    suspend fun getFavoriteSeriesInCategories(categoryIds: String?, limit: Int): List<SeriesEntity>
    @Query("SELECT * FROM series WHERE isHidden = 0 AND (:categoryIds IS NULL OR instr(:categoryIds, char(31) || categoryId || char(31)) > 0) ORDER BY name ASC LIMIT :limit")
    suspend fun getSeriesFirstInCategories(categoryIds: String?, limit: Int): List<SeriesEntity>
    // My Channels series picker search, only from [categoryIds].
    @Query("""
        SELECT series.* FROM series
        JOIN series_fts ON series.seriesId = series_fts.rowid
        WHERE series_fts.name MATCH :query AND series.isHidden = 0
        AND (:categoryIds IS NULL OR instr(:categoryIds, char(31) || series.categoryId || char(31)) > 0)
        ORDER BY series.name ASC
        LIMIT :limit
    """)
    suspend fun searchSeriesInCategories(query: String, categoryIds: String?, limit: Int): List<SeriesEntity>
    @Query("SELECT * FROM series WHERE categoryId = :categoryId AND isHidden = 0 ORDER BY name ASC LIMIT :limit")
    suspend fun getSeriesByCategoryLimited(categoryId: String, limit: Int): List<SeriesEntity>
    @Query("SELECT * FROM series WHERE seriesId IN (:ids)")
    suspend fun getSeriesByIds(ids: List<Int>): List<SeriesEntity>
    @Query("SELECT * FROM series WHERE seriesId = :seriesId LIMIT 1")
    suspend fun getSeriesById(seriesId: Int): SeriesEntity?
    // Handoff's accent-tolerant fallback (AppHandoffCatalog.likePattern): a bounded LIKE, used only when FTS finds nothing.
    @Query("SELECT * FROM series WHERE name LIKE :pattern AND isHidden = 0 LIMIT 200")
    suspend fun findByNameLike(pattern: String): List<SeriesEntity>
    // See ChannelDao.searchChannels kdoc for the FTS4-vs-LIKE rationale and the prefix-vs-
    // substring matching tradeoff (caller appends '*' for prefix-as-you-type).
    @Query("""
        SELECT series.* FROM series
        JOIN series_fts ON series.seriesId = series_fts.rowid
        WHERE series_fts.name MATCH :query AND series.isHidden = 0
        ORDER BY series.name ASC
        LIMIT 200
    """)
    fun searchSeries(query: String): Flow<List<SeriesEntity>>
    @Upsert
    suspend fun upsertSeries(series: List<SeriesEntity>)
    @Query("UPDATE series SET isFavorite = :isFavorite WHERE seriesId = :seriesId")
    suspend fun setFavorite(seriesId: Int, isFavorite: Boolean)
    @Query("SELECT COUNT(*) FROM series")
    suspend fun getCount(): Int
    @Query("UPDATE series SET watchedMs = :watchedMs, durationMs = :durationMs, lastWatchedAt = :nowMs WHERE seriesId = :seriesId")
    suspend fun updateWatchProgress(seriesId: Int, watchedMs: Long, durationMs: Long, nowMs: Long = System.currentTimeMillis())
    @Query("SELECT watchedMs FROM series WHERE seriesId = :streamId")
    suspend fun getWatchedMs(streamId: Int): Long
    @Query("SELECT durationMs FROM series WHERE seriesId = :streamId")
    suspend fun getDurationMs(streamId: Int): Long
    // Backs fetchSeries' preserve-across-refresh merge — same pattern
    // ChannelDao.getUserData() already uses for live channels.
    @Query("SELECT seriesId, isFavorite, watchedMs, durationMs, isHidden, dismissedFromContinueWatching, lastWatchedAt FROM series")
    suspend fun getUserDataRaw(): List<SeriesUserData>
    suspend fun getUserData(): List<SeriesUserData> = rereadIfTorn { getUserDataRaw() }
    @Query("SELECT seriesId, isFavorite, watchedMs, durationMs, isHidden, dismissedFromContinueWatching, lastWatchedAt FROM series WHERE seriesId IN (:ids)")
    suspend fun getUserDataByIds(ids: List<Int>): List<SeriesUserData>
    @Query("SELECT seriesId FROM series WHERE categoryId = :categoryId")
    suspend fun idsInCategory(categoryId: String): List<Int>
    @Query("SELECT COUNT(*) FROM series WHERE categoryId = :categoryId")
    suspend fun countInCategory(categoryId: String): Int
    // Same rule as VodDao.deleteStaleByIds. Episode progress lives in episode_watched, not on the
    // series row, so a show with any watched or started episode keeps its row too.
    @Query("""
        DELETE FROM series WHERE seriesId IN (:seriesIds)
        AND isFavorite = 0 AND watchedMs = 0 AND durationMs = 0 AND lastWatchedAt = 0 AND isHidden = 0
        AND seriesId NOT IN (SELECT seriesId FROM episode_watched)
    """)
    suspend fun deleteStaleByIds(seriesIds: List<Int>)
    // Hide-individual-show support, same shape as ChannelDao's hide/unhide/getHidden.
    @Query("UPDATE series SET isHidden = 1 WHERE seriesId IN (:seriesIds)")
    suspend fun bulkSetHidden(seriesIds: List<Int>)
    @Query("UPDATE series SET isHidden = 0 WHERE seriesId = :seriesId")
    suspend fun setUnhidden(seriesId: Int)
    @Query("SELECT * FROM series WHERE isHidden = 1 ORDER BY name ASC")
    fun getHiddenSeries(): Flow<List<SeriesEntity>>

    // Continue Watching (series half) — one row per series, picking whichever episode row was
    // most recently written, then keeping only the ones where THAT specific episode is still
    // in-progress (not finished) — same 95%-threshold convention getInProgressVod already uses
    // for movies. A series with its most recent episode fully watched isn't "in progress" even
    // if an earlier episode was left mid-way long ago. episode_watched has no timestamp for
    // partial progress (watchedAt is only set once an episode is marked fully watched, per
    // EpisodeWatchedDao.ensureRow's kdoc) — SQLite's own rowid (monotonically increasing on
    // insert, and Room's @Upsert here is effectively insert-then-update-in-place so rowid is
    // stable/increasing across saveProgress calls) is the best available recency proxy.
    @Query("""
        SELECT s.*, ew.season AS lastSeason, ew.episode AS lastEpisode,
               ew.watchedMs AS lastEpisodeWatchedMs, ew.durationMs AS lastEpisodeDurationMs
        FROM series s
        INNER JOIN (
            SELECT ew1.rowid AS rid, ew1.seriesId, ew1.season, ew1.episode, ew1.watchedMs, ew1.durationMs
            FROM episode_watched ew1
            WHERE ew1.rowid = (
                SELECT MAX(ew2.rowid) FROM episode_watched ew2
                WHERE ew2.seriesId = ew1.seriesId
            )
        ) ew ON ew.seriesId = s.seriesId
        WHERE s.isHidden = 0
          AND s.dismissedFromContinueWatching = 0
          AND ew.durationMs > 0
          AND ew.watchedMs > 0
          AND CAST(ew.watchedMs AS REAL) / ew.durationMs < 0.95
        ORDER BY ew.rid DESC
        LIMIT 20
    """)
    fun getInProgressSeries(): Flow<List<InProgressSeriesRow>>
    // The same, at Home's chosen row length and finished cut-off (Customize Home → Smart Rows).
    @Query("""
        SELECT s.*, ew.season AS lastSeason, ew.episode AS lastEpisode,
               ew.watchedMs AS lastEpisodeWatchedMs, ew.durationMs AS lastEpisodeDurationMs
        FROM series s
        INNER JOIN (
            SELECT ew1.rowid AS rid, ew1.seriesId, ew1.season, ew1.episode, ew1.watchedMs, ew1.durationMs
            FROM episode_watched ew1
            WHERE ew1.rowid = (
                SELECT MAX(ew2.rowid) FROM episode_watched ew2
                WHERE ew2.seriesId = ew1.seriesId
            )
        ) ew ON ew.seriesId = s.seriesId
        WHERE s.isHidden = 0
          AND s.dismissedFromContinueWatching = 0
          AND ew.durationMs > 0
          AND ew.watchedMs > 0
          AND CAST(ew.watchedMs AS REAL) / ew.durationMs < :maxRatio
        ORDER BY ew.rid DESC
        LIMIT :limit
    """)
    suspend fun getInProgressSeriesLimited(limit: Int, maxRatio: Double): List<InProgressSeriesRow>
    // Smart Home's Recommended (series): unwatched series from the categories of the series
    // watched most, best rated first. Same idea as VodDao.getRecommended.
    @Query("""
        SELECT * FROM series
        WHERE isHidden = 0 AND seriesId NOT IN (SELECT seriesId FROM episode_watched)
        AND categoryId IN (
            SELECT s.categoryId FROM series s
            INNER JOIN (SELECT DISTINCT seriesId FROM episode_watched) w ON w.seriesId = s.seriesId
            WHERE s.categoryId IS NOT NULL
            GROUP BY s.categoryId ORDER BY COUNT(*) DESC LIMIT 3
        )
        ORDER BY CAST(rating AS REAL) DESC
        LIMIT :limit
    """)
    suspend fun getRecommended(limit: Int): List<SeriesEntity>
    // Series to look for new episodes in: the most recently watched ones (episode_watched rowid
    // stands in for recency, as in getInProgressSeries), then favorites.
    @Query("""
        SELECT s.* FROM series s
        LEFT JOIN (SELECT seriesId, MAX(rowid) AS rid FROM episode_watched GROUP BY seriesId) w ON w.seriesId = s.seriesId
        WHERE s.isHidden = 0 AND (w.rid IS NOT NULL OR s.isFavorite = 1)
        ORDER BY CASE WHEN w.rid IS NULL THEN 1 ELSE 0 END, w.rid DESC
        LIMIT :limit
    """)
    suspend fun getFollowed(limit: Int): List<SeriesEntity>
    @Query("UPDATE series SET dismissedFromContinueWatching = 1 WHERE seriesId = :seriesId")
    suspend fun dismissFromContinueWatching(seriesId: Int)
    @Query("UPDATE series SET lastWatchedAt = :nowMs WHERE seriesId = :seriesId")
    suspend fun touchLastWatched(seriesId: Int, nowMs: Long = System.currentTimeMillis())
    // Used by ContinueWatchingCleanupWorker — same age-based dismiss as VodDao's
    // dismissStaleContinueWatching, applied to any series whose last episode-progress touch
    // (see touchLastWatched, called from saveEpisodeProgress) is older than the cutoff.
    @Query("UPDATE series SET dismissedFromContinueWatching = 1 WHERE dismissedFromContinueWatching = 0 AND lastWatchedAt > 0 AND lastWatchedAt < :cutoffMs")
    suspend fun dismissStaleContinueWatching(cutoffMs: Long)
}

data class SeriesUserData(
    val seriesId: Int, val isFavorite: Boolean, val watchedMs: Long, val durationMs: Long, val isHidden: Boolean = false,
    val dismissedFromContinueWatching: Boolean = false, val lastWatchedAt: Long = 0L,
)

data class InProgressSeriesRow(
    @Embedded val series: SeriesEntity,
    val lastSeason: Int,
    val lastEpisode: Int,
    val lastEpisodeWatchedMs: Long,
    val lastEpisodeDurationMs: Long
)

@Dao
interface EpgDao {
    @Query("SELECT * FROM epg_entries WHERE seriesKey = :key ORDER BY startTimestamp LIMIT 500")
    suspend fun seriesSources(key: String): List<EpgEntity>
    // How far ahead this provider's guide runs, for Provider Health. Seconds or milliseconds,
    // as the panel sent them; the caller normalises.
    @Query("SELECT MAX(stopTimestamp) FROM epg_entries WHERE serverIndex = :serverIndex")
    suspend fun guideEndsAt(serverIndex: Int): Long?

    @Query("SELECT COUNT(*) FROM epg_entries")
    suspend fun getEpgCount(): Int

    // Show alerts: just the fields matching needs, for entries not yet over. Rows are in seconds or
    // milliseconds; a millisecond value is always above :nowSec, so those all come back and the
    // caller sorts out the units. Title matching happens in Kotlin, not SQL — SQLite's lower()
    // only folds ASCII, so "Fútbol" would never match "FÚTBOL".
    @Query("SELECT serverIndex, streamId, title, startTimestamp, stopTimestamp FROM epg_entries WHERE stopTimestamp > :nowSec")
    suspend fun getUpcomingTitlesRaw(nowSec: Long): List<com.iptvapp.data.local.entities.EpgTitleRow>
    suspend fun getUpcomingTitles(nowSec: Long): List<com.iptvapp.data.local.entities.EpgTitleRow> = rereadIfTorn { getUpcomingTitlesRaw(nowSec) }
    // serverIndex defaults to -1 (primary provider) so every existing call site keeps
    // compiling/behaving unchanged — only new merged-provider code passes it explicitly.
    @Query("SELECT * FROM epg_entries WHERE serverIndex = :serverIndex AND streamId = :streamId ORDER BY startTimestamp ASC")
    fun getEpgForStream(streamId: Int, serverIndex: Int = -1): Flow<List<EpgEntity>>
    @Query("SELECT * FROM epg_entries WHERE serverIndex = :serverIndex AND streamId IN (:streamIds) ORDER BY streamId ASC, startTimestamp ASC")
    fun getEpgForStreamsRaw(streamIds: List<Int>, serverIndex: Int): Flow<List<EpgEntity>>
    fun getEpgForStreams(streamIds: List<Int>, serverIndex: Int = -1): Flow<List<EpgEntity>> = getEpgForStreamsRaw(streamIds, serverIndex).retryOnTornRead()
    // Smart Home's On Now and Starting Soon: programmes on these channels still to finish and
    // starting by [toMs]. Providers store seconds or milliseconds; a value under 100000000000
    // is seconds (the same rule as SmartHome.ms). Keep [streamIds] under SQLite's variable
    // limit (callers chunk).
    @Query("""
        SELECT * FROM epg_entries
        WHERE serverIndex = :serverIndex AND streamId IN (:streamIds)
        AND (CASE WHEN stopTimestamp < 100000000000 THEN stopTimestamp * 1000 ELSE stopTimestamp END) > :nowMs
        AND (CASE WHEN startTimestamp < 100000000000 THEN startTimestamp * 1000 ELSE startTimestamp END) <= :toMs
        ORDER BY startTimestamp ASC
    """)
    suspend fun getProgramsBetweenRaw(streamIds: List<Int>, serverIndex: Int, nowMs: Long, toMs: Long): List<EpgEntity>
    suspend fun getProgramsBetween(streamIds: List<Int>, serverIndex: Int, nowMs: Long, toMs: Long): List<EpgEntity> = rereadIfTorn { getProgramsBetweenRaw(streamIds, serverIndex, nowMs, toMs) }
    @Query("SELECT DISTINCT streamId FROM epg_entries WHERE serverIndex = :serverIndex")
    suspend fun getStreamIdsWithEpg(serverIndex: Int = -1): List<Int>
    /** Which of [streamIds] have any guide stored at all, past or future. */
    @Query("SELECT DISTINCT streamId FROM epg_entries WHERE serverIndex = :serverIndex AND streamId IN (:streamIds)")
    suspend fun getStreamIdsWithEpgAmong(streamIds: List<Int>, serverIndex: Int): List<Int>
    // Channels whose guide still runs at [untilMs] (stop times are stored in seconds or ms).
    @Query("""
        SELECT DISTINCT streamId FROM epg_entries WHERE serverIndex = :serverIndex
        AND (CASE WHEN stopTimestamp < 100000000000 THEN stopTimestamp * 1000 ELSE stopTimestamp END) >= :untilMs
    """)
    suspend fun getStreamIdsWithEpgUntil(untilMs: Long, serverIndex: Int = -1): List<Int>
    @Query("SELECT * FROM epg_entries WHERE serverIndex = :serverIndex AND startTimestamp <= :nowMs AND stopTimestamp >= :nowMs")
    suspend fun getCurrentlyAiringRaw(nowMs: Long, serverIndex: Int): List<EpgEntity>
    suspend fun getCurrentlyAiring(nowMs: Long, serverIndex: Int = -1): List<EpgEntity> = rereadIfTorn { getCurrentlyAiringRaw(nowMs, serverIndex) }
    @Query("SELECT MIN(startTimestamp) FROM epg_entries WHERE serverIndex = :serverIndex")
    suspend fun getOldestEpgStartTimestamp(serverIndex: Int = -1): Long?
    @Query("SELECT MAX(stopTimestamp) FROM epg_entries WHERE serverIndex = :serverIndex")
    suspend fun getNewestEpgStopTimestamp(serverIndex: Int = -1): Long?
    @Query("SELECT * FROM epg_entries WHERE serverIndex = :serverIndex AND streamId = :streamId AND nowPlaying = 1 LIMIT 1")
    suspend fun getNowPlaying(streamId: Int, serverIndex: Int = -1): EpgEntity?
    @Query("SELECT * FROM epg_entries WHERE serverIndex = :serverIndex AND streamId = :streamId AND startTimestamp <= :nowSec AND stopTimestamp >= :nowSec LIMIT 1")
    fun getCurrentProgramForWidget(streamId: Int, nowSec: Long, serverIndex: Int = -1): EpgEntity?

    // Universal search: programmes whose title matches, on now or starting by [toSec], soonest
    // first — UniversalSearch keeps the useful one per channel and title. Title only:
    // descriptions match far too loosely to rank. Past airings are a separate query
    // ([searchReplayableProgramTitles]) so a long history can't crowd these out of the cap.
    @Query("""
        SELECT * FROM epg_entries
        WHERE stopTimestamp > :nowSec AND startTimestamp <= :toSec
        AND title LIKE '%' || :query || '%'
        ORDER BY startTimestamp ASC
        LIMIT 600
    """)
    suspend fun searchProgramTitles(query: String, nowSec: Long, toSec: Long): List<EpgEntity>

    // Concierge: programmes with [word] in the title, still on after [fromMs] and starting by
    // [toMs], whichever unit (seconds or ms) the provider stores, a page at a time. The caller
    // checks every word and pages on until it has them all.
    @Query("""
        SELECT * FROM epg_entries
        WHERE (CASE WHEN stopTimestamp < 100000000000 THEN stopTimestamp * 1000 ELSE stopTimestamp END) > :fromMs
        AND (CASE WHEN startTimestamp < 100000000000 THEN startTimestamp * 1000 ELSE startTimestamp END) <= :toMs
        AND title LIKE '%' || :word || '%'
        ORDER BY startTimestamp ASC, id ASC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun titlesWithWord(word: String, fromMs: Long, toMs: Long, limit: Int, offset: Int): List<EpgEntity>

    // Past airings since [fromSec] on main-provider channels that keep replays (the only ones
    // catch-up can play), latest first. UniversalSearch applies each channel's own window.
    @Query("""
        SELECT epg_entries.* FROM epg_entries
        JOIN channels ON channels.streamId = epg_entries.streamId
        WHERE epg_entries.serverIndex = -1 AND channels.tvArchive = 1
        AND epg_entries.stopTimestamp <= :nowSec AND epg_entries.stopTimestamp >= :fromSec
        AND epg_entries.title LIKE '%' || :query || '%'
        ORDER BY epg_entries.startTimestamp DESC
        LIMIT 300
    """)
    suspend fun searchReplayableProgramTitles(query: String, nowSec: Long, fromSec: Long): List<EpgEntity>

    // The same for other providers' channels that keep replays (merged_channels.tvArchive).
    @Query("""
        SELECT epg_entries.* FROM epg_entries
        JOIN merged_channels ON merged_channels.serverIndex = epg_entries.serverIndex
            AND merged_channels.streamId = epg_entries.streamId
        WHERE epg_entries.serverIndex != -1 AND merged_channels.tvArchive = 1
        AND epg_entries.stopTimestamp <= :nowSec AND epg_entries.stopTimestamp >= :fromSec
        AND epg_entries.title LIKE '%' || :query || '%'
        ORDER BY epg_entries.startTimestamp DESC
        LIMIT 300
    """)
    suspend fun searchReplayableMergedProgramTitles(query: String, nowSec: Long, fromSec: Long): List<EpgEntity>
    @Upsert
    suspend fun upsertEpg(entries: List<EpgEntity>)
    @Query("DELETE FROM epg_entries WHERE stopTimestamp < :before")
    suspend fun deleteExpiredEpg(before: Long = System.currentTimeMillis() / 1000)
    // A full XMLTV replace deletes the slot's rows and inserts the new ones in ONE transaction
    // (XmltvGuideWriter), only after the new guide has been downloaded and matched. Calling
    // this on its own, before that download, is what used to wipe a good guide when the
    // download failed. Upsert alone cannot drop a row whose streamId changed.
    @Query("DELETE FROM epg_entries WHERE serverIndex = :serverIndex")
    suspend fun deleteAllForServer(serverIndex: Int = -1)

    // The exception to the above: the public backup guide only covers some of a provider's
    // channels, so it replaces just those and the rest keep their cached schedules.
    @Query("DELETE FROM epg_entries WHERE serverIndex = :serverIndex AND streamId IN (:streamIds)")
    suspend fun deleteForServerStreams(serverIndex: Int, streamIds: List<Int>)
}

@Dao
interface RecordingDao {
    /** Recordings running right now (Fix My MKTV leaves the device alone while one is). */
    @Query("SELECT COUNT(*) FROM recordings WHERE status = 'RECORDING'")
    suspend fun countRecordingNow(): Int

    /** Provider of each recording running now (one entry per recording), for connection accounting. */
    @Query("SELECT serverIndex FROM recordings WHERE status = 'RECORDING'")
    suspend fun recordingServerIndexesNow(): List<Int>

    @Query("SELECT * FROM recordings WHERE status = 'DONE' ORDER BY scheduledStartMs DESC LIMIT 20")
    suspend fun launcherRecordings(): List<RecordingEntity>

    @Query("UPDATE recordings SET isProtected = :protected WHERE id = :id AND status = 'DONE'")
    suspend fun protect(id: Int, protected: Boolean)
    @Query("UPDATE recordings SET scheduledStartMs = :start, durationMs = :duration WHERE id = :id AND status = 'SCHEDULED'")
    suspend fun moveScheduled(id: Int, start: Long, duration: Long): Int
    @Query("UPDATE recordings SET status = 'CANCELLED' WHERE id = :id AND status = 'SCHEDULED'")
    suspend fun cancelScheduled(id: Int): Int
    @Query("SELECT * FROM recordings ORDER BY scheduledStartMs ASC")
    fun getAll(): Flow<List<RecordingEntity>>
    @Query("""
        SELECT * FROM recordings
        WHERE programTitle LIKE '%' || :query || '%' OR channelName LIKE '%' || :query || '%'
        ORDER BY scheduledStartMs DESC
        LIMIT 50
    """)
    suspend fun search(query: String): List<RecordingEntity>
    // Smart Home's Recordings row: what's recording now, what's next, then the latest finished.
    @Query("""
        SELECT * FROM recordings
        WHERE status IN ('RECORDING', 'COMPRESSING', 'SCHEDULED', 'DONE')
        ORDER BY CASE status WHEN 'RECORDING' THEN 0 WHEN 'COMPRESSING' THEN 1 WHEN 'SCHEDULED' THEN 2 ELSE 3 END,
                 CASE WHEN status = 'SCHEDULED' THEN scheduledStartMs ELSE -scheduledStartMs END
        LIMIT 20
    """)
    suspend fun getForHome(): List<RecordingEntity>
    // The same, at Home's chosen row length (Customize Home → Smart Rows).
    @Query("""
        SELECT * FROM recordings
        WHERE status IN ('RECORDING', 'COMPRESSING', 'SCHEDULED', 'DONE')
        ORDER BY CASE status WHEN 'RECORDING' THEN 0 WHEN 'COMPRESSING' THEN 1 WHEN 'SCHEDULED' THEN 2 ELSE 3 END,
                 CASE WHEN status = 'SCHEDULED' THEN scheduledStartMs ELSE -scheduledStartMs END
        LIMIT :limit
    """)
    suspend fun getForHomeLimited(limit: Int): List<RecordingEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(recording: RecordingEntity): Long
    @Query("UPDATE recordings SET status = :status WHERE id = :id")
    suspend fun updateStatus(id: Int, status: String)
    // Only ever called with status = "FAILED" — see RecordingService.classifyFailureReason.
    // Clears any stale reason on a non-failure status change (e.g. a manual Retry starting a
    // fresh attempt) since updateStatus (above) doesn't touch this column and a leftover reason
    // from a previous failed attempt would otherwise linger and mislabel the new attempt.
    @Query("UPDATE recordings SET status = :status, failureReason = :failureReason WHERE id = :id")
    suspend fun updateStatusWithReason(id: Int, status: String, failureReason: String?)
    @Query("UPDATE recordings SET outputPath = :path, status = :status WHERE id = :id")
    suspend fun updatePathAndStatus(id: Int, path: String, status: String)
    // durationMs is otherwise just the originally-SCHEDULED length (see RecordingFileUtils.
    // durationMs kdoc) — "Remove Padding" corrects it to the actual trimmed file's real length
    // so anything reading this field afterward (list display, auto-cleanup age calculations)
    // isn't working off stale padding-inclusive timing.
    @Query("UPDATE recordings SET outputPath = :path, durationMs = :durationMs, status = :status WHERE id = :id")
    suspend fun updatePathDurationAndStatus(id: Int, path: String, durationMs: Long, status: String)
    @Query("UPDATE recordings SET channelName = :name WHERE id = :id")
    suspend fun rename(id: Int, name: String)
    @Delete
    suspend fun delete(recording: RecordingEntity)
    @Query("SELECT * FROM recordings WHERE id = :id")
    suspend fun getById(id: Int): RecordingEntity?
    // Atomic SCHEDULED -> RECORDING: of two triggers for the same recording (a duplicate alarm,
    // recovery and the alarm racing), only the one that gets 1 back starts it.
    @Query("UPDATE recordings SET status = 'RECORDING', failureReason = NULL WHERE id = :id AND status = 'SCHEDULED'")
    suspend fun claimScheduled(id: Int): Int
    // Undoes claimScheduled when Android refuses to start the recording, so it can still be
    // started from the notification or by the next recovery.
    @Query("UPDATE recordings SET status = 'SCHEDULED' WHERE id = :id AND status = 'RECORDING'")
    suspend fun unclaim(id: Int): Int
    // Atomic SCHEDULED -> FAILED for a recording whose window passed: loses to a trigger that
    // claimed it at the same moment, so a capture that just started is never marked missed.
    @Query("UPDATE recordings SET status = 'FAILED', failureReason = :reason WHERE id = :id AND status = 'SCHEDULED'")
    suspend fun markMissedIfScheduled(id: Int, reason: String): Int
    // What recovery (boot, app update, app start) looks at.
    @Query("SELECT * FROM recordings WHERE status IN ('SCHEDULED', 'RECORDING')")
    suspend fun getScheduledOrRecording(): List<RecordingEntity>
    // Backs the player's small recording-indicator dot — observes whether the channel
    // currently on screen has an in-progress ad-hoc/scheduled recording. streamId alone isn't
    // globally unique once merged-provider recordings exist (two servers can reuse the same
    // numeric id), so serverIndex disambiguates which server this streamId belongs to.
    @Query("SELECT * FROM recordings WHERE streamId = :streamId AND serverIndex = :serverIndex AND status = 'RECORDING' LIMIT 1")
    fun observeActive(serverIndex: Int, streamId: Int): Flow<RecordingEntity?>
    // Backs the player's single-connection-conflict message — most Xtream plans allow only
    // one simultaneous stream, so a recording in progress on ANY channel (not just this one)
    // is the most common real-world cause of "every other channel just spins reconnecting."
    @Query("SELECT * FROM recordings WHERE status = 'RECORDING' LIMIT 1")
    suspend fun getAnyActive(): RecordingEntity?
    @Query("SELECT * FROM recordings WHERE status = 'SCHEDULED' AND scheduledStartMs < :endMs AND (scheduledStartMs + durationMs) > :startMs")
    suspend fun getOverlapping(startMs: Long, endMs: Long): List<RecordingEntity>
    // Auto-delete candidates for RecordingCleanupWorker — only finished recordings (DONE/FAILED
    // both leave a row that's safe to age out; SCHEDULED/RECORDING/COMPRESSING must never be
    // touched since they're not finished yet). Anchored on scheduledStartMs + durationMs (the
    // recording's actual end time) rather than scheduledStartMs alone, so a long recording
    // doesn't get deleted before it even finishes airing.
    @Query("SELECT * FROM recordings WHERE status IN ('DONE', 'FAILED') AND isProtected = 0 AND (scheduledStartMs + durationMs) < :cutoffMs")
    suspend fun getOlderThan(cutoffMs: Long): List<RecordingEntity>
}

@Dao
interface ReliabilityDao {
    @Query("SELECT * FROM channel_reliability WHERE streamId = :streamId")
    suspend fun get(streamId: Int): ChannelReliabilityEntity?
    // Paged instead of a single unbounded SELECT * — on a large catalog (tens of thousands of
    // channels, each potentially with a reliability row) a full-table read in one cursor window
    // was observed to throw CursorWindowAllocationException on a low-RAM device (crash log:
    // Amazon AFTMM, 0.7GB free, 55k channels), even though this table's rows are individually
    // tiny. Room's single-window cursor sizing doesn't scale with row count safely on constrained
    // devices, so this reads in bounded chunks instead — see
    // XtreamRepository.getAllReliabilityPercents for how they're stitched back together.
    @Query("SELECT * FROM channel_reliability LIMIT :limit OFFSET :offset")
    suspend fun getPage(limit: Int, offset: Int): List<ChannelReliabilityEntity>
    // Bounded to a handful of candidate ids (failover matches) rather than a table scan — safe to
    // use unpaged since callers only ever pass a small in-memory list.
    @Query("SELECT * FROM channel_reliability WHERE streamId IN (:streamIds)")
    suspend fun getForStreamIds(streamIds: List<Int>): List<ChannelReliabilityEntity>
    @Upsert
    suspend fun upsert(entity: ChannelReliabilityEntity)
}

@Dao
interface ProviderHourlyStatsDao {
    // Upsert-with-increment, same ON CONFLICT...DO UPDATE idiom as BandwidthUsageDao.addUsage —
    // one row per (serverIndex, hourOfDay), incremented on every recorded playback outcome rather
    // than read-modify-write from Kotlin (which would race under concurrent playback/retry calls).
    @Query("""
        INSERT INTO provider_hourly_stats (serverIndex, hourOfDay, eventCount, sampleCount)
        VALUES (:serverIndex, :hourOfDay, :eventDelta, 1)
        ON CONFLICT(serverIndex, hourOfDay) DO UPDATE SET
            eventCount = eventCount + :eventDelta,
            sampleCount = sampleCount + 1
    """)
    suspend fun recordOutcome(serverIndex: Int, hourOfDay: Int, eventDelta: Int)

    @Query("SELECT * FROM provider_hourly_stats WHERE serverIndex = :serverIndex ORDER BY hourOfDay ASC")
    suspend fun getForProvider(serverIndex: Int): List<ProviderHourlyStatsEntity>

    @Query("SELECT DISTINCT serverIndex FROM provider_hourly_stats")
    suspend fun getTrackedServerIndexes(): List<Int>
}

@Dao
interface EpisodeWatchedDao {
    @Query("SELECT * FROM episode_watched WHERE seriesId = :id ORDER BY rowid DESC LIMIT 1")
    suspend fun launcherLatest(id: Int): EpisodeWatchedEntity?

    @Query("SELECT * FROM episode_watched WHERE rowid IN (SELECT MAX(rowid) FROM episode_watched GROUP BY seriesId) AND durationMs > 0 AND CAST(watchedMs AS REAL)/durationMs >= 0.95 ORDER BY rowid DESC LIMIT 10")
    suspend fun launcherCompleted(): List<EpisodeWatchedEntity>

    @Upsert
    suspend fun upsert(entity: EpisodeWatchedEntity)
    @Query("SELECT * FROM episode_watched WHERE seriesId = :seriesId")
    suspend fun getForSeries(seriesId: Int): List<EpisodeWatchedEntity>
    @Query("SELECT EXISTS(SELECT 1 FROM episode_watched WHERE seriesId = :seriesId AND season = :season AND episode = :episode)")
    suspend fun isWatched(seriesId: Int, season: Int, episode: Int): Boolean
    // Every watched episode across every series — needed for cross-device sync, which pushes a
    // complete snapshot rather than looping per-seriesId (SyncManager doesn't otherwise know
    // every seriesId with watched episodes ahead of time).
    @Query("SELECT * FROM episode_watched")
    suspend fun getAll(): List<EpisodeWatchedEntity>
    // Ensures a row exists without touching watchedAt (which marks the episode as fully
    // "watched" in SeriesDetailActivity's UI dot) — a plain progress save mid-episode must not
    // create a false completed-watch marker for an episode never previously finished.
    @Query("INSERT OR IGNORE INTO episode_watched (seriesId, season, episode, watchedAt, watchedMs, durationMs) VALUES (:seriesId, :season, :episode, 0, 0, 0)")
    suspend fun ensureRow(seriesId: Int, season: Int, episode: Int)
    @Query("UPDATE episode_watched SET watchedMs = :watchedMs, durationMs = :durationMs WHERE seriesId = :seriesId AND season = :season AND episode = :episode")
    suspend fun updateProgress(seriesId: Int, season: Int, episode: Int, watchedMs: Long, durationMs: Long)
    // Clears the series' dismissedFromContinueWatching flag on every episode progress save — a
    // dismissed series should reappear in Continue Watching once the user resumes it.
    @Query("UPDATE series SET dismissedFromContinueWatching = 0 WHERE seriesId = :seriesId")
    suspend fun clearContinueWatchingDismissal(seriesId: Int)
    suspend fun saveProgress(seriesId: Int, season: Int, episode: Int, watchedMs: Long, durationMs: Long) {
        ensureRow(seriesId, season, episode)
        updateProgress(seriesId, season, episode, watchedMs, durationMs)
        clearContinueWatchingDismissal(seriesId)
    }
    @Query("SELECT watchedMs FROM episode_watched WHERE seriesId = :seriesId AND season = :season AND episode = :episode")
    suspend fun getWatchedMs(seriesId: Int, season: Int, episode: Int): Long?
    @Query("SELECT durationMs FROM episode_watched WHERE seriesId = :seriesId AND season = :season AND episode = :episode")
    suspend fun getDurationMs(seriesId: Int, season: Int, episode: Int): Long?
    // Series with any episode progress (started or fully watched) — used to float
    // "watching/watched" series to the top of the main Series list.
    @Query("SELECT DISTINCT seriesId FROM episode_watched WHERE watchedAt > 0 OR watchedMs > 0")
    fun getSeriesIdsWithProgress(): kotlinx.coroutines.flow.Flow<List<Int>>

    // Watched History (series) — one row per finished episode, joined to the parent series for
    // its name/cover, most-recent-first. Uses the same 0.95 watchedMs/durationMs completion
    // ratio as getInProgressVod/getInProgressSeries rather than watchedAt, since watchedAt is
    // only ever set by Trakt import/cross-device sync (see SeriesDetailActivity's kdoc) — a
    // user who's never connected Trakt would otherwise see an empty history despite having
    // actually finished episodes locally. rowid stands in for "most recently watched" (no
    // per-row timestamp exists for local completion), same convention getInProgressSeries uses.
    @Query("""
        SELECT ew.seriesId AS seriesId, s.name AS seriesName, s.cover AS seriesCover,
               ew.season AS season, ew.episode AS episode, ew.rowid AS watchedAt
        FROM episode_watched ew
        INNER JOIN series s ON s.seriesId = ew.seriesId
        WHERE ew.durationMs > 0 AND ew.watchedMs > 0
          AND CAST(ew.watchedMs AS REAL) / ew.durationMs >= 0.95
        ORDER BY ew.rowid DESC
    """)
    fun getWatchHistoryEpisodes(): kotlinx.coroutines.flow.Flow<List<WatchedEpisodeRow>>

    // "Previously on..." recap card (SeriesDetailActivity) — last few COMPLETED episodes for one
    // series, most recent first. Same 0.95 completion-ratio + rowid-recency convention as
    // getWatchHistoryEpisodes/getInProgressSeries above, deliberately NOT watchedAt (only ever
    // set by Trakt import/cross-device sync, see those kdocs — would leave the recap empty for
    // anyone who's never connected Trakt despite having really finished episodes locally).
    @Query("""
        SELECT season, episode FROM episode_watched
        WHERE seriesId = :seriesId AND durationMs > 0 AND watchedMs > 0
          AND CAST(watchedMs AS REAL) / durationMs >= 0.95
        ORDER BY rowid DESC
        LIMIT :limit
    """)
    suspend fun getRecentlyCompletedEpisodes(seriesId: Int, limit: Int = 3): List<CompletedEpisodeRef>
}

data class CompletedEpisodeRef(val season: Int, val episode: Int)

data class WatchedEpisodeRow(
    val seriesId: Int,
    val seriesName: String,
    val seriesCover: String?,
    val season: Int,
    val episode: Int,
    val watchedAt: Long
)

@Dao
interface MergedChannelDao {
    @Query("SELECT COUNT(*) FROM merged_channels")
    suspend fun count(): Int
    // When this provider's channel list was last synced, for Provider Health.
    @Query("SELECT MAX(cachedAt) FROM merged_channels WHERE serverIndex = :serverIndex")
    suspend fun lastCachedAt(serverIndex: Int): Long?

    @Query("SELECT * FROM merged_channels WHERE isHidden = 0 ORDER BY serverIndex ASC, num ASC")
    fun getAllRaw(): Flow<List<MergedChannelEntity>>
    fun getAll(): Flow<List<MergedChannelEntity>> = getAllRaw().retryOnTornRead()
    // See ChannelDao.getFirstChannel's matching kdoc — same purpose, scoped to one server.
    @Query("SELECT * FROM merged_channels WHERE serverIndex = :serverIndex AND isHidden = 0 LIMIT 1")
    suspend fun getFirstChannel(serverIndex: Int): MergedChannelEntity?
    @Upsert
    suspend fun upsertAll(channels: List<MergedChannelEntity>)
    @Query("DELETE FROM merged_channels")
    suspend fun clearAll()
    // A per-server clear, used instead of clearAll() when refreshing — a server whose fetch
    // failed contributes no new rows, so wiping the whole table would permanently delete that
    // server's (still possibly correct) cached channels and favorites, not just staleness.
    @Query("DELETE FROM merged_channels WHERE serverIndex = :serverIndex")
    suspend fun clearForServer(serverIndex: Int)

    // Removing a provider from extraServers shifts every later provider's index down by one
    // (see SettingsActivity's "Remove" button). Xtream-sourced rows used to just get wiped
    // wholesale on any removal and rely on the next refresh to repopulate everyone under their
    // new index — fine for those, since refreshMergedChannels() can always re-fetch them. It is
    // NOT fine for an m3u-type source: refreshMergedChannels() intentionally never touches those
    // (see its kdoc), so wiping them on an unrelated provider's removal destroyed the only copy
    // of that playlist's channels/favorites permanently. This re-indexes the survivors in place
    // instead, so nothing needs to be wiped or re-fetched at all.
    //
    // Done in two passes through a safe offset range rather than one direct
    // "serverIndex = serverIndex - 1" UPDATE: streamId is only unique WITHIN one provider, so two
    // different surviving providers can share a streamId. A single UPDATE processes affected rows
    // in whatever order SQLite chooses (not guaranteed to be ascending serverIndex) — if the row
    // for the higher of two same-streamId providers happens to be written first, its new
    // (serverIndex, streamId) can momentarily collide with the lower provider's row, which hasn't
    // moved yet, and the whole UPDATE throws mid-way against the composite primary key. Shifting
    // every affected row into an offset range first (guaranteed to collide with nothing, since no
    // real serverIndex is ever anywhere near that range) and then down to its real final index in
    // a second pass makes every write in both passes collision-free by construction, regardless of
    // row-processing order — the standard technique for renumbering rows sharing a key column.
    // Wrapped in one @Transaction so a crash between the two passes can't leave rows stuck in the
    // offset range instead of failing atomically.
    @Query("UPDATE merged_channels SET serverIndex = serverIndex + 1000000 WHERE serverIndex > :removedIndex")
    suspend fun offsetServerIndicesAfter(removedIndex: Int)

    @Query("UPDATE merged_channels SET serverIndex = serverIndex - 1000001 WHERE serverIndex > 1000000")
    suspend fun unoffsetServerIndices()

    @androidx.room.Transaction
    suspend fun decrementServerIndicesAfter(removedIndex: Int) {
        offsetServerIndicesAfter(removedIndex)
        unoffsetServerIndices()
    }

    @Query("SELECT serverIndex, serverNickname, COUNT(*) as channelCount FROM merged_channels WHERE isHidden = 0 GROUP BY serverIndex, serverNickname ORDER BY serverIndex")
    fun getServerSummaries(): Flow<List<MergedServerSummary>>

    // Every channel for one server regardless of category — needed to resolve XMLTV channels
    // to merged-channel streamIds the same way fetchXmltvEpg resolves against the primary
    // provider's full channel list (getByServerAndCategory requires a specific/null category,
    // not "any category").
    @Query("SELECT * FROM merged_channels WHERE serverIndex = :serverIndex")
    suspend fun getAllForServerRaw(serverIndex: Int): List<MergedChannelEntity>
    suspend fun getAllForServer(serverIndex: Int): List<MergedChannelEntity> = rereadIfTorn { getAllForServerRaw(serverIndex) }

    @Query("SELECT categoryId, categoryName, COUNT(*) as channelCount FROM merged_channels WHERE serverIndex = :serverIndex AND isHidden = 0 GROUP BY categoryId, categoryName ORDER BY categoryName")
    fun getCategorySummaries(serverIndex: Int): Flow<List<MergedCategorySummary>>

    @Query("SELECT * FROM merged_channels WHERE serverIndex = :serverIndex AND (categoryId = :categoryId OR (categoryId IS NULL AND :categoryId IS NULL)) AND isHidden = 0 ORDER BY num")
    fun getByServerAndCategoryRaw(serverIndex: Int, categoryId: String?): Flow<List<MergedChannelEntity>>
    fun getByServerAndCategory(serverIndex: Int, categoryId: String?): Flow<List<MergedChannelEntity>> = getByServerAndCategoryRaw(serverIndex, categoryId).retryOnTornRead()

    // Single-row lookup by composite key — used by recording retry to re-resolve a merged
    // channel's current URL/name without pulling the whole table.
    @Query("SELECT * FROM merged_channels WHERE serverIndex = :serverIndex AND streamId = :streamId LIMIT 1")
    suspend fun getByIndexAndId(serverIndex: Int, streamId: Int): MergedChannelEntity?
    // Handoff's accent-tolerant fallback (AppHandoffCatalog.likePattern): a bounded LIKE, used only when FTS finds nothing.
    @Query("SELECT * FROM merged_channels WHERE serverIndex = :serverIndex AND name LIKE :pattern AND isHidden = 0 LIMIT 200")
    suspend fun findByNameLike(serverIndex: Int, pattern: String): List<MergedChannelEntity>

    // A reminder only stored the numeric id. The same id can exist on more than one provider,
    // so callers still prefer a known serverIndex when they have one.
    @Query("SELECT * FROM merged_channels WHERE streamId = :streamId")
    suspend fun getByStreamId(streamId: Int): List<MergedChannelEntity>
    @Query("SELECT * FROM merged_channels WHERE serverIndex = :serverIndex AND streamId IN (:ids)")
    suspend fun getByServerAndIds(serverIndex: Int, ids: List<Int>): List<MergedChannelEntity>
    // Home rows (HomeLayout): one category on one provider, bounded.
    @Query("SELECT * FROM merged_channels WHERE serverIndex = :serverIndex AND (categoryId = :categoryId OR (categoryId IS NULL AND :categoryId IS NULL)) AND isHidden = 0 ORDER BY num LIMIT :limit")
    suspend fun getByServerAndCategoryLimited(serverIndex: Int, categoryId: String?, limit: Int): List<MergedChannelEntity>

    // Searches across every configured server at once (not scoped to a selected server/
    // category) — matches how search already works on every other tab in this app.
    @Query("""
        SELECT merged_channels.* FROM merged_channels
        JOIN merged_channels_fts ON merged_channels.rowid = merged_channels_fts.docid
        WHERE merged_channels_fts MATCH :query AND merged_channels.isHidden = 0
        ORDER BY merged_channels.serverIndex, merged_channels.num
        LIMIT 200
    """)
    fun search(query: String): Flow<List<MergedChannelEntity>>
    // The same search over just [servers] (the switched-on providers), limited after that filter, so
    // a switched-off provider's matches can't fill the window (Mosaic's channel picker).
    @Query("""
        SELECT merged_channels.* FROM merged_channels
        JOIN merged_channels_fts ON merged_channels.rowid = merged_channels_fts.docid
        WHERE merged_channels_fts MATCH :query AND merged_channels.isHidden = 0
            AND merged_channels.serverIndex IN (:servers)
        ORDER BY merged_channels.serverIndex, merged_channels.num
        LIMIT :limit
    """)
    suspend fun searchOn(query: String, servers: List<Int>, limit: Int): List<MergedChannelEntity>

    // Favorites/folders for merged channels, same shape as ChannelDao's — reuses the same
    // FavoriteFolderEntity rows (shared folder names) so "the way favorites work for the
    // primary provider" applies here too, just scoped to this table.
    @Query("SELECT serverIndex, streamId, isFavorite, favoriteFolderId, manualGenre, favOrder, isHidden FROM merged_channels")
    suspend fun getUserDataRaw(): List<MergedChannelUserData>
    suspend fun getUserData(): List<MergedChannelUserData> = rereadIfTorn { getUserDataRaw() }
    @Query("SELECT * FROM merged_channels WHERE isFavorite = 1 AND isHidden = 0 ORDER BY favOrder ASC, name ASC")
    fun getAllFavorites(): Flow<List<MergedChannelEntity>>
    @Query("SELECT * FROM merged_channels WHERE isFavorite = 1 AND favoriteFolderId = :folderId AND isHidden = 0 ORDER BY favOrder ASC, name ASC")
    fun getFavoritesInFolder(folderId: Int): Flow<List<MergedChannelEntity>>
    @Query("SELECT * FROM merged_channels WHERE isFavorite = 1 AND favoriteFolderId IS NULL AND isHidden = 0 ORDER BY favOrder ASC, name ASC")
    fun getUnfiledFavorites(): Flow<List<MergedChannelEntity>>
    @Query("UPDATE merged_channels SET favOrder = :order WHERE serverIndex = :serverIndex AND streamId = :streamId")
    suspend fun updateFavOrder(serverIndex: Int, streamId: Int, order: Int)
    @Query("SELECT favoriteFolderId, COUNT(*) as channelCount FROM merged_channels WHERE isFavorite = 1 AND isHidden = 0 GROUP BY favoriteFolderId")
    fun getFavoriteCountsByFolder(): Flow<List<FavoriteFolderCount>>
    @Query("UPDATE merged_channels SET isFavorite = :favorite WHERE serverIndex = :serverIndex AND streamId = :streamId")
    suspend fun setFavorite(serverIndex: Int, streamId: Int, favorite: Boolean)
    @Query("UPDATE merged_channels SET favoriteFolderId = :folderId, isFavorite = 1 WHERE serverIndex = :serverIndex AND streamId = :streamId")
    suspend fun setFavoriteFolder(serverIndex: Int, streamId: Int, folderId: Int?)
    @Query("UPDATE merged_channels SET favoriteFolderId = NULL WHERE favoriteFolderId = :folderId")
    suspend fun clearFolderFromChannels(folderId: Int)
    // Hide-individual-channel support, same shape as MergedVodDao's bulkSetHidden/getHidden.
    @Query("UPDATE merged_channels SET isHidden = 1 WHERE serverIndex = :serverIndex AND streamId IN (:streamIds)")
    suspend fun bulkSetHidden(serverIndex: Int, streamIds: List<Int>)
    @Query("SELECT * FROM merged_channels WHERE isHidden = 1 ORDER BY serverIndex ASC, name ASC")
    fun getHidden(): Flow<List<MergedChannelEntity>>
    @Query("UPDATE merged_channels SET isHidden = 0 WHERE serverIndex = :serverIndex AND streamId = :streamId")
    suspend fun unhide(serverIndex: Int, streamId: Int)
    @Query("UPDATE merged_channels SET manualGenre = :genre WHERE serverIndex = :serverIndex AND streamId IN (:streamIds)")
    suspend fun bulkSetManualGenre(serverIndex: Int, streamIds: List<Int>, genre: String?)
    // As ChannelDao's, for moving favorites (FavoriteMover).
    @Query("SELECT streamId, name, categoryId, categoryName, epgChannelId, num FROM merged_channels WHERE serverIndex = :serverIndex AND isHidden = 0 AND streamId > :after ORDER BY streamId LIMIT :limit")
    suspend fun matchPage(serverIndex: Int, after: Long, limit: Int): List<ChannelMatchRow>
    @Query("UPDATE merged_channels SET isFavorite = :favorite, favoriteFolderId = :folderId, favOrder = :order, manualGenre = :genre WHERE serverIndex = :serverIndex AND streamId = :streamId")
    suspend fun putFavorite(serverIndex: Int, streamId: Int, favorite: Boolean, folderId: Int?, order: Int, genre: String?)
}

data class MergedChannelUserData(val serverIndex: Int, val streamId: Int, val isFavorite: Boolean, val favoriteFolderId: Int?, val manualGenre: String?, val favOrder: Int = 0, val isHidden: Boolean = false)

// Movies-tab equivalent of MergedChannelDao — same shape throughout (per-server clear on
// refresh, favorites/folders reusing FavoriteFolderEntity), see MergedVodEntity kdoc.
@Dao
interface MergedVodDao {
    @Query("SELECT * FROM merged_vod WHERE isHidden = 0 ORDER BY serverIndex ASC, name ASC")
    fun getAllRaw(): Flow<List<MergedVodEntity>>
    fun getAll(): Flow<List<MergedVodEntity>> = getAllRaw().retryOnTornRead()

    // Cross-provider "Recently Added" for the TV home landing screen — same added-string
    // ordering as VodDao.getRecentlyAddedVod, spanning every configured secondary provider at
    // once rather than scoped to one serverIndex like getByServerAndCategory is.
    @Query("SELECT * FROM merged_vod WHERE isHidden = 0 ORDER BY added DESC, name ASC LIMIT 20")
    fun getRecentlyAdded(): Flow<List<MergedVodEntity>>
    @Upsert
    suspend fun upsertAll(vod: List<MergedVodEntity>)
    @Query("DELETE FROM merged_vod")
    suspend fun clearAll()
    @Query("DELETE FROM merged_vod WHERE serverIndex = :serverIndex")
    suspend fun clearForServer(serverIndex: Int)
    // One group's movies loaded by themselves (Roost).
    @Query("SELECT serverIndex, streamId, isFavorite, favoriteFolderId, watchedMs, durationMs, isHidden FROM merged_vod WHERE serverIndex = :serverIndex AND streamId IN (:ids)")
    suspend fun getUserDataByIds(serverIndex: Int, ids: List<Int>): List<MergedVodUserData>
    @Query("SELECT streamId FROM merged_vod WHERE serverIndex = :serverIndex AND categoryId = :categoryId")
    suspend fun idsInCategory(serverIndex: Int, categoryId: String): List<Int>
    @Query("SELECT COUNT(*) FROM merged_vod WHERE serverIndex = :serverIndex AND categoryId = :categoryId")
    suspend fun countInCategory(serverIndex: Int, categoryId: String): Int
    @Query("""
        DELETE FROM merged_vod WHERE serverIndex = :serverIndex AND streamId IN (:ids)
        AND isFavorite = 0 AND favoriteFolderId IS NULL AND watchedMs = 0 AND durationMs = 0 AND isHidden = 0
    """)
    suspend fun deleteStaleByIds(serverIndex: Int, ids: List<Int>)
    /** The providers with any movies stored. */
    @Query("SELECT DISTINCT serverIndex FROM merged_vod")
    suspend fun serverIndexesStored(): List<Int>

    @Query("SELECT serverIndex, serverNickname, COUNT(*) as vodCount FROM merged_vod GROUP BY serverIndex, serverNickname ORDER BY serverIndex")
    fun getServerSummaries(): Flow<List<MergedVodServerSummary>>

    @Query("SELECT * FROM merged_vod WHERE serverIndex = :serverIndex")
    suspend fun getAllForServerRaw(serverIndex: Int): List<MergedVodEntity>
    suspend fun getAllForServer(serverIndex: Int): List<MergedVodEntity> = rereadIfTorn { getAllForServerRaw(serverIndex) }

    @Query("SELECT categoryId, categoryName, COUNT(*) as vodCount FROM merged_vod WHERE serverIndex = :serverIndex GROUP BY categoryId, categoryName ORDER BY categoryName")
    fun getCategorySummaries(serverIndex: Int): Flow<List<MergedVodCategorySummary>>

    @Query("SELECT * FROM merged_vod WHERE serverIndex = :serverIndex AND (categoryId = :categoryId OR (categoryId IS NULL AND :categoryId IS NULL)) AND isHidden = 0 ORDER BY name")
    fun getByServerAndCategoryRaw(serverIndex: Int, categoryId: String?): Flow<List<MergedVodEntity>>
    fun getByServerAndCategory(serverIndex: Int, categoryId: String?): Flow<List<MergedVodEntity>> = getByServerAndCategoryRaw(serverIndex, categoryId).retryOnTornRead()

    @Query("SELECT * FROM merged_vod WHERE serverIndex = :serverIndex AND streamId = :streamId LIMIT 1")
    suspend fun getByIndexAndId(serverIndex: Int, streamId: Int): MergedVodEntity?

    // My Channels: one extra provider's picked movies.
    @Query("SELECT * FROM merged_vod WHERE serverIndex = :serverIndex AND streamId IN (:streamIds) AND isHidden = 0")
    suspend fun getByIndexAndIds(serverIndex: Int, streamIds: List<Int>): List<MergedVodEntity>

    /** Smart Channels: one extra provider's movies a page at a time, by id (the primary key's index). */
    @Query("SELECT * FROM merged_vod WHERE serverIndex = :serverIndex AND isHidden = 0 AND streamId > :after ORDER BY streamId ASC LIMIT :limit")
    suspend fun getPageAfter(serverIndex: Int, after: Int, limit: Int): List<MergedVodEntity>

    // My Channels movie picker with nothing typed: the newest from the extra providers.
    @Query("SELECT * FROM merged_vod WHERE isHidden = 0 ORDER BY added DESC, name ASC LIMIT :limit")
    suspend fun getRecentlyAddedLimited(limit: Int): List<MergedVodEntity>
    // Handoff's accent-tolerant fallback (AppHandoffCatalog.likePattern): a bounded LIKE, used only when FTS finds nothing.
    @Query("SELECT * FROM merged_vod WHERE serverIndex = :serverIndex AND name LIKE :pattern AND isHidden = 0 LIMIT 200")
    suspend fun findByNameLike(serverIndex: Int, pattern: String): List<MergedVodEntity>

    @Query("""
        SELECT merged_vod.* FROM merged_vod
        JOIN merged_vod_fts ON merged_vod.rowid = merged_vod_fts.docid
        WHERE merged_vod_fts MATCH :query AND merged_vod.isHidden = 0
        ORDER BY merged_vod.serverIndex, merged_vod.name
        LIMIT 200
    """)
    fun search(query: String): Flow<List<MergedVodEntity>>

    // See VodDao.searchVodFiltered. [categoryNames]: the allowed category names, each wrapped in
    // char(31); null for all.
    @Query("""
        SELECT merged_vod.* FROM merged_vod
        JOIN merged_vod_fts ON merged_vod.rowid = merged_vod_fts.docid
        WHERE merged_vod_fts MATCH :query AND merged_vod.isHidden = 0
        AND (:favoritesOnly = 0 OR merged_vod.isFavorite = 1)
        AND (:categoryNames IS NULL OR instr(:categoryNames, char(31) || IFNULL(merged_vod.categoryName, '') || char(31)) > 0)
        ORDER BY LENGTH(merged_vod.name)
        LIMIT :limit
    """)
    suspend fun searchFiltered(query: String, favoritesOnly: Boolean, categoryNames: String?, limit: Int): List<MergedVodEntity>

    @Query("SELECT DISTINCT categoryName FROM merged_vod WHERE isHidden = 0")
    suspend fun getCategoryNames(): List<String?>

    @Query("SELECT serverIndex, streamId, isFavorite, favoriteFolderId, watchedMs, durationMs, isHidden FROM merged_vod")
    suspend fun getUserDataRaw(): List<MergedVodUserData>
    suspend fun getUserData(): List<MergedVodUserData> = rereadIfTorn { getUserDataRaw() }
    @Query("SELECT * FROM merged_vod WHERE isFavorite = 1 AND isHidden = 0 ORDER BY name ASC")
    fun getAllFavorites(): Flow<List<MergedVodEntity>>
    // Concierge: other providers' movies started or watched, and their favorites.
    @Query("SELECT serverIndex, streamId AS id, name FROM merged_vod WHERE watchedMs > 0")
    suspend fun watchedRefs(): List<com.iptvapp.data.local.entities.TitleRef>
    @Query("SELECT serverIndex, streamId AS id, name FROM merged_vod WHERE isFavorite = 1")
    suspend fun favoriteRefs(): List<com.iptvapp.data.local.entities.TitleRef>
    @Query("SELECT * FROM merged_vod WHERE isFavorite = 1 AND favoriteFolderId = :folderId AND isHidden = 0 ORDER BY name ASC")
    fun getFavoritesInFolder(folderId: Int): Flow<List<MergedVodEntity>>
    @Query("SELECT * FROM merged_vod WHERE isFavorite = 1 AND favoriteFolderId IS NULL AND isHidden = 0 ORDER BY name ASC")
    fun getUnfiledFavorites(): Flow<List<MergedVodEntity>>
    @Query("SELECT favoriteFolderId, COUNT(*) as channelCount FROM merged_vod WHERE isFavorite = 1 GROUP BY favoriteFolderId")
    fun getFavoriteCountsByFolder(): Flow<List<FavoriteFolderCount>>
    @Query("UPDATE merged_vod SET isFavorite = :favorite WHERE serverIndex = :serverIndex AND streamId = :streamId")
    suspend fun setFavorite(serverIndex: Int, streamId: Int, favorite: Boolean)
    @Query("UPDATE merged_vod SET favoriteFolderId = :folderId, isFavorite = 1 WHERE serverIndex = :serverIndex AND streamId = :streamId")
    suspend fun setFavoriteFolder(serverIndex: Int, streamId: Int, folderId: Int?)
    @Query("UPDATE merged_vod SET favoriteFolderId = NULL WHERE favoriteFolderId = :folderId")
    suspend fun clearFolderFromChannels(folderId: Int)
    // Hide-individual-item support, same shape as MergedSeriesDao's hide/unhide/getHidden.
    @Query("UPDATE merged_vod SET isHidden = 1 WHERE serverIndex = :serverIndex AND streamId IN (:streamIds)")
    suspend fun bulkSetHidden(serverIndex: Int, streamIds: List<Int>)
    @Query("SELECT * FROM merged_vod WHERE isHidden = 1 ORDER BY serverIndex ASC, name ASC")
    fun getHidden(): Flow<List<MergedVodEntity>>
    // Watch-progress support, same shape as VodDao's updateWatchProgress/getWatchedMs/getDurationMs.
    @Query("UPDATE merged_vod SET watchedMs = :watchedMs, durationMs = :durationMs WHERE serverIndex = :serverIndex AND streamId = :streamId")
    suspend fun updateWatchProgress(serverIndex: Int, streamId: Int, watchedMs: Long, durationMs: Long)
    @Query("SELECT watchedMs FROM merged_vod WHERE serverIndex = :serverIndex AND streamId = :streamId")
    suspend fun getWatchedMs(serverIndex: Int, streamId: Int): Long?
    @Query("SELECT durationMs FROM merged_vod WHERE serverIndex = :serverIndex AND streamId = :streamId")
    suspend fun getDurationMs(serverIndex: Int, streamId: Int): Long?
}

data class MergedVodUserData(
    val serverIndex: Int, val streamId: Int, val isFavorite: Boolean, val favoriteFolderId: Int?,
    val watchedMs: Long = 0L, val durationMs: Long = 0L, val isHidden: Boolean = false
)

// Series-tab equivalent of MergedVodDao — same shape throughout, see MergedSeriesEntity kdoc.
@Dao
interface MergedSeriesDao {
    @Query("SELECT * FROM merged_series WHERE isHidden = 0 ORDER BY serverIndex ASC, name ASC")
    fun getAllRaw(): Flow<List<MergedSeriesEntity>>
    fun getAll(): Flow<List<MergedSeriesEntity>> = getAllRaw().retryOnTornRead()
    @Upsert
    suspend fun upsertAll(series: List<MergedSeriesEntity>)
    @Query("DELETE FROM merged_series")
    suspend fun clearAll()
    @Query("DELETE FROM merged_series WHERE serverIndex = :serverIndex")
    suspend fun clearForServer(serverIndex: Int)
    // One group's series loaded by themselves (Roost).
    @Query("SELECT serverIndex, seriesId, isFavorite, favoriteFolderId, isHidden FROM merged_series WHERE serverIndex = :serverIndex AND seriesId IN (:ids)")
    suspend fun getUserDataByIds(serverIndex: Int, ids: List<Int>): List<MergedSeriesUserData>
    @Query("SELECT seriesId FROM merged_series WHERE serverIndex = :serverIndex AND categoryId = :categoryId")
    suspend fun idsInCategory(serverIndex: Int, categoryId: String): List<Int>
    @Query("SELECT COUNT(*) FROM merged_series WHERE serverIndex = :serverIndex AND categoryId = :categoryId")
    suspend fun countInCategory(serverIndex: Int, categoryId: String): Int
    @Query("""
        DELETE FROM merged_series WHERE serverIndex = :serverIndex AND seriesId IN (:ids)
        AND isFavorite = 0 AND favoriteFolderId IS NULL AND isHidden = 0
    """)
    suspend fun deleteStaleByIds(serverIndex: Int, ids: List<Int>)
    /** The providers with any series stored. */
    @Query("SELECT DISTINCT serverIndex FROM merged_series")
    suspend fun serverIndexesStored(): List<Int>

    @Query("SELECT serverIndex, serverNickname, COUNT(*) as seriesCount FROM merged_series GROUP BY serverIndex, serverNickname ORDER BY serverIndex")
    fun getServerSummaries(): Flow<List<MergedSeriesServerSummary>>

    @Query("SELECT * FROM merged_series WHERE serverIndex = :serverIndex")
    suspend fun getAllForServerRaw(serverIndex: Int): List<MergedSeriesEntity>
    suspend fun getAllForServer(serverIndex: Int): List<MergedSeriesEntity> = rereadIfTorn { getAllForServerRaw(serverIndex) }

    @Query("SELECT categoryId, categoryName, COUNT(*) as seriesCount FROM merged_series WHERE serverIndex = :serverIndex GROUP BY categoryId, categoryName ORDER BY categoryName")
    fun getCategorySummaries(serverIndex: Int): Flow<List<MergedSeriesCategorySummary>>

    @Query("SELECT * FROM merged_series WHERE serverIndex = :serverIndex AND (categoryId = :categoryId OR (categoryId IS NULL AND :categoryId IS NULL)) AND isHidden = 0 ORDER BY name")
    fun getByServerAndCategoryRaw(serverIndex: Int, categoryId: String?): Flow<List<MergedSeriesEntity>>
    fun getByServerAndCategory(serverIndex: Int, categoryId: String?): Flow<List<MergedSeriesEntity>> = getByServerAndCategoryRaw(serverIndex, categoryId).retryOnTornRead()

    @Query("SELECT * FROM merged_series WHERE serverIndex = :serverIndex AND seriesId = :seriesId LIMIT 1")
    suspend fun getByIndexAndId(serverIndex: Int, seriesId: Int): MergedSeriesEntity?

    // My Channels: one extra provider's picked series.
    @Query("SELECT * FROM merged_series WHERE serverIndex = :serverIndex AND seriesId IN (:seriesIds) AND isHidden = 0")
    suspend fun getByIndexAndIds(serverIndex: Int, seriesIds: List<Int>): List<MergedSeriesEntity>

    // My Channels series picker with nothing typed: favorites first, then A–Z.
    @Query("SELECT * FROM merged_series WHERE isHidden = 0 ORDER BY isFavorite DESC, name ASC LIMIT :limit")
    suspend fun getFirstLimited(limit: Int): List<MergedSeriesEntity>
    // Handoff's accent-tolerant fallback (AppHandoffCatalog.likePattern): a bounded LIKE, used only when FTS finds nothing.
    @Query("SELECT * FROM merged_series WHERE serverIndex = :serverIndex AND name LIKE :pattern AND isHidden = 0 LIMIT 200")
    suspend fun findByNameLike(serverIndex: Int, pattern: String): List<MergedSeriesEntity>

    @Query("""
        SELECT merged_series.* FROM merged_series
        JOIN merged_series_fts ON merged_series.rowid = merged_series_fts.docid
        WHERE merged_series_fts MATCH :query AND merged_series.isHidden = 0
        ORDER BY merged_series.serverIndex, merged_series.name
        LIMIT 200
    """)
    fun search(query: String): Flow<List<MergedSeriesEntity>>

    @Query("SELECT serverIndex, seriesId, isFavorite, favoriteFolderId, isHidden FROM merged_series")
    suspend fun getUserDataRaw(): List<MergedSeriesUserData>
    suspend fun getUserData(): List<MergedSeriesUserData> = rereadIfTorn { getUserDataRaw() }
    @Query("SELECT * FROM merged_series WHERE isFavorite = 1 AND isHidden = 0 ORDER BY name ASC")
    fun getAllFavorites(): Flow<List<MergedSeriesEntity>>
    // Concierge: shown series a page at a time.
    @Query("SELECT * FROM merged_series WHERE isHidden = 0 ORDER BY serverIndex, seriesId LIMIT :limit OFFSET :offset")
    suspend fun page(offset: Int, limit: Int): List<MergedSeriesEntity>
    // Hide-individual-show support, same shape as SeriesDao's hide/unhide/getHidden.
    @Query("UPDATE merged_series SET isHidden = 1 WHERE serverIndex = :serverIndex AND seriesId IN (:seriesIds)")
    suspend fun bulkSetHidden(serverIndex: Int, seriesIds: List<Int>)
    @Query("UPDATE merged_series SET isHidden = 0 WHERE serverIndex = :serverIndex AND seriesId = :seriesId")
    suspend fun setUnhidden(serverIndex: Int, seriesId: Int)
    @Query("SELECT * FROM merged_series WHERE isHidden = 1 ORDER BY serverIndex ASC, name ASC")
    fun getHidden(): Flow<List<MergedSeriesEntity>>
    @Query("SELECT * FROM merged_series WHERE isFavorite = 1 AND favoriteFolderId = :folderId ORDER BY name ASC")
    fun getFavoritesInFolder(folderId: Int): Flow<List<MergedSeriesEntity>>
    @Query("SELECT * FROM merged_series WHERE isFavorite = 1 AND favoriteFolderId IS NULL ORDER BY name ASC")
    fun getUnfiledFavorites(): Flow<List<MergedSeriesEntity>>
    @Query("SELECT favoriteFolderId, COUNT(*) as channelCount FROM merged_series WHERE isFavorite = 1 GROUP BY favoriteFolderId")
    fun getFavoriteCountsByFolder(): Flow<List<FavoriteFolderCount>>
    @Query("UPDATE merged_series SET isFavorite = :favorite WHERE serverIndex = :serverIndex AND seriesId = :seriesId")
    suspend fun setFavorite(serverIndex: Int, seriesId: Int, favorite: Boolean)
    // Long-pressing a merged-series category favorites every series in it at once (into an
    // optional folder), instead of requiring one tap per show — same bulk-by-category shape as
    // bulkSetHidden above, just setting isFavorite/favoriteFolderId instead of isHidden.
    @Query("UPDATE merged_series SET isFavorite = 1, favoriteFolderId = :folderId WHERE serverIndex = :serverIndex AND (categoryId = :categoryId OR (categoryId IS NULL AND :categoryId IS NULL))")
    suspend fun setFavoriteForCategory(serverIndex: Int, categoryId: String?, folderId: Int?)
    @Query("UPDATE merged_series SET favoriteFolderId = :folderId, isFavorite = 1 WHERE serverIndex = :serverIndex AND seriesId = :seriesId")
    suspend fun setFavoriteFolder(serverIndex: Int, seriesId: Int, folderId: Int?)
    @Query("UPDATE merged_series SET favoriteFolderId = NULL WHERE favoriteFolderId = :folderId")
    suspend fun clearFolderFromChannels(folderId: Int)
}

data class MergedSeriesUserData(val serverIndex: Int, val seriesId: Int, val isFavorite: Boolean, val favoriteFolderId: Int?, val isHidden: Boolean = false)

@Dao
interface DownloadedContentDao {
    // Drives the detail-page download icon/state reactively (Download / Downloading X% / Downloaded).
    @Query("SELECT * FROM downloaded_content WHERE streamId = :streamId LIMIT 1")
    fun observeByStreamId(streamId: Int): Flow<DownloadedContentEntity?>

    @Query("SELECT * FROM downloaded_content WHERE streamId = :streamId LIMIT 1")
    suspend fun getByStreamId(streamId: Int): DownloadedContentEntity?

    @Query("SELECT * FROM downloaded_content WHERE status = 'COMPLETE'")
    fun getAllCompleted(): Flow<List<DownloadedContentEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DownloadedContentEntity)

    @Query("UPDATE downloaded_content SET status = :status, progressPercent = :progressPercent WHERE streamId = :streamId")
    suspend fun updateProgress(streamId: Int, status: DownloadStatus, progressPercent: Int)

    // Fed by DownloadProgressListener's poll loop (Media3 has no periodic progress callback —
    // see that class's kdoc). bytesDownloaded doubles as the display value when the server
    // sends no Content-Length and percentDownloaded stays unset.
    @Query("UPDATE downloaded_content SET status = :status, progressPercent = :progressPercent, fileSizeBytes = :fileSizeBytes WHERE streamId = :streamId")
    suspend fun updateProgressAndBytes(streamId: Int, status: DownloadStatus, progressPercent: Int, fileSizeBytes: Long)

    @Query("UPDATE downloaded_content SET status = :status, progressPercent = :progressPercent, fileSizeBytes = :fileSizeBytes, downloadedAt = :downloadedAt WHERE streamId = :streamId")
    suspend fun markComplete(streamId: Int, status: DownloadStatus, progressPercent: Int, fileSizeBytes: Long, downloadedAt: Long)

    @Query("UPDATE downloaded_content SET status = :status WHERE streamId = :streamId")
    suspend fun setStatus(streamId: Int, status: DownloadStatus)

    @Query("SELECT downloadId FROM downloaded_content WHERE streamId = :streamId LIMIT 1")
    suspend fun getDownloadId(streamId: Int): String?

    @Query("DELETE FROM downloaded_content WHERE streamId = :streamId")
    suspend fun deleteByStreamId(streamId: Int)
}

@Dao
interface BandwidthUsageDao {
    // Accumulates onto whatever's already recorded for this provider/month rather than
    // overwriting — PlayerActivity's debounced flush calls this once per ~5-10s chunk of
    // playback, not once per month total.
    @Query("""
        INSERT INTO bandwidth_usage (serverIndex, yearMonth, bytesTransferred)
        VALUES (:serverIndex, :yearMonth, :bytes)
        ON CONFLICT(serverIndex, yearMonth) DO UPDATE SET bytesTransferred = bytesTransferred + :bytes
    """)
    suspend fun addUsage(serverIndex: Int, yearMonth: String, bytes: Long)

    @Query("SELECT * FROM bandwidth_usage WHERE yearMonth = :yearMonth AND bytesTransferred > 0 ORDER BY bytesTransferred DESC")
    suspend fun getUsageForMonth(yearMonth: String): List<BandwidthUsageEntity>

    @Query("SELECT bytesTransferred FROM bandwidth_usage WHERE serverIndex = :serverIndex AND yearMonth = :yearMonth")
    suspend fun getUsageForServerMonth(serverIndex: Int, yearMonth: String): Long?

    @Query("SELECT COALESCE(SUM(bytesTransferred), 0) FROM bandwidth_usage WHERE yearMonth = :yearMonth")
    suspend fun getTotalUsageForMonth(yearMonth: String): Long
}

@Dao
interface EpgDiffAlertDao {
    @Insert
    suspend fun insert(alert: EpgDiffAlertEntity)

    @Query("SELECT * FROM epg_diff_alerts WHERE shown = 0 ORDER BY timestamp ASC")
    suspend fun getUnshown(): List<EpgDiffAlertEntity>

    @Query("UPDATE epg_diff_alerts SET shown = 1 WHERE id IN (:ids)")
    suspend fun markShown(ids: List<Long>)

    // Everything up to the newest alert just shown — no id list, so no SQLite variable limit
    // (an IN list of 1000+ ids crashed the guide on Android 11).
    @Query("UPDATE epg_diff_alerts SET shown = 1 WHERE shown = 0 AND id <= :maxId")
    suspend fun markShownUpTo(maxId: Long)

    // Keeps the table from growing forever — only unshown rows and a short recent tail of
    // already-shown ones are worth keeping around.
    @Query("DELETE FROM epg_diff_alerts WHERE shown = 1 AND timestamp < :beforeMs")
    suspend fun pruneShownOlderThan(beforeMs: Long)
}
@Dao
interface FeedStatsDao {
    @Query("SELECT * FROM feed_stats WHERE profileId = :profileId AND serverIndex = :serverIndex AND streamId = :streamId")
    suspend fun get(profileId: String, serverIndex: Int, streamId: Int): FeedStatsEntity?

    // Callers pass a handful of failover candidates, never a whole catalog.
    @Query("SELECT * FROM feed_stats WHERE profileId = :profileId AND serverIndex = :serverIndex AND streamId IN (:streamIds)")
    suspend fun getForServer(profileId: String, serverIndex: Int, streamIds: List<Int>): List<FeedStatsEntity>

    @Upsert
    suspend fun upsert(entity: FeedStatsEntity)

    // Only channels actually watched have rows, so one provider's list stays small.
    @Query("SELECT * FROM feed_stats WHERE profileId = :profileId AND serverIndex = :serverIndex")
    suspend fun getAllForServer(profileId: String, serverIndex: Int): List<FeedStatsEntity>

    /** What is so old that it says nothing any more, and all but the [keep] newest of each profile. */
    @Query("DELETE FROM feed_stats WHERE updatedAt < :before OR (profileId = :profileId AND rowid NOT IN " +
        "(SELECT rowid FROM feed_stats WHERE profileId = :profileId ORDER BY updatedAt DESC LIMIT :keep))")
    suspend fun prune(profileId: String, before: Long, keep: Int)

    @Query("DELETE FROM feed_stats WHERE profileId = :profileId")
    suspend fun deleteProfile(profileId: String)

    // Removing an extra provider: drop its rows and move later providers down one, through the same
    // two-pass offset as MergedChannelDao.decrementServerIndicesAfter, since stream ids repeat across
    // providers and a one-pass UPDATE can collide on the key. The primary (-1) never moves.
    @Query("DELETE FROM feed_stats WHERE serverIndex = :serverIndex")
    suspend fun clearForServer(serverIndex: Int)

    @Query("UPDATE feed_stats SET serverIndex = serverIndex + 1000000 WHERE serverIndex > :removedIndex")
    suspend fun offsetServerIndicesAfter(removedIndex: Int)

    @Query("UPDATE feed_stats SET serverIndex = serverIndex - 1000001 WHERE serverIndex > 1000000")
    suspend fun unoffsetServerIndices()

    @androidx.room.Transaction
    suspend fun removeServer(removedIndex: Int) {
        clearForServer(removedIndex)
        offsetServerIndicesAfter(removedIndex)
        unoffsetServerIndices()
    }
}

@Dao
interface WatchLogDao {
    @Query("SELECT * FROM watch_log WHERE day = :day AND serverIndex = :serverIndex AND streamId = :streamId")
    suspend fun get(day: String, serverIndex: Int, streamId: Int): WatchLogEntity?

    @Upsert
    suspend fun upsert(entity: WatchLogEntity)

    // Days sort as text ("2026-10-28").
    @Query("SELECT * FROM watch_log WHERE day >= :fromDay")
    suspend fun since(fromDay: String): List<WatchLogEntity>

    @Query("DELETE FROM watch_log WHERE day < :beforeDay")
    suspend fun pruneBefore(beforeDay: String)

    // A provider slot that now means another login, or was removed: its history is kept but moved to
    // a retired index below every one in use (all below -1), so its stream ids never merge with the
    // new provider's or another retired slot's. Later providers move down one through the same
    // two-pass offset as feed_stats.
    @Query("UPDATE watch_log SET serverIndex = :retired WHERE serverIndex = :serverIndex")
    suspend fun moveSlot(serverIndex: Int, retired: Int)

    @Query("SELECT MIN(serverIndex) FROM watch_log")
    suspend fun lowestIndex(): Int?

    @androidx.room.Transaction
    suspend fun retire(serverIndex: Int) {
        moveSlot(serverIndex, minOf(lowestIndex() ?: -1, -1) - 1)
    }

    @Query("UPDATE watch_log SET serverIndex = serverIndex + 1000000 WHERE serverIndex > :removedIndex")
    suspend fun offsetServerIndicesAfter(removedIndex: Int)

    @Query("UPDATE watch_log SET serverIndex = serverIndex - 1000001 WHERE serverIndex > 1000000")
    suspend fun unoffsetServerIndices()

    @androidx.room.Transaction
    suspend fun removeServer(removedIndex: Int) {
        retire(removedIndex)
        offsetServerIndicesAfter(removedIndex)
        unoffsetServerIndices()
    }
}