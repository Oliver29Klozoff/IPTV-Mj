package com.iptvapp.watch

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.data.api.XtreamApiService
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.local.entities.VodEntity
import com.iptvapp.data.moviechannels.MovieChannels
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.data.smart.SmartChannelStore
import com.iptvapp.sync.LocalSyncManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

/**
 * The reported problem through the app's own Wi-Fi sync, with calls that exist before and after
 * v8.61: it fails on v8.60 (the phone keeps 90 minutes and hands them back to the Shield).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RestartSurvivesSyncTest {
    private class Device(context: Context, val prefs: PreferencesManager) {
        val db = Room.inMemoryDatabaseBuilder(context, IptvDatabase::class.java).allowMainThreadQueries().build()
        private val client = OkHttpClient()
        private val api = Retrofit.Builder().baseUrl("http://localhost/").client(client)
            .addConverterFactory(GsonConverterFactory.create()).build().create(XtreamApiService::class.java)
        val repo = XtreamRepository(api, db, prefs, client)
        val sync = LocalSyncManager(db, prefs, repo, SmartChannelStore(db, repo), MovieChannels(context, repo))
        suspend fun minutes() = repo.getVodProgress(MOVIE).first / 60_000L
        suspend fun continueWatching() = repo.getInProgressVod().first().map { it.streamId }
    }

    private lateinit var shield: Device
    private lateinit var phone: Device
    private lateinit var tablet: Device
    private val token = "a".repeat(64)

    @Before fun setUp() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val prefs = PreferencesManager(context)
        // Settings outlive each test in this process: an earlier one may have left another profile in.
        prefs.switchProfilePrefs(com.iptvapp.data.profile.Profile.PRIMARY_ID, kids = false, removeNames = emptySet()) {}
        prefs.saveCredentials("http://provider.test", "user1", "secret")
        prefs.saveExtraServersWithNick(emptyList())
        shield = Device(context, prefs); phone = Device(context, prefs); tablet = Device(context, prefs)
        for (d in listOf(shield, phone, tablet)) d.db.vodDao().upsertVod(listOf(
            VodEntity(streamId = MOVIE, name = "Heat (1995)", streamIcon = null, categoryId = "1", rating = null, containerExtension = "mp4", added = null)))
    }

    @After fun close() { shield.db.close(); phone.db.close(); tablet.db.close() }

    private suspend fun send(from: Device, to: Device) = assertTrue(to.sync.applySyncPayload(from.sync.buildSyncPayload(token), token).success)

    @Test fun aRestartAtEightMinutesSurvivesRepeatedSyncAndAnOldDevice() = runBlocking {
        phone.repo.saveVodProgress(MOVIE, 90 * MIN, LENGTH)
        send(phone, shield)
        send(phone, tablet) // then the tablet goes in a drawer
        assertEquals(90L, shield.minutes())

        // Restarted on the Shield, eight minutes watched.
        shield.repo.saveVodProgress(MOVIE, 8 * MIN, LENGTH)
        repeat(3) { send(shield, phone); send(phone, shield) }
        assertEquals("the phone offers eight minutes", 8L, phone.minutes())
        assertEquals("and doesn't hand 90 back", 8L, shield.minutes())

        // The old tablet comes back with what it remembers.
        send(tablet, phone); send(tablet, shield)
        assertEquals(8L, phone.minutes())
        assertEquals(8L, shield.minutes())
        send(phone, tablet)
        assertEquals("the tablet catches up", 8L, tablet.minutes())
    }

    @Test fun aRemovedTitleStaysRemovedAndWatchingBringsItBack() = runBlocking {
        phone.repo.saveVodProgress(MOVIE, 30 * MIN, LENGTH)
        send(phone, shield)
        shield.repo.saveVodProgress(MOVIE, 40 * MIN, LENGTH)
        phone.repo.dismissVodFromContinueWatching(MOVIE)
        send(phone, shield)
        assertEquals("removed on the phone, gone on the Shield", emptyList<Int>(), shield.continueWatching())
        send(shield, phone)
        assertEquals(emptyList<Int>(), phone.continueWatching())
        assertTrue("its place is kept", phone.minutes() > 0)
        shield.repo.saveVodProgress(MOVIE, 42 * MIN, LENGTH)
        send(shield, phone)
        assertEquals("played again: back in the row", listOf(MOVIE), phone.continueWatching())
    }

    private companion object {
        const val MOVIE = 100
        const val MIN = 60_000L
        const val LENGTH = 170 * MIN
    }
}
