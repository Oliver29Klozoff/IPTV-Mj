package com.iptvapp.reliability

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.data.api.XtreamApiService
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.local.dataStore
import com.iptvapp.data.local.entities.ChannelEntity
import com.iptvapp.data.local.entities.FeedStatsEntity
import com.iptvapp.data.local.entities.MergedChannelEntity
import com.iptvapp.data.profile.Profile
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.util.FeedScore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

/** v8.68: each profile's own record of each source, on a real database: kept short, never an address, and it changes its mind. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SourceRecordTest {
    private lateinit var context: Context
    private lateinit var db: IptvDatabase
    private lateinit var repository: XtreamRepository
    private lateinit var prefs: PreferencesManager
    private val hour = 3_600_000L

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, IptvDatabase::class.java).allowMainThreadQueries().build()
        val client = OkHttpClient()
        val api = Retrofit.Builder().baseUrl("http://localhost/").client(client).addConverterFactory(GsonConverterFactory.create()).build().create(XtreamApiService::class.java)
        prefs = PreferencesManager(context)
        runBlocking {
            context.dataStore.edit { it.clear() }
            prefs.saveCredentials("http://provider.test", "someone", "secret")
            prefs.saveExtraServersWithNick(listOf(listOf("http://backup.test", "u2", "p2", "Backup", "", "true", "xtream", "")))
            db.channelDao().upsertChannels(listOf(channel(1, "US| ESPN HD"), channel(2, "US| ESPN FHD"), channel(3, "US| Food")))
            db.mergedChannelDao().upsertAll(listOf(MergedChannelEntity(0, 50, "ESPN", null, 50, "Backup", epgChannelId = "espn.us", categoryId = "1", categoryName = "Sports")))
        }
        repository = XtreamRepository(api, db, prefs, client)
    }

    @After fun tearDown() { runBlocking { context.dataStore.edit { it.clear() } }; db.close() }

    private fun channel(id: Int, name: String) = ChannelEntity(streamId = id, name = name, streamIcon = null, categoryId = "1", epgChannelId = "x$id", tvArchive = 0, num = id)
    private suspend fun watching(profile: String) { context.dataStore.edit { it[stringPreferencesKey("profiles_active_id")] = profile }; assertEquals(profile, prefs.activeProfileId.first()) }
    private suspend fun row(id: Int, profile: String = Profile.PRIMARY_ID, server: Int = -1) = db.feedStatsDao().get(profile, server, id)

    @Test fun `what one profile sees isn't held against a source for another`() = runBlocking {
        repeat(4) { repository.recordFeedStart(-1, 1, false, 0) }
        repeat(4) { repository.recordFeedStart(-1, 2, true, 1_500) }
        assertEquals("the copy that works", 2, repository.findMoreReliableCopy(1)?.streamId)
        watching("kids")
        assertNull("nothing is known here yet", repository.findMoreReliableCopy(1))
        repository.recordFeedStart(-1, 1, true, 900)
        // The viewing began before the profile changed: it belongs to who was watching.
        repository.recordFeedStart(-1, 1, false, 0, profile = Profile.PRIMARY_ID)
        assertEquals("1", row(1, "kids")!!.outcomes); assertEquals("00000", row(1)!!.outcomes)
        assertEquals("a removed profile takes its records with it", 1, db.feedStatsDao().getAllForServer("kids", -1).size)
        repository.forgetFeedScores("kids")
        assertEquals(0, db.feedStatsDao().getAllForServer("kids", -1).size)
        assertTrue(db.feedStatsDao().getAllForServer(Profile.PRIMARY_ID, -1).isNotEmpty())
    }

    /** It used to be swapped for good: never played again, it could never do better. */
    @Test fun `a channel swapped for a better copy is given another chance`() = runBlocking {
        val now = System.currentTimeMillis()
        repeat(4) { repository.recordFeedStart(-1, 2, true, 1_500) }
        db.feedStatsDao().upsert(FeedStatsEntity(-1, 1, "0000", lastFailureAt = now - 5 * hour, updatedAt = now - 5 * hour))
        assertEquals(2, repository.findMoreReliableCopy(1)?.streamId)
        db.feedStatsDao().upsert(FeedStatsEntity(-1, 1, "0000", lastFailureAt = now - 7 * hour, updatedAt = now - 7 * hour))
        assertNull(repository.findMoreReliableCopy(1))
        repository.recordFeedStart(-1, 1, false, 0)
        assertEquals("still failing: swapped again", 2, repository.findMoreReliableCopy(1)?.streamId)
        repository.recordFeedStart(-1, 1, true, 1_500)
        assertNull("it works again", repository.findMoreReliableCopy(1))
    }

    /** v8.83: the old favorites check wrote failures of good channels into channel_reliability. */
    @Test fun `dots and sorting go by real plays, never by the old favorites check`() = runBlocking {
        db.openHelper.writableDatabase.execSQL("INSERT INTO channel_reliability (streamId, outcomes, lastUpdated) VALUES (1, '0000000000', ${System.currentTimeMillis()})")
        assertNull(repository.getReliabilityLabel(1))
        assertEquals(emptyMap<Int, Int>(), repository.getAllReliabilityPercents())
        repeat(3) { repository.recordFeedStart(-1, 2, true, 1_500) }
        assertNull("nothing real is known against it", repository.findMoreReliableCopy(1))
        repeat(2) { repository.recordFeedStart(0, 50, false, 0) }
        repository.recordFeedStart(-1, 3, false, 0)
        assertEquals(mapOf((-1 to 2) to true, (0 to 50) to false), repository.observeFeedLights().first())
        assertEquals("3/3 succeeded recently", repository.getReliabilityLabel(2))
        assertEquals(mapOf(2 to 100, 3 to 0), repository.getAllReliabilityPercents())
        watching("kids")
        assertEquals("another profile has its own", emptyMap<Pair<Int, Int>, Boolean>(), repository.observeFeedLights().first())
    }

    @Test fun `a dead source is left for another provider, a stalling one for the best`() = runBlocking {
        repeat(5) { repository.recordFeedStart(-1, 2, true, 1_500) }
        repository.recordFeedStart(0, 50, true, 4_000)
        assertEquals("the best copy", 2, repository.findBackupFeed("US| ESPN HD", -1, 1, emptySet())?.streamId)
        assertEquals("a whole provider in trouble is left out", 50, repository.findBackupFeed("US| ESPN HD", -1, 1, emptySet(), notOn = -1)?.streamId)
        assertEquals("its provider may be down with it", 50, repository.findBackupFeed("US| ESPN HD", -1, 1, emptySet(), failed = true)?.streamId)
        assertNull("both were just left", repository.findBackupFeed("US| ESPN HD", -1, 1, setOf(-1 to 2, 0 to 50), failed = true, anyRecord = true))
        repeat(10) { repository.recordFeedStart(0, 50, false, 0) }
        assertEquals("a bad record is no reason to go there", 2, repository.findBackupFeed("US| ESPN HD", -1, 1, emptySet(), failed = true)?.streamId)
        assertEquals("unless there is nothing else", 50, repository.findBackupFeed("US| ESPN HD", -1, 1, setOf(-1 to 2), failed = true, anyRecord = true)?.streamId)
    }

    @Test fun `records are few, expire, and hold only numbers`() = runBlocking {
        val now = System.currentTimeMillis()
        db.feedStatsDao().upsert(FeedStatsEntity(-1, 9, "1", updatedAt = now - 40 * 24 * hour))
        db.feedStatsDao().upsert(FeedStatsEntity(-1, 9, "1", updatedAt = now - 40 * 24 * hour, profileId = "gone"))
        for (i in 0 until FeedScore.KEEP_ROWS + 20) db.feedStatsDao().upsert(FeedStatsEntity(0, 1_000 + i, "1", updatedAt = now - i * 1_000L))
        repository.recordFeedStart(-1, 1, true, 1_500)
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM feed_stats").use { it.moveToFirst(); assertEquals(FeedScore.KEEP_ROWS, it.getInt(0)) }
        assertNull(row(9)); assertNull(row(9, "gone"))
        // Another profile's are tidied up the same day.
        for (i in 0 until FeedScore.KEEP_ROWS + 5) db.feedStatsDao().upsert(FeedStatsEntity(0, 1_000 + i, "1", updatedAt = now - i * 1_000L, profileId = "kids"))
        repository.recordFeedStart(-1, 1, true, 1_500, profile = "kids")
        assertEquals(FeedScore.KEEP_ROWS, db.feedStatsDao().getAllForServer("kids", 0).size + 1)
        assertTrue("the newest stay", row(1) != null && row(1_000, server = 0) != null)
        db.openHelper.readableDatabase.query("SELECT * FROM feed_stats").use { c ->
            while (c.moveToNext()) for (i in 0 until c.columnCount) c.getString(i).let { v ->
                assertFalse(v, listOf("http", "provider.test", "someone", "secret").any { it in v })
            }
        }
    }
}
