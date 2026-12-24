package com.iptvapp.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.iptvapp.data.local.dao.*
import com.iptvapp.data.local.entities.*

@Database(
    entities = [
        ChannelEntity::class,
        CategoryEntity::class,
        VodEntity::class,
        SeriesEntity::class,
        EpgEntity::class,
        RecordingEntity::class,
        SeriesRecordingRule::class,
        SeriesRecordingEpisode::class,
        ChannelReliabilityEntity::class,
        EpisodeWatchedEntity::class,
        MergedChannelEntity::class,
        FavoriteFolderEntity::class,
        MergedVodEntity::class,
        MergedSeriesEntity::class,
        DownloadedContentEntity::class,
        ChannelFts::class,
        VodFts::class,
        SeriesFts::class,
        MergedChannelFts::class,
        MergedVodFts::class,
        MergedSeriesFts::class,
        BandwidthUsageEntity::class,
        ProviderHourlyStatsEntity::class,
        EpgDiffAlertEntity::class,
        FeedStatsEntity::class,
        EpgGuideSourceEntity::class,
        EpgGuideChannelEntity::class,
        EpgOverrideEntity::class,
        CommercialSegmentEntity::class,
        SmartChannelGroupEntity::class,
        SmartChannelMemberEntity::class,
        SmartChannelRejectionEntity::class,
        WatchLogEntity::class,
        com.iptvapp.data.watch.WatchStateEntity::class
    ],
    version = 53,
    exportSchema = true
)
abstract class IptvDatabase : RoomDatabase() {
    abstract fun channelDao(): ChannelDao
    abstract fun categoryDao(): CategoryDao
    abstract fun vodDao(): VodDao
    abstract fun seriesDao(): SeriesDao
    abstract fun epgDao(): EpgDao
    abstract fun recordingDao(): RecordingDao
    abstract fun seriesRecordingDao(): SeriesRecordingDao
    abstract fun reliabilityDao(): ReliabilityDao
    abstract fun episodeWatchedDao(): EpisodeWatchedDao
    abstract fun watchStateDao(): com.iptvapp.data.watch.WatchStateDao
    abstract fun mergedChannelDao(): MergedChannelDao
    abstract fun favoriteFolderDao(): FavoriteFolderDao
    abstract fun mergedVodDao(): MergedVodDao
    abstract fun mergedSeriesDao(): MergedSeriesDao
    abstract fun downloadedContentDao(): DownloadedContentDao
    abstract fun bandwidthUsageDao(): BandwidthUsageDao
    abstract fun providerHourlyStatsDao(): ProviderHourlyStatsDao
    abstract fun epgDiffAlertDao(): EpgDiffAlertDao
    abstract fun feedStatsDao(): FeedStatsDao
    abstract fun epgRepairDao(): com.iptvapp.data.local.dao.EpgRepairDao
    abstract fun commercialDao(): com.iptvapp.data.local.dao.CommercialDao
    abstract fun smartChannelDao(): SmartChannelDao
    abstract fun watchLogDao(): WatchLogDao

    companion object {
        const val DATABASE_NAME = "iptv_db"

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE vod_streams ADD COLUMN watchedMs INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE vod_streams ADD COLUMN durationMs INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE series ADD COLUMN watchedMs INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE series ADD COLUMN durationMs INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // recordings table removed; migration kept to preserve upgrade chain for existing users
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE channels ADD COLUMN streamUrl TEXT")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE channels ADD COLUMN favOrder INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE IF EXISTS recordings")
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE channels ADD COLUMN viewCount INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE channels ADD COLUMN isHidden INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS recordings (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        streamId INTEGER NOT NULL,
                        channelName TEXT NOT NULL,
                        scheduledStartMs INTEGER NOT NULL,
                        durationMs INTEGER NOT NULL,
                        outputPath TEXT NOT NULL,
                        status TEXT NOT NULL DEFAULT 'SCHEDULED'
                    )
                """.trimIndent())
            }
        }

        // Drop and recreate epg_entries to add nowPlaying and hasArchive columns
        // that were missing from older installs. EPG data is re-fetchable so data loss is fine.
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE IF EXISTS epg_entries")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS epg_entries (
                        id TEXT NOT NULL PRIMARY KEY,
                        streamId INTEGER NOT NULL,
                        title TEXT NOT NULL,
                        description TEXT NOT NULL,
                        startTimestamp INTEGER NOT NULL,
                        stopTimestamp INTEGER NOT NULL,
                        nowPlaying INTEGER NOT NULL DEFAULT 0,
                        hasArchive INTEGER NOT NULL DEFAULT 0
                    )
                """.trimIndent())
            }
        }

        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS channel_reliability (
                        streamId INTEGER NOT NULL PRIMARY KEY,
                        outcomes TEXT NOT NULL DEFAULT '',
                        lastUpdated INTEGER NOT NULL
                    )
                """.trimIndent())
            }
        }

        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS episode_watched (
                        seriesId INTEGER NOT NULL,
                        season INTEGER NOT NULL,
                        episode INTEGER NOT NULL,
                        watchedAt INTEGER NOT NULL,
                        PRIMARY KEY(seriesId, season, episode)
                    )
                """.trimIndent())
            }
        }

        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS merged_channels (
                        serverIndex INTEGER NOT NULL,
                        streamId INTEGER NOT NULL,
                        name TEXT NOT NULL,
                        streamIcon TEXT,
                        num INTEGER NOT NULL,
                        serverNickname TEXT NOT NULL,
                        cachedAt INTEGER NOT NULL,
                        PRIMARY KEY(serverIndex, streamId)
                    )
                """.trimIndent())
            }
        }

        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE merged_channels ADD COLUMN categoryId TEXT")
                db.execSQL("ALTER TABLE merged_channels ADD COLUMN categoryName TEXT")
            }
        }

        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS favorite_folders (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        name TEXT NOT NULL,
                        sortOrder INTEGER NOT NULL DEFAULT 0
                    )
                """.trimIndent())
                db.execSQL("ALTER TABLE channels ADD COLUMN favoriteFolderId INTEGER")
            }
        }

        val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE merged_channels ADD COLUMN isFavorite INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE merged_channels ADD COLUMN favoriteFolderId INTEGER")
            }
        }

        val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE recordings ADD COLUMN serverIndex INTEGER NOT NULL DEFAULT -1")
            }
        }

        val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE episode_watched ADD COLUMN watchedMs INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE episode_watched ADD COLUMN durationMs INTEGER NOT NULL DEFAULT 0")
            }
        }

        // epg_entries is a pure cache table (fully repopulated by the next EPG refresh, no
        // user-authored data), so a drop+recreate is safe here — needed because the primary
        // key changes from a bare `id` to composite (serverIndex, id) to support merged/
        // secondary-provider EPG without id/streamId collisions across servers.
        val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE IF EXISTS epg_entries")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS epg_entries (
                        serverIndex INTEGER NOT NULL DEFAULT -1,
                        id TEXT NOT NULL,
                        streamId INTEGER NOT NULL,
                        title TEXT NOT NULL,
                        description TEXT NOT NULL,
                        startTimestamp INTEGER NOT NULL,
                        stopTimestamp INTEGER NOT NULL,
                        nowPlaying INTEGER NOT NULL,
                        hasArchive INTEGER NOT NULL,
                        PRIMARY KEY(serverIndex, id)
                    )
                """.trimIndent())
            }
        }

        // Movies-tab equivalent of MIGRATION_13_14 (merged_channels' initial creation) — see
        // MergedVodEntity kdoc for why this exists as its own table.
        val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS merged_vod (
                        serverIndex INTEGER NOT NULL,
                        streamId INTEGER NOT NULL,
                        name TEXT NOT NULL,
                        streamIcon TEXT,
                        serverNickname TEXT NOT NULL,
                        categoryId TEXT,
                        categoryName TEXT,
                        rating TEXT,
                        containerExtension TEXT NOT NULL,
                        added TEXT,
                        isFavorite INTEGER NOT NULL DEFAULT 0,
                        favoriteFolderId INTEGER,
                        cachedAt INTEGER NOT NULL,
                        PRIMARY KEY(serverIndex, streamId)
                    )
                """.trimIndent())
            }
        }

        // Series-tab equivalent of MIGRATION_20_21 (merged_vod's creation) — see
        // MergedSeriesEntity kdoc.
        val MIGRATION_21_22 = object : Migration(21, 22) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS merged_series (
                        serverIndex INTEGER NOT NULL,
                        seriesId INTEGER NOT NULL,
                        name TEXT NOT NULL,
                        cover TEXT,
                        plot TEXT,
                        genre TEXT,
                        rating TEXT,
                        serverNickname TEXT NOT NULL,
                        categoryId TEXT,
                        categoryName TEXT,
                        isFavorite INTEGER NOT NULL DEFAULT 0,
                        favoriteFolderId INTEGER,
                        cachedAt INTEGER NOT NULL,
                        PRIMARY KEY(serverIndex, seriesId)
                    )
                """.trimIndent())
            }
        }

        // Adds hide-individual-show support to Series (both primary and merged) — same
        // isHidden pattern ChannelEntity already established for Live channels, filtered out
        // of the normal list the same way (unhide-able from Settings > Display, mirroring
        // "Hidden Channels").
        val MIGRATION_22_23 = object : Migration(22, 23) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE series ADD COLUMN isHidden INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE merged_series ADD COLUMN isHidden INTEGER NOT NULL DEFAULT 0")
            }
        }

        // Adds hide-individual-item support to merged VOD (same isHidden pattern as
        // MIGRATION_22_23's merged_series), plus watch-progress tracking merged VOD never had
        // ("a later stretch goal" per MergedVodEntity's original kdoc) — needed for both the
        // watched-first sort primary Movies already has and a Clear Progress action.
        val MIGRATION_23_24 = object : Migration(23, 24) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE merged_vod ADD COLUMN watchedMs INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE merged_vod ADD COLUMN durationMs INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE merged_vod ADD COLUMN isHidden INTEGER NOT NULL DEFAULT 0")
            }
        }

        // Dismiss flags for Continue Watching rows — separate from watchedMs so dismissing a
        // row doesn't destroy the actual resume position. Cleared automatically the next time
        // progress is saved (see VodDao.updateWatchProgress / EpisodeWatchedDao.saveProgress),
        // so a dismissed item reappears once the user actually resumes watching it.
        val MIGRATION_24_25 = object : Migration(24, 25) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE vod_streams ADD COLUMN dismissedFromContinueWatching INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE series ADD COLUMN dismissedFromContinueWatching INTEGER NOT NULL DEFAULT 0")
            }
        }

        // A FAILED recording previously gave zero indication of why — connection-limit
        // rejection, network blip, and storage failure all looked identical. See
        // RecordingService.classifyFailureReason.
        val MIGRATION_25_26 = object : Migration(25, 26) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE recordings ADD COLUMN failureReason TEXT")
            }
        }

        // Lets a finished recording carry the EPG program title it was captured under, so
        // playing it back can scrobble the right title to Trakt instead of the channel name
        // (which isn't a program identity at all). See RecordingEntity.programTitle kdoc.
        val MIGRATION_26_27 = object : Migration(26, 27) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE recordings ADD COLUMN programTitle TEXT")
            }
        }

        // Backs ContinueWatchingCleanupWorker's staleness check — neither table previously
        // tracked when watch progress was last actually saved (cachedAt only reflects catalog
        // refresh time), so there was no way to tell a recently-abandoned in-progress title from
        // one abandoned months ago. Defaults to 0 for existing rows, same as a brand-new row
        // before its first progress save — existing in-progress entries are simply not eligible
        // for cleanup until the next time they're actually resumed.
        val MIGRATION_27_28 = object : Migration(27, 28) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE vod_streams ADD COLUMN lastWatchedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE series ADD COLUMN lastWatchedAt INTEGER NOT NULL DEFAULT 0")
            }
        }

        // Lets merged/secondary-provider channels use the same reliable byEpgId-first XMLTV
        // matching the primary provider always had — see MergedChannelEntity.epgChannelId kdoc.
        val MIGRATION_28_29 = object : Migration(28, 29) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE merged_channels ADD COLUMN epgChannelId TEXT")
            }
        }

        // Adds hide-individual-channel support to merged/other-provider channels — same isHidden
        // pattern MIGRATION_22_23/23_24 already gave Series/VOD, filtered out of getAll/
        // getByServerAndCategory/search/favorites the same way. Primary channels already had this
        // (channels.isHidden since early on); this closes the one remaining gap so bulk-select's
        // new Hide button works the same in Providers as it does in Live.
        val MIGRATION_29_30 = object : Migration(29, 30) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE merged_channels ADD COLUMN isHidden INTEGER NOT NULL DEFAULT 0")
            }
        }

        // Speeds up category switching in the combined Live tab for large merged providers —
        // see MergedChannelEntity's indices kdoc. Index name matches Room's auto-generated
        // convention (index_<table>_<col1>_<col2>) so Room's schema validation on next open
        // recognizes it as already satisfying the @Index the entity now declares, instead of
        // trying to create a duplicate.
        val MIGRATION_30_31 = object : Migration(30, 31) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS index_merged_channels_serverIndex_categoryId ON merged_channels(serverIndex, categoryId)")
            }
        }

        // Restores Favorites drag-reorder — dropped when Favorites became a combined primary+
        // merged list, since ChannelEntity.favOrder only ever applied to primary channels. This
        // gives merged channels the same column so both share one flat ordering sequence.
        val MIGRATION_31_32 = object : Migration(31, 32) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE merged_channels ADD COLUMN favOrder INTEGER NOT NULL DEFAULT 0")
            }
        }

        // Lets a favorite be manually pinned to the Favorites "Other" genre chip (soon to be user-
        // renameable), overriding keyword auto-classification entirely — see
        // ChannelEntity.manualGenre / MergedChannelEntity.manualGenre kdocs.
        val MIGRATION_32_33 = object : Migration(32, 33) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE channels ADD COLUMN manualGenre TEXT")
                db.execSQL("ALTER TABLE merged_channels ADD COLUMN manualGenre TEXT")
            }
        }

        // Single source of truth for "every migration this app has ever had" — AppModule's main
        // DB instance and WidgetChannelService's separate widget-process DB instance both need
        // the complete chain, and used to maintain two independently hand-typed copies of this
        // list. The widget's copy silently fell behind (stuck at MIGRATION_17_18 while the app
        // was already on MIGRATION_24_25) since nothing forced the two lists to stay in sync —
        // it happened not to matter yet only because neither of the widget's two queries touched
        // any column added by a migration after 17_18, but the next schema change to
        // ChannelEntity/EpgEntity would have crashed the widget's RemoteViewsFactory outright.
        // Both call sites should always reference this array now instead of listing migrations
        // by hand.
        // Custom channel numbers — user-assignable, overriding the provider's own `num` for
        // sorting/number-jump. Primary channels table only: merged-provider channels are
        // wholesale-refetched on every refresh (see MergedChannelEntity's own kdoc), so any
        // override stored there would just get silently wiped on the next refresh.
        val MIGRATION_33_34 = object : Migration(33, 34) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE channels ADD COLUMN customNum INTEGER")
            }
        }

        // Backs the offline-download feature (Movies/Series > download icon on the detail
        // page) — mirrors Media3's own DownloadIndex for cheap Flow-driven UI queries. See
        // DownloadedContentEntity's kdoc for why streamId doubles as the primary key for both
        // movies and episodes.
        val MIGRATION_34_35 = object : Migration(34, 35) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS downloaded_content (
                        streamId INTEGER NOT NULL PRIMARY KEY,
                        type TEXT NOT NULL,
                        seriesId INTEGER,
                        season INTEGER,
                        episode INTEGER,
                        title TEXT NOT NULL,
                        localFilePath TEXT NOT NULL,
                        downloadId TEXT NOT NULL,
                        status TEXT NOT NULL DEFAULT 'QUEUED',
                        progressPercent INTEGER NOT NULL DEFAULT 0,
                        fileSizeBytes INTEGER NOT NULL DEFAULT 0,
                        downloadedAt INTEGER NOT NULL DEFAULT 0
                    )
                """.trimIndent())
            }
        }

        // Adds FTS4 search indexes for channels/vod_streams/series, replacing the old
        // `LIKE '%query%'` full-table-scan search (a real per-keystroke cost on 55k-112k+ row
        // catalogs). `content=` external-content tables mirror the real table's rowid so Room's
        // generated triggers keep them in sync on every future insert/update through the existing
        // @Upsert DAOs — but that sync is trigger-based and only fires on FUTURE writes, so
        // creation alone leaves the index empty for every row that already exists at migration
        // time. The `INSERT INTO <fts>(<fts>) VALUES('rebuild')` command is FTS4's standard
        // full-reindex-from-content-table command — without it, search would return nothing for
        // any pre-existing catalog until the next full provider refresh re-upserts every row,
        // which would be a real regression, not an improvement.
        val MIGRATION_35_36 = object : Migration(35, 36) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS channels_fts USING FTS4(content=`channels`, name)")
                db.execSQL("INSERT INTO channels_fts(channels_fts) VALUES('rebuild')")

                db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS vod_streams_fts USING FTS4(content=`vod_streams`, name)")
                db.execSQL("INSERT INTO vod_streams_fts(vod_streams_fts) VALUES('rebuild')")

                db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS series_fts USING FTS4(content=`series`, name)")
                db.execSQL("INSERT INTO series_fts(series_fts) VALUES('rebuild')")
            }
        }

        // Backs per-provider bandwidth tracking (Settings > Data Usage) — one row per
        // (serverIndex, yearMonth) so "how much has this provider used this month" is a cheap
        // lookup instead of scanning raw transfer events. See BandwidthUsageEntity kdoc.
        val MIGRATION_36_37 = object : Migration(36, 37) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS bandwidth_usage (
                        serverIndex INTEGER NOT NULL,
                        yearMonth TEXT NOT NULL,
                        bytesTransferred INTEGER NOT NULL DEFAULT 0,
                        PRIMARY KEY(serverIndex, yearMonth)
                    )
                """.trimIndent())
            }
        }

        // Backs the Provider Health Weather Map (Settings) — one row per (serverIndex,
        // hourOfDay 0-23) accumulating playback error/rebuffer counts, so Settings can render a
        // 24-cell strip of "which hours has this provider been flaky" per provider. See
        // ProviderHourlyStatsEntity kdoc.
        val MIGRATION_37_38 = object : Migration(37, 38) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS provider_hourly_stats (
                        serverIndex INTEGER NOT NULL,
                        hourOfDay INTEGER NOT NULL,
                        eventCount INTEGER NOT NULL DEFAULT 0,
                        sampleCount INTEGER NOT NULL DEFAULT 0,
                        PRIMARY KEY(serverIndex, hourOfDay)
                    )
                """.trimIndent())
            }
        }

        // Backs EPG Diff Alerts (Feature B) — one row per detected schedule change (rename/
        // replace or pull) for a favorited channel, surfaced once as an in-app toast/banner the
        // next time the Guide/EPG screen opens, then marked shown. See EpgDiffAlertEntity kdoc.
        val MIGRATION_38_39 = object : Migration(38, 39) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS epg_diff_alerts (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        serverIndex INTEGER NOT NULL,
                        streamId INTEGER NOT NULL,
                        channelName TEXT NOT NULL,
                        oldTitle TEXT NOT NULL,
                        newTitle TEXT,
                        timestamp INTEGER NOT NULL,
                        shown INTEGER NOT NULL DEFAULT 0
                    )
                """.trimIndent())
            }
        }

        // Extra-provider catalogs are searched with LIKE, which reads every row. FTS4 matches
        // the primary catalog. External-content tables stay in sync through triggers, and
        // rebuild fills them from rows that already exist.
        val MIGRATION_39_40 = object : Migration(39, 40) {
            override fun migrate(db: SupportSQLiteDatabase) {
                fun fts(table: String) {
                    db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS ${table}_fts USING fts4(content=`$table`, name)")
                    db.execSQL("INSERT INTO ${table}_fts(${table}_fts) VALUES('rebuild')")
                    db.execSQL("""
                        CREATE TRIGGER IF NOT EXISTS ${table}_fts_ai AFTER INSERT ON `$table` BEGIN
                          INSERT INTO ${table}_fts(docid, name) VALUES (new.rowid, new.name);
                        END
                    """.trimIndent())
                    db.execSQL("""
                        CREATE TRIGGER IF NOT EXISTS ${table}_fts_ad AFTER DELETE ON `$table` BEGIN
                          INSERT INTO ${table}_fts(${table}_fts, docid, name) VALUES('delete', old.rowid, old.name);
                        END
                    """.trimIndent())
                    db.execSQL("""
                        CREATE TRIGGER IF NOT EXISTS ${table}_fts_au AFTER UPDATE ON `$table` BEGIN
                          INSERT INTO ${table}_fts(${table}_fts, docid, name) VALUES('delete', old.rowid, old.name);
                          INSERT INTO ${table}_fts(docid, name) VALUES (new.rowid, new.name);
                        END
                    """.trimIndent())
                }
                fts("merged_channels")
                fts("merged_vod")
                fts("merged_series")
            }
        }

        // Backs M3U-as-a-secondary-source (Settings > Providers > Add Source > M3U Playlist): an
        // M3U-imported provider has no Xtream credentials to reconstruct a playback URL from, so
        // its channels carry their own resolved URL directly — same reasoning as ChannelEntity.
        // streamUrl for the primary-provider path. See MergedChannelEntity.streamUrl kdoc.
        val MIGRATION_40_41 = object : Migration(40, 41) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE merged_channels ADD COLUMN streamUrl TEXT")
            }
        }

        // Fixes the real cause of the SQLiteException("SQL logic error (code 1)") crash in
        // MergedChannelDao_Impl.clearForServer that v6.72-v6.75 chased through concurrency
        // theories (Mutex, NonCancellable) without ever confirming either as the actual cause.
        // The real bug: MIGRATION_39_40 hand-rolled its own FTS4 content-sync triggers
        // (merged_*_fts_ai/_ad/_au, using the `INSERT INTO fts(fts, docid, ...) VALUES('delete',
        // ...)` special command) for merged_channels/merged_vod/merged_series, back before
        // MergedChannelFts/MergedVodFts/MergedSeriesFts existed as real @Fts4(contentEntity=...)
        // Room entities (contrast MIGRATION_35_36, which only ever did CREATE VIRTUAL TABLE +
        // rebuild for channels_fts/vod_streams_fts/series_fts — no hand-rolled triggers — because
        // ChannelFts/VodFts/SeriesFts already existed as real Room entities by then). Once the
        // merged_* Fts entities were added to Entities.kt/the @Database's entities list, Room
        // started ALSO generating and maintaining its OWN, differently-named sync triggers
        // (room_fts_content_sync_merged_*_fts_*) for the same tables — see
        // IptvDatabase_Impl's onPreMigrate (dropFtsSyncTriggers) / onPostMigrate, which unconditionally
        // (re)creates Room's own set after every migration run, with no idea the hand-rolled set
        // even exists. Both sets have been active side by side ever since, for any install that
        // migrated through v39->40 before this fix (i.e. every real long-time user — a fresh
        // install today only ever gets Room's own set, via createAllTables(), which is why this
        // was never universally reported).
        //
        // For DELETE specifically this is a genuine correctness bug, not just redundant work:
        // Room's BEFORE DELETE trigger (`DELETE FROM merged_channels_fts WHERE docid=OLD.rowid`)
        // fires first and already removes the FTS row. The hand-rolled AFTER DELETE trigger then
        // fires and tries to issue FTS4's special 'delete' command for the SAME docid, whose FTS
        // entry is already gone — exactly the "content table row inconsistent with the FTS
        // index... results can be difficult to predict" condition SQLite's own FTS3/4
        // documentation warns about (ext/fts3/README.content). On a small catalog the odds of
        // that mattering on any given refresh are low; at 55k+ channels refreshed repeatedly it's
        // apparently been reliable enough to reproduce.
        //
        // Fix: drop only the redundant hand-rolled triggers (DROP TRIGGER doesn't take a table
        // name — trigger names are unique per-schema). Room's own onPostMigrate step re-creates
        // its own canonical set right after this migration runs, so nothing needs to be added
        // back here. Then rebuild all three FTS indexes from their content tables' current data,
        // since years of duplicate-trigger writes may have left the shadow index itself
        // inconsistent even on refreshes that didn't crash — 'rebuild' is FTS4's own documented
        // remedy for exactly that, and it doesn't depend on any prior per-docid state the way the
        // special 'delete' command does, so it can't fail the same way.
        val MIGRATION_41_42 = object : Migration(41, 42) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TRIGGER IF EXISTS merged_channels_fts_ai")
                db.execSQL("DROP TRIGGER IF EXISTS merged_channels_fts_ad")
                db.execSQL("DROP TRIGGER IF EXISTS merged_channels_fts_au")
                db.execSQL("DROP TRIGGER IF EXISTS merged_vod_fts_ai")
                db.execSQL("DROP TRIGGER IF EXISTS merged_vod_fts_ad")
                db.execSQL("DROP TRIGGER IF EXISTS merged_vod_fts_au")
                db.execSQL("DROP TRIGGER IF EXISTS merged_series_fts_ai")
                db.execSQL("DROP TRIGGER IF EXISTS merged_series_fts_ad")
                db.execSQL("DROP TRIGGER IF EXISTS merged_series_fts_au")
                db.execSQL("INSERT INTO merged_channels_fts(merged_channels_fts) VALUES('rebuild')")
                db.execSQL("INSERT INTO merged_vod_fts(merged_vod_fts) VALUES('rebuild')")
                db.execSQL("INSERT INTO merged_series_fts(merged_series_fts) VALUES('rebuild')")
            }
        }

        val MIGRATION_42_43 = object : Migration(42, 43) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE channels ADD COLUMN tvArchiveDuration INTEGER NOT NULL DEFAULT 0")
            }
        }

        // Guide reads filter by provider and channel, then order by start time — see EpgEntity
        // for why this is the only index. Not unique, so existing rows can't make it fail; it
        // adds an index and does not rewrite or delete any guide rows.
        val MIGRATION_43_44 = object : Migration(43, 44) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_epg_entries_serverIndex_streamId_startTimestamp` ON `epg_entries` (`serverIndex`, `streamId`, `startTimestamp`)")
            }
        }

        val MIGRATION_44_45 = object : Migration(44, 45) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `feed_stats` (`serverIndex` INTEGER NOT NULL, `streamId` INTEGER NOT NULL, `outcomes` TEXT NOT NULL, `tuneMs` INTEGER NOT NULL, `stallsPerHour` REAL NOT NULL, `watchedMinutes` REAL NOT NULL, `lastFailureAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`serverIndex`, `streamId`))")
            }
        }

        val MIGRATION_45_46 = object : Migration(45, 46) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE merged_channels ADD COLUMN tvArchive INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE merged_channels ADD COLUMN tvArchiveDuration INTEGER NOT NULL DEFAULT 0")
            }
        }

        // EPG repair (Settings › EPG Health): guide-source results, each source's channel list, and
        // the user's per-channel corrections. New tables only; the guide rows are untouched.
        val MIGRATION_46_47 = object : Migration(46, 47) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `epg_guide_sources` (`serverIndex` INTEGER NOT NULL, `sourceKey` TEXT NOT NULL, `kind` TEXT NOT NULL, `label` TEXT NOT NULL, `rank` INTEGER NOT NULL, `lastAttemptAt` INTEGER NOT NULL, `lastSuccessAt` INTEGER NOT NULL, `lastResult` TEXT NOT NULL, `channelCount` INTEGER NOT NULL, `programCount` INTEGER NOT NULL, `invalidProgramCount` INTEGER NOT NULL, `zonelessProgramCount` INTEGER NOT NULL, `horizonEnd` INTEGER NOT NULL, PRIMARY KEY(`serverIndex`, `sourceKey`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `epg_guide_channels` (`serverIndex` INTEGER NOT NULL, `sourceKey` TEXT NOT NULL, `xmltvId` TEXT NOT NULL, `displayName` TEXT NOT NULL, `programCount` INTEGER NOT NULL, `lastStop` INTEGER NOT NULL, `sample` TEXT NOT NULL, PRIMARY KEY(`serverIndex`, `sourceKey`, `xmltvId`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `epg_overrides` (`serverIndex` INTEGER NOT NULL, `streamId` INTEGER NOT NULL, `providerKey` TEXT NOT NULL, `mode` TEXT NOT NULL, `sourceKey` TEXT, `xmltvId` TEXT, `channelName` TEXT NOT NULL, `guideName` TEXT, `offsetMinutes` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`serverIndex`, `streamId`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_epg_overrides_serverIndex_sourceKey` ON `epg_overrides` (`serverIndex`, `sourceKey`)")
            }
        }

        // Commercial markers. New table only. Existing recording rows are not rewritten.
        val MIGRATION_47_48 = object : Migration(47, 48) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `commercial_segments` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `recordingId` INTEGER NOT NULL, `startMs` INTEGER NOT NULL, `endMs` INTEGER NOT NULL, `origin` TEXT NOT NULL, `review` TEXT NOT NULL, `evidence` TEXT NOT NULL, `analysisVersion` INTEGER NOT NULL, `fileSize` INTEGER NOT NULL, `fileModifiedMs` INTEGER NOT NULL, `updatedAtMs` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_commercial_segments_recordingId` ON `commercial_segments` (`recordingId`)")
            }
        }

        // Smart Channel groups. New tables only. Channels, favorites, and recordings are not rewritten.
        val MIGRATION_48_49 = object : Migration(48, 49) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `smart_channel_groups` (`groupId` TEXT NOT NULL, `displayName` TEXT NOT NULL, `preferredServerIndex` INTEGER NOT NULL, `preferredStreamId` INTEGER NOT NULL, `hasPreferred` INTEGER NOT NULL, `failoverEnabled` INTEGER NOT NULL, `origin` TEXT NOT NULL, `reviewState` TEXT NOT NULL, `reason` TEXT NOT NULL, `groupFavorite` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`groupId`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `smart_channel_members` (`groupId` TEXT NOT NULL, `serverIndex` INTEGER NOT NULL, `streamId` INTEGER NOT NULL, `epgChannelId` TEXT NOT NULL, `nameFingerprint` TEXT NOT NULL, `displayName` TEXT NOT NULL, `eligible` INTEGER NOT NULL, `userPriority` INTEGER NOT NULL, PRIMARY KEY(`groupId`, `serverIndex`, `streamId`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_smart_channel_members_serverIndex_streamId` ON `smart_channel_members` (`serverIndex`, `streamId`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `smart_channel_rejections` (`leftKey` TEXT NOT NULL, `rightKey` TEXT NOT NULL, `leftName` TEXT NOT NULL, `rightName` TEXT NOT NULL, `reason` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`leftKey`, `rightKey`))")
            }
        }

        // Each profile's own feed scores. What there was goes to the first profile; the table is made
        // again because a primary key can't be changed.
        val MIGRATION_52_53 = object : Migration(52, 53) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `feed_stats_new` (`serverIndex` INTEGER NOT NULL, `streamId` INTEGER NOT NULL, `outcomes` TEXT NOT NULL, `tuneMs` INTEGER NOT NULL, `stallsPerHour` REAL NOT NULL, `watchedMinutes` REAL NOT NULL, `lastFailureAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `profileId` TEXT NOT NULL, PRIMARY KEY(`profileId`, `serverIndex`, `streamId`))")
                db.execSQL("INSERT INTO feed_stats_new (serverIndex, streamId, outcomes, tuneMs, stallsPerHour, watchedMinutes, lastFailureAt, updatedAt, profileId) " +
                    "SELECT serverIndex, streamId, outcomes, tuneMs, stallsPerHour, watchedMinutes, lastFailureAt, updatedAt, '${com.iptvapp.data.profile.Profile.PRIMARY_ID}' FROM feed_stats")
                db.execSQL("DROP TABLE feed_stats")
                db.execSQL("ALTER TABLE feed_stats_new RENAME TO feed_stats")
            }
        }

        // Watch progress that linked devices can agree on (data/watch). Only adds a table: progress
        // stays where it was and is read as "unstamped" until each title is next watched.
        val MIGRATION_51_52 = object : Migration(51, 52) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `watch_state` (`profileId` TEXT NOT NULL, `provider` TEXT NOT NULL, `kind` TEXT NOT NULL, `id` INTEGER NOT NULL, `season` INTEGER NOT NULL, `episode` INTEGER NOT NULL, `positionMs` INTEGER NOT NULL, `durationMs` INTEGER NOT NULL, `watchedAt` INTEGER NOT NULL, `stamp` INTEGER NOT NULL, `device` TEXT NOT NULL, `back` INTEGER NOT NULL, `hiddenStamp` INTEGER NOT NULL, `oldPositionMs` INTEGER NOT NULL, `oldDurationMs` INTEGER NOT NULL, `oldWatchedAt` INTEGER NOT NULL, PRIMARY KEY(`profileId`, `provider`, `kind`, `id`, `season`, `episode`))")
            }
        }

        val MIGRATION_50_51 = object : Migration(50, 51) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `watch_log` (`day` TEXT NOT NULL, `serverIndex` INTEGER NOT NULL, `streamId` INTEGER NOT NULL, `name` TEXT NOT NULL, `minutes` REAL NOT NULL, `stalls` INTEGER NOT NULL, `starts` INTEGER NOT NULL, `failures` INTEGER NOT NULL, PRIMARY KEY(`day`, `serverIndex`, `streamId`))")
            }
        }

        val MIGRATION_49_50 = object : Migration(49, 50) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE epg_entries ADD COLUMN seriesKey TEXT")
                db.execSQL("ALTER TABLE epg_entries ADD COLUMN episodeKey TEXT")
                db.execSQL("ALTER TABLE epg_entries ADD COLUMN seasonNumber INTEGER")
                db.execSQL("ALTER TABLE epg_entries ADD COLUMN episodeNumber INTEGER")
                db.execSQL("ALTER TABLE epg_entries ADD COLUMN isNewEpisode INTEGER")
                db.execSQL("ALTER TABLE recordings ADD COLUMN isProtected INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE TABLE IF NOT EXISTS series_recording_rules (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, title TEXT NOT NULL, seriesKey TEXT, providerKey TEXT NOT NULL, serverIndex INTEGER NOT NULL, streamId INTEGER NOT NULL, channelName TEXT NOT NULL, mode TEXT NOT NULL, startPaddingMinutes INTEGER NOT NULL, endPaddingMinutes INTEGER NOT NULL, keepCount INTEGER NOT NULL, stopLowStorage INTEGER NOT NULL, priority INTEGER NOT NULL, paused INTEGER NOT NULL, cancelled INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS series_recording_episodes (identity TEXT NOT NULL PRIMARY KEY, ruleId INTEGER NOT NULL, epgId TEXT NOT NULL, title TEXT NOT NULL, startMs INTEGER NOT NULL, endMs INTEGER NOT NULL, status TEXT NOT NULL, reason TEXT NOT NULL, recordingId INTEGER, confirmed INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_series_recording_episodes_ruleId ON series_recording_episodes(ruleId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_series_recording_episodes_recordingId ON series_recording_episodes(recordingId)")
            }
        }

        val ALL_MIGRATIONS = arrayOf(
            MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7,
            MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12,
            MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17,
            MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21, MIGRATION_21_22,
            MIGRATION_22_23, MIGRATION_23_24, MIGRATION_24_25, MIGRATION_25_26, MIGRATION_26_27,
            MIGRATION_27_28, MIGRATION_28_29, MIGRATION_29_30, MIGRATION_30_31, MIGRATION_31_32,
            MIGRATION_32_33, MIGRATION_33_34, MIGRATION_34_35, MIGRATION_35_36, MIGRATION_36_37,
            MIGRATION_37_38, MIGRATION_38_39, MIGRATION_39_40, MIGRATION_40_41, MIGRATION_41_42,
            MIGRATION_42_43, MIGRATION_43_44, MIGRATION_44_45, MIGRATION_45_46,
            MIGRATION_46_47,
            MIGRATION_47_48,
            MIGRATION_48_49, MIGRATION_49_50, MIGRATION_50_51,
            MIGRATION_51_52, MIGRATION_52_53
        )
    }
}