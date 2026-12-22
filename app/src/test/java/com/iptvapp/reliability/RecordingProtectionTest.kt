package com.iptvapp.reliability

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.data.api.XtreamApiService
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.local.entities.ChannelEntity
import com.iptvapp.data.local.entities.MergedChannelEntity
import com.iptvapp.data.local.entities.RecordingEntity
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.data.smart.SmartChannelStore
import com.iptvapp.util.SmartChannels
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * v8.60: automatic backups (smart, name-match and stall) never take a connection a recording
 * needs. A real catalog database, and a fake panel per provider that reports its own limits.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RecordingProtectionTest {
    private lateinit var context: Context
    private lateinit var db: IptvDatabase
    private lateinit var repository: XtreamRepository
    private lateinit var prefs: PreferencesManager

    /** host → (max_connections, active_cons); a missing host does not answer. */
    private val limits = ConcurrentHashMap<String, Pair<Int, Int>>()
    private val accountChecks = AtomicInteger()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, IptvDatabase::class.java).allowMainThreadQueries().build()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val builder = okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1)
            if (request.url.queryParameter("action") == null) {
                accountChecks.incrementAndGet()
                val l = limits[request.url.host]
                    ?: return@addInterceptor builder.code(503).message("down").body("".toResponseBody(null)).build()
                val json = """{"user_info":{"username":"u","password":"p","status":"Active","auth":1,"exp_date":"1900000000",
                    "is_trial":"0","active_cons":"${l.second}","max_connections":"${l.first}","allowed_output_formats":["ts"]},
                    "server_info":{"url":"x","port":"80"}}"""
                return@addInterceptor builder.code(200).message("OK").body(json.toResponseBody("application/json".toMediaType())).build()
            }
            builder.code(200).message("OK").body("[]".toResponseBody("application/json".toMediaType())).build()
        }.build()
        val api = Retrofit.Builder().baseUrl("http://localhost/").client(client)
            .addConverterFactory(GsonConverterFactory.create()).build()
            .create(XtreamApiService::class.java)
        prefs = PreferencesManager(context)
        runBlocking {
            prefs.saveCredentials("http://provider.test", "u", "p")
            prefs.saveExtraServersWithNick(listOf(extra("http://backup.test", "Backup"), extra("http://third.test", "Third")))
            db.channelDao().upsertChannels(listOf(
                ChannelEntity(streamId = 1, name = "ESPN", streamIcon = null, categoryId = "1", epgChannelId = "espn.us", tvArchive = 0, num = 1),
            ))
            db.mergedChannelDao().upsertAll(listOf(
                merged(0, 50, "Backup"),
                merged(1, 70, "Third"),
            ))
        }
        repository = XtreamRepository(api, db, prefs, client)
    }

    @After fun tearDown() = db.close()

    private fun extra(url: String, nick: String) = listOf(url, "u2", "p2", nick, "", "true", "xtream", "")

    private fun merged(server: Int, id: Int, nick: String) =
        MergedChannelEntity(server, id, "ESPN", null, id, nick, epgChannelId = "espn.us", categoryId = "1", categoryName = "Sports")

    private suspend fun recordingOn(server: Int): Long = db.recordingDao().insert(
        RecordingEntity(streamId = 50, channelName = "ESPN", scheduledStartMs = 0L, durationMs = 3_600_000L,
            outputPath = "x.ts", status = "RECORDING", serverIndex = server)
    )

    @Test fun aOneStreamAccountThatIsRecordingIsBlocked() = runBlocking {
        limits["backup.test"] = 1 to 1
        recordingOn(0)
        assertFalse(repository.backupTargetAllowed(0, -1))
    }

    @Test fun aRecordingAccountWithASpareStreamIsAllowed() = runBlocking {
        limits["backup.test"] = 2 to 1
        recordingOn(0)
        assertTrue(repository.backupTargetAllowed(0, -1))
    }

    @Test fun unknownLimitsOnARecordingAccountKeepTheRecordingSafe() = runBlocking {
        // backup.test does not answer.
        recordingOn(0)
        assertFalse(repository.backupTargetAllowed(0, -1))
    }

    @Test fun unknownLimitsWithoutARecordingBehaveAsBefore() = runBlocking {
        assertTrue(repository.backupTargetAllowed(0, -1))
    }

    @Test fun anAccountAnotherDeviceFillsIsSkipped() = runBlocking {
        limits["backup.test"] = 1 to 1
        assertFalse(repository.backupTargetAllowed(0, -1))
    }

    @Test fun aRecordingThatStartsDuringTheSwitchIsCaughtByTheRecheck() = runBlocking {
        // Chosen while the account was free (and that answer cached)...
        limits["backup.test"] = 1 to 0
        assertTrue(repository.backupTargetAllowed(0, -1))
        // ...then a recording starts on it before the switch lands.
        recordingOn(0)
        limits["backup.test"] = 1 to 1
        val before = accountChecks.get()
        assertFalse("a recording account is asked fresh, never from the cache", repository.backupTargetAllowed(0, -1))
        assertTrue(accountChecks.get() > before)
    }

    @Test fun theStallBackupSkipsTheRecordingAccountAndTakesTheNext() = runBlocking {
        limits["backup.test"] = 1 to 1
        recordingOn(0)
        val backup = repository.findBackupFeed("ESPN", -1, 1, emptySet())
        assertNotNull(backup)
        assertEquals(1, backup!!.serverIndex)
        assertEquals(70, backup.streamId)
    }

    @Test fun theStallBackupStaysWhenEveryOtherAccountIsBlocked() = runBlocking {
        limits["backup.test"] = 1 to 1
        limits["third.test"] = 1 to 1
        recordingOn(0)
        recordingOn(1)
        assertNull(repository.findBackupFeed("ESPN", -1, 1, emptySet()))
    }

    @Test fun nameMatchFailoverProtectsRecordingsOnlyWhenAutomatic() = runBlocking {
        limits["backup.test"] = 1 to 1
        recordingOn(0)
        assertEquals(0, repository.findFailoverChannel("ESPN", -1)?.first)
        assertEquals(1, repository.findFailoverChannel("ESPN", -1, protectRecordings = true)?.first)
        limits["third.test"] = 1 to 1
        recordingOn(1)
        assertNull(repository.findFailoverChannel("ESPN", -1, protectRecordings = true))
    }

    @Test fun smartBackupSkipsABusyAccountWithoutSpendingAnAttempt() = runBlocking {
        val store = SmartChannelStore(db, repository)
        store.rebuild(repository.smartChannelSources(), System.currentTimeMillis())
        assertNotNull("one verified group of three copies", store.playbackGroupId(-1, 1))
        limits["backup.test"] = 1 to 1
        recordingOn(0)
        val session = SmartChannels.Session().also { it.userTuned(SmartChannels.Key(-1, 1)) }
        val choice = store.choose(session, qualified = true, smartOn = true, preferSelected = false, nowMs = 1_000L)
        assertTrue(choice is SmartChannels.BackupChoice.Switch)
        assertEquals(1, (choice as SmartChannels.BackupChoice.Switch).serverIndex)
        assertEquals("choosing spends nothing", 0, session.attempts())

        // Every other account blocked: stay (no switch), still nothing spent.
        limits["third.test"] = 1 to 1
        recordingOn(1)
        val none = store.choose(session, qualified = true, smartOn = true, preferSelected = false, nowMs = 2_000L)
        assertTrue(none is SmartChannels.BackupChoice.Exhausted)
        assertEquals(0, session.attempts())
    }
}
