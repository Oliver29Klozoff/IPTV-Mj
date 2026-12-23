package com.iptvapp.data.watch

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Query
import androidx.room.Upsert

/**
 * One title's [WatchState] for one profile. Kept beside the rows the app reads (vod_streams,
 * merged_vod, episode_watched, series), which always show the result for the active profile.
 * [provider] is a hash of the account (WatchStore.providerId), so it follows an account through a
 * reorder of the providers and never points at another account's titles.
 */
@Entity(tableName = "watch_state", primaryKeys = ["profileId", "provider", "kind", "id", "season", "episode"])
data class WatchStateEntity(
    val profileId: String,
    val provider: String,
    val kind: String,
    val id: Int,
    val season: Int,
    val episode: Int,
    val positionMs: Long,
    val durationMs: Long,
    val watchedAt: Long,
    val stamp: Long,
    val device: String,
    val back: Boolean,
    val hiddenStamp: Long,
    val oldPositionMs: Long,
    val oldDurationMs: Long,
    val oldWatchedAt: Long,
) {
    fun state() = WatchState(positionMs, durationMs, watchedAt, stamp, device, back, hiddenStamp, oldPositionMs, oldDurationMs, oldWatchedAt)
    fun key() = WatchKind.of(kind)?.let { WatchKey(provider, it, id, season, episode) }

    companion object {
        fun of(profileId: String, k: WatchKey, s: WatchState) = WatchStateEntity(
            profileId, k.provider, k.kind.code, k.id, k.season, k.episode, s.positionMs, s.durationMs, s.watchedAt, s.stamp, s.device,
            s.back, s.hiddenStamp, s.oldPositionMs, s.oldDurationMs, s.oldWatchedAt,
        )
    }
}

@Dao
interface WatchStateDao {
    @Query("SELECT * FROM watch_state WHERE profileId = :profileId AND provider = :provider AND kind = :kind AND id = :id AND season = :season AND episode = :episode")
    suspend fun get(profileId: String, provider: String, kind: String, id: Int, season: Int, episode: Int): WatchStateEntity?
    @Query("SELECT * FROM watch_state WHERE profileId = :profileId")
    suspend fun forProfile(profileId: String): List<WatchStateEntity>
    @Upsert
    suspend fun upsert(row: WatchStateEntity)
    @Query("DELETE FROM watch_state WHERE profileId = :profileId AND provider = :provider AND kind = :kind AND id = :id AND season = :season AND episode = :episode")
    suspend fun delete(profileId: String, provider: String, kind: String, id: Int, season: Int, episode: Int)
    @Query("DELETE FROM watch_state WHERE profileId = :profileId")
    suspend fun deleteProfile(profileId: String)
    /** Newest stamp of any episode of a series: the series row is hidden only while its removal is newer. */
    @Query("SELECT IFNULL(MAX(stamp), 0) FROM watch_state WHERE profileId = :profileId AND provider = :provider AND kind = 'e' AND id = :seriesId")
    suspend fun newestEpisode(profileId: String, provider: String, seriesId: Int): Long
    @Query("UPDATE OR REPLACE watch_state SET provider = :to WHERE provider = :from")
    suspend fun renameProvider(from: String, to: String)
    @Query("SELECT COUNT(*) FROM watch_state WHERE profileId = :profileId")
    suspend fun count(profileId: String): Int
    /** Keeps the [keep] titles most recently watched or changed. */
    @Query("DELETE FROM watch_state WHERE profileId = :profileId AND rowid NOT IN (SELECT rowid FROM watch_state WHERE profileId = :profileId ORDER BY MAX(stamp, hiddenStamp) DESC LIMIT :keep)")
    suspend fun prune(profileId: String, keep: Int)

    // The rows the app reads. Written only by WatchStore.
    @Query("SELECT watchedMs, durationMs, 0 AS watchedAt, dismissedFromContinueWatching AS hidden FROM vod_streams WHERE streamId = :id")
    suspend fun movieRow(id: Int): ProgressRow?
    @Query("SELECT lastWatchedAt FROM vod_streams WHERE streamId = :id")
    suspend fun movieSeenAt(id: Int): Long?
    @Query("SELECT watchedMs, durationMs, 0 AS watchedAt, 0 AS hidden FROM merged_vod WHERE serverIndex = :server AND streamId = :id")
    suspend fun extraMovieRow(server: Int, id: Int): ProgressRow?
    @Query("SELECT watchedMs, durationMs, watchedAt, 0 AS hidden FROM episode_watched WHERE seriesId = :id AND season = :season AND episode = :episode")
    suspend fun episodeRow(id: Int, season: Int, episode: Int): ProgressRow?
    @Query("SELECT 0 AS watchedMs, 0 AS durationMs, 0 AS watchedAt, dismissedFromContinueWatching AS hidden FROM series WHERE seriesId = :id")
    suspend fun seriesRow(id: Int): ProgressRow?
    @Query("UPDATE vod_streams SET watchedMs = :watchedMs, durationMs = :durationMs, dismissedFromContinueWatching = :hidden, lastWatchedAt = :at WHERE streamId = :id")
    suspend fun showMovie(id: Int, watchedMs: Long, durationMs: Long, hidden: Boolean, at: Long): Int
    @Query("UPDATE merged_vod SET watchedMs = :watchedMs, durationMs = :durationMs WHERE serverIndex = :server AND streamId = :id")
    suspend fun showExtraMovie(server: Int, id: Int, watchedMs: Long, durationMs: Long): Int
    @Query("DELETE FROM episode_watched WHERE seriesId = :id AND season = :season AND episode = :episode")
    suspend fun dropEpisode(id: Int, season: Int, episode: Int)
    @Query("INSERT INTO episode_watched (seriesId, season, episode, watchedAt, watchedMs, durationMs) VALUES (:id, :season, :episode, :watchedAt, :watchedMs, :durationMs)")
    suspend fun addEpisode(id: Int, season: Int, episode: Int, watchedAt: Long, watchedMs: Long, durationMs: Long)
    @Query("UPDATE series SET dismissedFromContinueWatching = :hidden WHERE seriesId = :id")
    suspend fun hideSeries(id: Int, hidden: Boolean): Int
    @Query("UPDATE series SET lastWatchedAt = MAX(lastWatchedAt, :at) WHERE seriesId = :id")
    suspend fun touchSeries(id: Int, at: Long)
    @Query("SELECT streamId AS id, name, watchedMs, durationMs, 0 AS season, 0 AS episode, 0 AS watchedAt FROM vod_streams WHERE watchedMs > 0")
    suspend fun startedMovies(): List<StartedRow>
    @Query("SELECT e.seriesId AS id, IFNULL(s.name, '') AS name, e.watchedMs AS watchedMs, e.durationMs AS durationMs, e.season AS season, e.episode AS episode, e.watchedAt AS watchedAt FROM episode_watched e LEFT JOIN series s ON s.seriesId = e.seriesId")
    suspend fun startedEpisodes(): List<StartedRow>
    @Query("SELECT streamId AS id, name, watchedMs, durationMs, 0 AS season, 0 AS episode, 0 AS watchedAt FROM merged_vod WHERE serverIndex = :server AND watchedMs > 0")
    suspend fun startedExtraMovies(server: Int): List<StartedRow>
    @Query("SELECT streamId AS id, name FROM vod_streams WHERE streamId IN (:ids)")
    suspend fun movieNames(ids: List<Int>): List<NameRow>
    @Query("SELECT seriesId AS id, name FROM series WHERE seriesId IN (:ids)")
    suspend fun seriesNames(ids: List<Int>): List<NameRow>
}

data class ProgressRow(val watchedMs: Long, val durationMs: Long, val watchedAt: Long, val hidden: Boolean)
data class StartedRow(val id: Int, val name: String, val watchedMs: Long, val durationMs: Long, val season: Int, val episode: Int, val watchedAt: Long)
data class NameRow(val id: Int, val name: String)
