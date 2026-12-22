package com.iptvapp.data.local

import android.app.Application
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 51 is v8.60's schema. 52 only adds watch_state: every place, removal and finished episode stays. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class WatchStateMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), IptvDatabase::class.java, emptyList(), FrameworkSQLiteOpenHelperFactory())

    @Test fun migrate51To52KeepsAllProgressAndStartsWithNoRecords() {
        helper.createDatabase(NAME, 51).apply {
            execSQL("INSERT INTO vod_streams (streamId, name, containerExtension, isFavorite, watchedMs, durationMs, cachedAt, dismissedFromContinueWatching, lastWatchedAt) VALUES (5, 'Heat', 'mp4', 1, 5400000, 7200000, 1, 1, 77)")
            execSQL("INSERT INTO episode_watched (seriesId, season, episode, watchedAt, watchedMs, durationMs) VALUES (1, 2, 3, 9, 60000, 1200000)")
            close()
        }
        val db = helper.runMigrationsAndValidate(NAME, 52, true, IptvDatabase.MIGRATION_51_52)
        db.query("SELECT watchedMs, durationMs, dismissedFromContinueWatching, lastWatchedAt, isFavorite FROM vod_streams WHERE streamId = 5").use {
            it.moveToFirst()
            assertEquals(listOf(5400000L, 7200000L, 1L, 77L, 1L), (0..4).map(it::getLong))
        }
        db.query("SELECT watchedAt, watchedMs FROM episode_watched WHERE seriesId = 1 AND season = 2 AND episode = 3").use {
            it.moveToFirst()
            assertEquals(listOf(9L, 60000L), (0..1).map(it::getLong))
        }
        db.query("SELECT COUNT(*) FROM watch_state").use { it.moveToFirst(); assertEquals(0, it.getInt(0)) }
    }

    private companion object { const val NAME = "watch-state-migration-test" }
}
