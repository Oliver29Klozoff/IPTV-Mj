package com.iptvapp.data.roost

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.data.api.XtreamApiService
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.repository.XtreamRepository
import com.iptvapp.data.search.UniversalSearch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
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

/** v8.80: searching titles that are only on Roost, big groups in parts, and how many titles a group has. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RoostSearchTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val home = FakeRoost().apply {
        offers = FakeRoost.LIBRARY
        movieGroups = """[{"category_id":"10","category_name":"EN | Action","parent_id":0,"roost_source":1},{"category_id":"11","category_name":"FR | Comedie","parent_id":0,"roost_source":2}]"""
        seriesGroups = """[{"category_id":"20","category_name":"EN | Drama","parent_id":0,"roost_source":1}]"""
        movies = mapOf("10" to listOf(FakeRoost.movie(1, "Alpha", "10"), FakeRoost.movie(2, "Beta", "10")), "11" to listOf(FakeRoost.movie(3, "Alpha Deux", "11")))
        shows = mapOf("20" to listOf(FakeRoost.show(7, "Pokémon Harbor", "20")))
    }
    private val db = Room.inMemoryDatabaseBuilder(context, IptvDatabase::class.java).allowMainThreadQueries().build()
    private val prefs = PreferencesManager(context)
    private val client = OkHttpClient.Builder().addInterceptor(ServerRoutes.interceptor).build()
    private val repository = XtreamRepository(
        Retrofit.Builder().baseUrl("http://localhost/").client(client).addConverterFactory(com.iptvapp.data.api.CatalogConverterFactory())
            .addConverterFactory(GsonConverterFactory.create()).build().create(XtreamApiService::class.java), db, prefs, client)
    private val search = UniversalSearch(repository, db, prefs, { error("Movie Channels aren't searched here") })

    @Before fun start() { RoostReports.resetForTest() }
    @After fun close() {
        RoostReports.resetForTest()
        runBlocking { prefs.setEnglishOnlyMovies(false) }
        ServerRoutes.all().forEach { ServerRoutes.save(context, it.home, null, false) }
        ServerRoutes.resetForTest()
        home.stop(); db.close()
    }

    private suspend fun main() { prefs.saveCredentials(home.address, "u", "p"); prefs.saveExtraServersWithNick(emptyList()); repository.fetchVodCategories(); repository.fetchSeriesCategories() }
    private suspend fun extra() { prefs.saveCredentials("", "", ""); prefs.saveExtraServersWithNick(listOf(listOf(home.address, "u", "p", "Roost", ""))); repository.refreshMergedVod(0); repository.refreshMergedSeries(0) }
    private suspend fun stored() = db.vodDao().getAllVod().first().map { it.name }.sorted()
    private fun asked(action: String) = home.asked.filter { "action=$action" in it }

    @Test fun aTitleOfAGroupNeverOpenedIsFound() = runBlocking {
        main()
        assertTrue(search.search("alpha").isEmpty())
        assertEquals(listOf("Alpha", "Alpha Deux"), search.onRoost("alpha").hits.map { it.title }.sorted())
        assertEquals("found again without asking", 2, search.search("alpha").size)
        assertEquals("accents make no difference", listOf("Pokémon Harbor"), search.onRoost("pokemon").hits.map { it.title })
        prefs.setEnglishOnlyMovies(true)
        assertEquals(listOf("Alpha"), search.onRoost("alpha").hits.map { it.title })
        assertEquals("nothing was downloaded whole", 0, asked("get_vod_streams").size)
        // The same once more, as when a screen lists again, isn't asked again.
        val before = home.asked.size
        search.onRoost("alpha")
        assertEquals(before, home.asked.size)
    }

    @Test fun whatIsTheViewersStaysWhenFoundAgain() = runBlocking {
        main()
        repository.findOnRoost("alpha")
        db.vodDao().setFavorite(1, true); db.vodDao().updateWatchProgress(1, 5000, 90000)
        repository.findOnRoost("beta"); repository.findOnRoost("alpha")
        assertEquals(listOf("Alpha", "Alpha Deux", "Beta"), stored())
        assertEquals(5000L, db.vodDao().getWatchedMs(1))
        assertEquals(listOf(1), db.vodDao().getFavoriteVod().first().map { it.streamId })
    }

    @Test fun aGroupOfWhichOnlyFoundTitlesAreStoredStillLoads() = runBlocking {
        main()
        repository.findOnRoost("beta")
        assertNull(repository.openGroup(-1, "vod", "10"))
        assertEquals(listOf("Alpha", "Beta"), stored())
    }

    @Test fun anExtraRoostIsSearchedToo() = runBlocking {
        extra()
        val hits = search.onRoost("alpha").hits.filterIsInstance<com.iptvapp.data.search.SearchHit.Movie>()
        assertEquals(setOf("Alpha" to "EN | Action", "Alpha Deux" to "FR | Comedie"), hits.map { it.title to it.merged!!.categoryName }.toSet())
        assertEquals("all of the group's titles, not only those found", listOf("EN | Action" to 2, "FR | Comedie" to 1),
            repository.getMergedVodCategorySummaries(0).first().map { it.categoryName to it.vodCount })
        prefs.setEnglishOnlyMovies(true)
        assertEquals(listOf("Alpha"), search.onRoost("alpha").hits.map { it.title })
    }

    @Test fun oneThatDoesNotAnswerIsToldApartFromNothingFound() = runBlocking {
        main()
        home.fail = true
        assertTrue(search.onRoost("alpha").failed)
        home.fail = false
        assertFalse(search.onRoost("alpha").failed)
        assertFalse(search.onRoost("nothing like it").failed)
    }

    @Test fun anOlderRoostAndAnyOtherProviderAreAskedNothingNew() = runBlocking {
        home.offers = "{\"api\":1}"
        main()
        assertFalse(repository.canFindOnRoost())
        assertTrue(repository.findOnRoost("alpha").isEmpty)
        repository.openGroup(-1, "vod", "10")
        assertEquals(listOf("Alpha", "Beta"), stored())
        assertTrue(asked("roost_search").isEmpty() && asked("roost_groups").isEmpty())
    }

    @Test fun aBigGroupComesInParts() = runBlocking {
        main()
        home.movies = mapOf("10" to (1..1203).map { FakeRoost.movie(it, "Film $it", "10") })
        repository.fetchVodCategories()
        assertEquals(1203, repository.groupTitles("vod").first()["10"])
        assertNull(repository.openGroup(-1, "vod", "10"))
        assertEquals(1203, db.vodDao().countInCategory("10"))
        assertEquals(3, asked("roost_search").size); assertTrue(asked("get_vod_streams").isEmpty())
        db.vodDao().setFavorite(1203, true)

        // Read again meanwhile: the parts shifted, so nothing counts as gone.
        home.movies = mapOf("10" to (1..1100).map { FakeRoost.movie(it, "Film $it", "10") })
        home.totals = { if (it == 0) 1203 else 1100 }
        prefs.saveCredentials(home.address, "u", "p2")
        repository.openGroup(-1, "vod", "10")
        assertEquals(1203, db.vodDao().countInCategory("10"))
        home.totals = null
        prefs.saveCredentials(home.address, "u", "p3")
        repository.openGroup(-1, "vod", "10")
        assertEquals("what is gone goes, a favorite stays", 1101, db.vodDao().countInCategory("10"))
    }

    @Test fun aGroupThatStopsHalfwayKeepsWhatCameAndSaysSo() = runBlocking {
        main()
        home.movies = mapOf("10" to (1..900).map { FakeRoost.movie(it, "Film $it", "10") })
        home.totals = { home.fail = true; 900 }
        assertTrue(repository.openGroup(-1, "vod", "10")!!.startsWith("Only part"))
        assertEquals(500, db.vodDao().countInCategory("10"))
        home.fail = false; home.totals = null
        assertNull(repository.openGroup(-1, "vod", "10"))
        assertEquals(900, db.vodDao().countInCategory("10"))
        home.movies = mapOf("11" to emptyList())
        prefs.saveCredentials(home.address, "u", "p2")
        repository.openGroup(-1, "vod", "10")
        assertEquals("an empty answer takes nothing out", 900, db.vodDao().countInCategory("10"))
    }

    @Test fun awayFromHomeAGroupIsAddedToAndNothingTakenOut() = runBlocking {
        val away = FakeRoost(front = null).apply { offers = FakeRoost.OUTSIDE; movies = mapOf("10" to listOf(FakeRoost.movie(1, "Alpha", "10"), FakeRoost.movie(5, "Epsilon", "10"))) }
        try {
            main()
            ServerRoutes.save(context, home.address, away.address, full = false)
            repository.findOnRoost("beta")
            home.front = null; ServerRoutes.networkChanged()
            assertNull(repository.openGroup(-1, "vod", "10"))
            assertEquals(listOf("Alpha", "Beta", "Epsilon"), stored())
            assertEquals("found from outside too", listOf("Epsilon"), search.onRoost("epsi").hits.map { it.title })
            // Back home soon after: the whole group is asked for.
            home.front = FakeRoost.FRONT; ServerRoutes.networkChanged()
            home.movies = mapOf("10" to listOf(FakeRoost.movie(1, "Alpha", "10"), FakeRoost.movie(2, "Beta", "10"), FakeRoost.movie(6, "Zeta", "10")))
            repository.openGroup(-1, "vod", "10")
            assertEquals(listOf("Alpha", "Beta", "Zeta"), stored())
        } finally { away.stop() }
    }

    @Test fun whatIsFoundAfterASwitchIsNotStored() = runBlocking {
        main()
        home.beforeTitles = { runBlocking { repository.clearPrimaryProviderData { prefs.saveCredentials("http://other.test", "x", "y") } } }
        assertTrue(repository.findOnRoost("alpha").movies.isEmpty())
        assertTrue(stored().isEmpty())
    }
}
