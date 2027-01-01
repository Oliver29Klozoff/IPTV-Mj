package com.iptvapp.data.roost

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.data.api.XtreamApiService
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.data.repository.keptCatalogMessage
import com.iptvapp.data.roost.RoostConnector.Answer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

/** v8.76: what a refresh keeps, at home and away, and what connecting saves. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RoostListsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val home = FakeRoost()
    private val away = FakeRoost(front = null, full = false).apply { live = "[" + FakeRoost.channel(1, "City News") + "]" }
    private val db = Room.inMemoryDatabaseBuilder(context, IptvDatabase::class.java).allowMainThreadQueries().build()
    private val prefs = PreferencesManager(context)
    private val client = OkHttpClient.Builder().addInterceptor(ServerRoutes.interceptor).build()
    private val repository = XtreamRepository(
        Retrofit.Builder().baseUrl("http://localhost/").client(client).addConverterFactory(GsonConverterFactory.create()).build().create(XtreamApiService::class.java), db, prefs, client)
    private val connector = RoostConnector(context, prefs, repository, client)

    @After fun close() {
        ServerRoutes.all().forEach { ServerRoutes.save(context, it.home, null, false) }
        ServerRoutes.resetForTest()
        home.stop(); away.stop(); db.close()
    }

    private fun leave() { home.front = "Printer setup"; ServerRoutes.networkChanged() }
    private suspend fun extraFavorites() = db.mergedChannelDao().getAllFavorites().first().map { it.serverIndex to it.streamId }

    @Test fun hiddenChannelsOfAnExtraProviderStayHidden() = runBlocking {
        prefs.saveCredentials("", "", "")
        prefs.saveExtraServersWithNick(listOf(listOf(home.address, "u", "p", "Roost", "")))
        assertTrue(repository.refreshMergedChannels(0).isEmpty())
        db.mergedChannelDao().bulkSetHidden(0, listOf(2))
        assertTrue(repository.refreshMergedChannels(0).isEmpty())
        assertEquals(listOf(2), db.mergedChannelDao().getHidden().first().map { it.streamId })
        // Also when only US groups are kept.
        prefs.setUsaOnlyChannels(true)
        home.live = home.live.replace("\"category_id\":\"1\"", "\"category_id\":\"9\"")
        repository.refreshMergedChannels(0)
        prefs.setUsaOnlyChannels(false)
        assertEquals(listOf(2), db.mergedChannelDao().getHidden().first().map { it.streamId })
    }

    @Test fun aRefreshAwayFromHomeKeepsWhatTheAwayAddressLeavesOut() = runBlocking {
        prefs.saveCredentials(home.address, "u", "p")
        prefs.saveExtraServersWithNick(listOf(listOf(home.address, "v", "p", "Roost", "")))
        ServerRoutes.save(context, home.address, away.address, full = false)
        repository.fetchLiveCategories(); repository.fetchLiveStreams(); repository.refreshMergedChannels()
        db.channelDao().setFavorite(2, true); db.mergedChannelDao().setFavorite(0, 2, true)
        assertTrue(away.asked.isEmpty())

        leave()
        val kept = repository.fetchLiveStreams()
        assertTrue(kept.keptCatalogMessage()!!.startsWith("You're away from home, so your channels"))
        assertFalse("nothing tries by itself", repository.isChannelCacheStale(maxAgeMs = -1))
        assertTrue("not a failure", repository.refreshMergedChannels().isEmpty())
        assertTrue("told when asked for", repository.refreshMergedChannels(0)[0]!!.startsWith("You're away"))
        assertEquals(listOf(2), db.channelDao().getFavoriteChannels().first().map { it.streamId })
        assertEquals(listOf(0 to 2), extraFavorites())

        home.front = FakeRoost.FRONT; ServerRoutes.networkChanged()
        assertTrue(repository.isChannelCacheStale(maxAgeMs = -1))
        assertTrue(repository.refreshMergedChannels(0).isEmpty())
        assertEquals(listOf(0 to 2), extraFavorites())
    }

    @Test fun theFirstDownloadWorksAwayFromHome() = runBlocking {
        prefs.saveCredentials(home.address, "u", "p")
        ServerRoutes.save(context, home.address, away.address, full = false)
        leave()
        repository.fetchLiveStreams()
        assertEquals(1, db.channelDao().getCount())
    }

    @Test fun connectingAddsThenUpdatesOneProvider() = runBlocking {
        prefs.saveCredentials("http://old.test", "x", "y")
        prefs.saveExtraServersWithNick(emptyList())
        val both = connector.test(home.address, away.address, "u", "p")
        assertTrue(both.allWell)
        assertTrue(both.home.full); assertFalse(both.away!!.full)
        // Its newer service says "roost" as well, but still leaves some out.
        away.full = true; away.offers = FakeRoost.OUTSIDE; home.offers = FakeRoost.LIBRARY
        connector.test(home.address, away.address, "u", "p").let { assertTrue(it.home.full); assertFalse(it.away!!.full) }
        away.offers = FakeRoost.LIBRARY
        assertTrue("a VPN home", connector.test(home.address, away.address, "u", "p").away!!.full)
        away.full = false
        assertEquals(RoostConnector.Saved(0, isNew = true, reloadMain = false), connector.save(both, "u", "p"))
        assertEquals(away.address, ServerRoutes.routeFor(home.address)?.away)
        assertEquals("the screen starts with it", away.address, connector.existing()?.away)

        repository.refreshMergedChannels(0)
        db.mergedChannelDao().setFavorite(0, 1, true)
        // The computer got another address.
        val moved = FakeRoost()
        try {
            assertEquals(RoostConnector.Saved(0, isNew = false, reloadMain = false), connector.save(connector.test(moved.address, away.address, "u", "p"), "u", "p"))
            assertEquals(moved.address, prefs.getExtraServersWithNick().single()[0])
            assertEquals(listOf(moved.address), ServerRoutes.all().map { it.home })
            assertEquals(listOf(0 to 1), extraFavorites())
            // Another person's login is a provider of its own.
            assertTrue(connector.save(connector.test(moved.address, "", "someone", "p"), "someone", "p").isNew)
        } finally { moved.stop() }
        assertEquals("http://old.test", prefs.credentials.first().serverUrl)
    }

    @Test fun whatIsWrongIsTold() = runBlocking {
        home.front = "Printer setup"
        assertEquals(Answer.NOT_ROOST, connector.test(home.address, "", "u", "p").home.answer)
        assertTrue("the login wasn't sent there", home.asked.none { "username" in it })
        home.front = FakeRoost.FRONT; home.auth = 0
        val t = connector.test(home.address, "http://127.0.0.1:9", "u", "p")
        assertEquals(Answer.WRONG_LOGIN to Answer.NO_ANSWER, t.home.answer to t.away!!.answer)
        assertTrue(t.refused); assertFalse(t.works)
    }
}
