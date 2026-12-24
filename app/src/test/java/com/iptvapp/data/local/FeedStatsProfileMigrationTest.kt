package com.iptvapp.data.local

import android.app.Application
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.platform.app.InstrumentationRegistry
import com.iptvapp.data.profile.Profile
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Version 52 is v8.67's. 53 gives each profile its own feed scores: what there was is the first profile's. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class FeedStatsProfileMigrationTest {
    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), IptvDatabase::class.java, emptyList(), FrameworkSQLiteOpenHelperFactory())

    @Test
    fun migrate52To53KeepsEveryRowForTheFirstProfile() {
        val columns = "serverIndex, streamId, outcomes, tuneMs, stallsPerHour, watchedMinutes, lastFailureAt, updatedAt"
        helper.createDatabase(NAME, 52).apply {
            execSQL("INSERT INTO feed_stats ($columns) VALUES (-1, 7, '1101', 1200, 0.5, 33.5, 20, 30)")
            execSQL("INSERT INTO feed_stats ($columns) VALUES (0, 7, '1', 900, 0, 5, 0, 10)")
            close()
        }
        val db = helper.runMigrationsAndValidate(NAME, 53, true, IptvDatabase.MIGRATION_52_53)
        db.query("SELECT profileId, $columns FROM feed_stats ORDER BY serverIndex").use {
            assertEquals(2, it.count)
            it.moveToFirst()
            assertEquals(listOf(Profile.PRIMARY_ID, "-1", "7", "1101", "1200", "0.5", "33.5", "20", "30"), (0..8).map { c -> it.getString(c) })
        }
        // The same source for somebody else is a record of its own.
        db.execSQL("INSERT INTO feed_stats (profileId, $columns) VALUES ('kids', -1, 7, '0', 0, 0, 0, 40, 40)")
        db.query("SELECT COUNT(*) FROM feed_stats WHERE streamId = 7").use { it.moveToFirst(); assertEquals(3, it.getInt(0)) }
    }

    private companion object { const val NAME = "feed-stats-profile-migration-test" }
}
