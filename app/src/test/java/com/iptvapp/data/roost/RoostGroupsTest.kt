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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

/** v8.78: movies and series from Roost load one group at a time; every other provider's as before. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RoostGroupsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val home = FakeRoost().apply {
        movieGroups = """[{"category_id":"10","category_name":"Action","parent_id":0,"roost_source":1},{"category_id":"11","category_name":"Comedy","parent_id":0,"roost_source":2}]"""
        seriesGroups = """[{"category_id":"20","category_name":"Drama","parent_id":0,"roost_source":1}]"""
        movies = mapOf("10" to listOf(FakeRoost.movie(1, "Alpha", "10"), FakeRoost.movie(2, "Beta", "10")), "11" to listOf(FakeRoost.movie(3, "Gamma", "11")))
        shows = mapOf("20" to listOf(FakeRoost.show(7, "Harbor", "20")))
    }
    private val db = Room.inMemoryDatabaseBuilder(context, IptvDatabase::class.java).allowMainThreadQueries().build()
    private val prefs = PreferencesManager(context)
    private val client = OkHttpClient.Builder().addInterceptor(ServerRoutes.interceptor).build()
    private val repository = XtreamRepository(
        Retrofit.Builder().baseUrl("http://localhost/").client(client).addConverterFactory(GsonConverterFactory.create()).build().create(XtreamApiService::class.java), db, prefs, client)

    @After fun close() {
        prefs.roostByGroup = true
        ServerRoutes.all().forEach { ServerRoutes.save(context, it.home, null, false) }
        ServerRoutes.resetForTest()
        home.stop(); db.close()
    }

    private fun titlesAsked() = home.asked.filter { "get_vod_streams" in it || "action=get_series&" in it || it.endsWith("action=get_series") }
    private suspend fun main() { prefs.saveCredentials(home.address, "u", "p"); prefs.saveExtraServersWithNick(emptyList()) }
    private suspend fun extra() { prefs.saveCredentials("", "", ""); prefs.saveExtraServersWithNick(listOf(listOf(home.address, "u", "p", "Roost", ""))) }
    private suspend fun stored() = db.vodDao().getAllVod().first().map { it.name }.sorted()

    @Test fun onlyTheOpenedGroupIsDownloaded() = runBlocking {
        main()
        repository.fetchVodCategories(); repository.fetchSeriesCategories()
        assertTrue(repository.loadsByGroup().first())
        assertTrue("nothing downloads the whole list by itself", repository.catalogWasTooBig("movie"))
        val refresh = repository.fetchVodStreams()
        assertTrue(refresh.keptCatalogMessage()!!.contains("open a group"))
        assertTrue(titlesAsked().isEmpty())

        assertNull(repository.openGroup(-1, "vod", "10"))
        assertEquals(listOf("Alpha", "Beta"), stored())
        assertTrue(titlesAsked().single().contains("category_id=10"))
        repository.openGroup(-1, "vod", "10")
        assertEquals("opened again soon after", 1, titlesAsked().size)
        repository.openGroup(-1, "vod", "11"); repository.openGroup(-1, "series", "20")
        assertEquals(listOf("Alpha", "Beta", "Gamma"), stored())
        assertEquals(listOf("Harbor"), db.seriesDao().getAllSeries().first().map { it.name })
        assertEquals("found by search once loaded", listOf("Gamma"), repository.searchVod("gam").first().map { it.name })
    }

    @Test fun whatIsTheViewersStaysWhenAGroupLoadsAgain() = runBlocking {
        main()
        repository.fetchVodCategories()
        repository.openGroup(-1, "vod", "10"); repository.openGroup(-1, "vod", "11")
        db.vodDao().setFavorite(1, true); db.vodDao().updateWatchProgress(1, 5000, 90000)
        db.vodDao().setFavorite(3, true)
        // Alpha is renamed, Beta is gone, Delta is new.
        home.movies = home.movies + ("10" to listOf(FakeRoost.movie(1, "Alpha 2", "10"), FakeRoost.movie(4, "Delta", "10")))
        repository.fetchVodStreams()
        repository.openGroup(-1, "vod", "10")
        assertEquals(listOf("Alpha 2", "Delta", "Gamma"), stored())
        assertEquals(5000L, db.vodDao().getWatchedMs(1))
        assertEquals(setOf(1, 3), db.vodDao().getFavoriteVod().first().map { it.streamId }.toSet())
        // The favorite is left out too: it keeps its place.
        home.movies = home.movies + ("10" to listOf(FakeRoost.movie(4, "Delta", "10")))
        repository.fetchVodStreams(); repository.openGroup(-1, "vod", "10")
        assertEquals(listOf("Alpha 2", "Delta", "Gamma"), stored())
    }

    @Test fun aGroupThatDoesNotAnswerKeepsWhatIsStored() = runBlocking {
        main()
        repository.fetchVodCategories()
        home.fail = true
        assertNotNull("told: nothing to show", repository.openGroup(-1, "vod", "10"))
        home.fail = false
        assertNull(repository.openGroup(-1, "vod", "10"))
        repository.fetchVodStreams()
        home.fail = true
        assertNull(repository.openGroup(-1, "vod", "10"))
        home.fail = false; home.movies = emptyMap()
        repository.openGroup(-1, "vod", "10")
        assertEquals(listOf("Alpha", "Beta"), stored())
    }

    @Test fun anExtraRoostListsItsGroupsBeforeTheyAreOpened() = runBlocking {
        extra()
        assertTrue(repository.refreshMergedVod(0).isEmpty()); assertTrue(repository.refreshMergedSeries(0).isEmpty())
        assertTrue(titlesAsked().isEmpty())
        assertEquals(listOf(0 to 0), repository.getMergedVodServerSummaries().first().map { it.serverIndex to it.vodCount })
        assertEquals(listOf("Action" to 0, "Comedy" to 0), repository.getMergedVodCategorySummaries(0).first().map { it.categoryName to it.vodCount })
        assertEquals(listOf("Drama"), repository.getMergedSeriesCategorySummaries(0).first().map { it.categoryName })

        repository.openGroup(0, "vod", "10"); repository.openGroup(0, "series", "20")
        assertEquals(listOf("Action" to 2, "Comedy" to 0), repository.getMergedVodCategorySummaries(0).first().map { it.categoryName to it.vodCount })
        assertEquals(listOf("Harbor"), repository.getMergedSeriesByCategory(0, "20").first().map { it.name })
        // A favorite and its place stay when the group loads again without it; the list refresh drops nothing.
        db.mergedVodDao().setFavorite(0, 1, true)
        home.movies = mapOf("10" to listOf(FakeRoost.movie(4, "Delta", "10")))
        repository.refreshMergedVod(0); repository.openGroup(0, "vod", "10")
        assertEquals(listOf("Alpha", "Delta"), repository.getMergedVodByCategory(0, "10").first().map { it.name })
        assertTrue(repository.getMergedVodByCategory(0, "10").first().first().isFavorite)
        assertFalse("known groups aren't downloaded again within the day", repository.refreshExtraCatalogs(force = false).stored)
    }

    @Test fun groupsTheServerNoLongerHasAreNotListed() = runBlocking {
        extra()
        repository.refreshMergedVod(0)
        assertEquals(2, repository.getMergedVodCategorySummaries(0).first().size)
        home.movieGroups = "[]"
        repository.refreshMergedVod(0)
        assertTrue(repository.getMergedVodCategorySummaries(0).first().isEmpty())
        assertTrue(repository.getMergedVodServerSummaries().first().isEmpty())
    }

    @Test fun aChangedPasswordLoadsAnOpenedGroupAgain() = runBlocking {
        main()
        repository.fetchVodCategories()
        repository.openGroup(-1, "vod", "10")
        prefs.saveCredentials(home.address, "u", "changed")
        repository.openGroup(-1, "vod", "10")
        assertEquals(2, titlesAsked().size)
    }

    @Test fun offOrAnotherProviderDownloadsTheWholeList() = runBlocking {
        main()
        repository.fetchVodCategories()
        prefs.roostByGroup = false
        assertFalse(repository.loadsByGroup().first())
        repository.fetchVodStreams()
        assertEquals(listOf("Alpha", "Beta", "Gamma"), stored())
        assertFalse(titlesAsked().any { "category_id" in it })
        // One that doesn't say whose its groups are is an ordinary provider.
        prefs.roostByGroup = true
        val plain = FakeRoost().apply { movies = home.movies }
        try {
            prefs.saveCredentials(plain.address, "u", "p")
            repository.fetchVodCategories()
            assertFalse(repository.loadsByGroup().first())
            assertNull(repository.openGroup(-1, "vod", "10"))
            assertTrue(plain.asked.none { "get_vod_streams" in it })
        } finally { plain.stop() }
    }

    @Test fun aGroupThatArrivesAfterASwitchIsNotStored() = runBlocking {
        main()
        repository.fetchVodCategories()
        home.beforeTitles = { runBlocking { repository.clearPrimaryProviderData { prefs.saveCredentials("http://other.test", "x", "y") } } }
        repository.openGroup(-1, "vod", "10")
        assertTrue(stored().isEmpty())
    }
}
