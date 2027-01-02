package com.iptvapp.data.roost

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.iptvapp.data.api.XtreamApiService
import com.iptvapp.data.local.IptvDatabase
import com.iptvapp.data.local.PreferencesManager
import com.iptvapp.data.local.entities.CategoryEntity
import com.iptvapp.data.local.entities.VodEntity
import com.iptvapp.data.moviechannels.MovieChannels
import com.iptvapp.data.repository.XtreamRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

/** v8.86: Movie Channels play from the whole Roost library, whether Roost is the main provider or an extra one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RoostMovieChannelsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val home = FakeRoost().apply {
        movieGroups = """[{"category_id":"12","category_name":"US| NEW","parent_id":0,"roost_source":1},{"category_id":"10","category_name":"US| ACTION","parent_id":0,"roost_source":1},{"category_id":"11","category_name":"FR| ACTION","parent_id":0,"roost_source":2}]"""
        seriesGroups = """[{"category_id":"20","category_name":"US| DRAMA","parent_id":0,"roost_source":1}]"""
        movies = mapOf(
            "10" to listOf(FakeRoost.movie(1, "Alpha (1994)", "10"), FakeRoost.movie(2, "Home Alone (1990)", "10")),
            "11" to listOf(FakeRoost.movie(3, "Gamma", "11")), "12" to listOf(FakeRoost.movie(4, "Delta", "12")))
        shows = mapOf("20" to listOf(FakeRoost.show(7, "Harbor", "20")))
    }
    private val db = Room.inMemoryDatabaseBuilder(context, IptvDatabase::class.java).allowMainThreadQueries().build()
    private val prefs = PreferencesManager(context)
    private val client = OkHttpClient.Builder().addInterceptor(ServerRoutes.interceptor).build()
    private val repository = XtreamRepository(
        Retrofit.Builder().baseUrl("http://localhost/").client(client).addConverterFactory(GsonConverterFactory.create()).build().create(XtreamApiService::class.java), db, prefs, client)
    private val mc = MovieChannels(context, repository)
    private val zone = java.time.ZoneId.systemDefault()
    private val july = java.time.LocalDate.of(2026, 7, 15).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
    private val december = java.time.LocalDate.of(2026, 12, 15).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()

    @After fun close() {
        prefs.roostByGroup = true; prefs.movieChannelsFromRoost = true
        listOf("roost_library_groups", "movie_channels").forEach { context.getSharedPreferences(it, 0).edit().clear().commit() }
        ServerRoutes.all().forEach { ServerRoutes.save(context, it.home, null, false) }
        ServerRoutes.resetForTest()
        home.stop(); db.close()
        context.filesDir.resolve("movie_channels").deleteRecursively()
    }

    private fun groupsAsked() = home.asked.filter { "get_vod_streams" in it || "action=get_series&" in it }.map { it.substringAfter("category_id=").substringBefore('&') }

    /** Another main provider, with Roost beside it. */
    private suspend fun beside() {
        ServerRoutes.save(context, home.address, null, true)
        prefs.saveCredentials("http://127.0.0.1:1", "u", "p")
        prefs.saveExtraServersWithNick(listOf(listOf(home.address, "u", "p", "Roost", "")))
        db.categoryDao().upsertCategories(listOf(CategoryEntity("10", "US| COMEDY", 0, "vod")))
        db.vodDao().upsertVod(listOf(VodEntity(streamId = 1, name = "Main film", streamIcon = null, categoryId = "10", rating = null, containerExtension = "mp4", added = null)))
        assertTrue(repository.refreshMergedVod(0).isEmpty()); assertTrue(repository.refreshMergedSeries(0).isEmpty())
    }

    private suspend fun loadAll() {
        val before = mc.generation.value
        mc.refreshExtrasIfNeeded()
        withTimeout(20_000) { while (mc.generation.value == before || mc.roostProgress.value != null) delay(20) }
    }

    @Test fun anExtraRoostTakesOverOnceItsLibraryIsHere() = runBlocking {
        beside()
        assertEquals("the main provider's until then", listOf("g:comedy", "v:10"), mc.channels(july).map { it.key })
        loadAll()
        assertEquals("genre groups first; the French one isn't wanted", listOf("10", "12", "20"), groupsAsked())
        val channels = mc.channels(july)
        assertEquals(listOf("Action", "US| NEW", "US| ACTION", "US| DRAMA"), channels.map { it.name })
        assertEquals((1..4).toList(), channels.map { it.number })
        assertTrue(channels.all { it.serverIndex == 0 })
        assertTrue("its group 10 isn't the main provider's", channels.none { it.key == "v:10" })
        val action = mc.lineup(channels[0], july).map { it.item }
        assertEquals(setOf("Alpha (1994)", "Home Alone (1990)"), action.map { it.name }.toSet())
        assertTrue("played from Roost, never the main provider's film of the same number", action.all { it.serverIndex == 0 && it.id.startsWith("v0:") })
        assertTrue(mc.tune(channels[0], july)!!.url.startsWith(home.address))
        assertTrue("Christmas films are found in Roost too", mc.channels(december).any { it.key == "g:christmas-classics" && it.serverIndex == 0 })

        mc.setDecadeChannel(1990, true)
        assertTrue(repository.movieChannelMoviesOfDecade(1990, listOf("10", "12"), 100, 0).map { it.name }.toSet() == setOf("Alpha (1994)", "Home Alone (1990)"))
        mc.setDecadeChannel(1990, false)

        prefs.movieChannelsFromRoost = false
        assertEquals("switched off in Settings", listOf("g:comedy", "v:10"), mc.channels(july).map { it.key })
    }

    @Test fun englishInBracketsCounts() {
        fun en(s: String) = com.iptvapp.util.CategoryLanguage.isEnglish(s)
        listOf("[EN] DOCUMENTARY", "VOD - NEW ADDED [EN]", "Action (US)", "US| ACTION", "EN - Drama").forEach { assertTrue(it, en(it)) }
        listOf("VOD - COMEDIE [FR]", "[MULTI-LANG] TOP 2026 MOVIES", "MUSIC", "Entertainment").forEach { assertFalse(it, en(it)) }
    }

    @Test fun anotherProvidersCopyOfAGroupIsLeftOut() {
        val from = mapOf("1" to "a", "2" to "b", "3" to "b", "4" to "a", "5" to "c", "6" to "")
        fun left(titles: Map<String, Int>, vararg g: Pair<String, String>) = XtreamRepository.withoutCopies(g.toList(), from, titles).map { it.first }
        val n = mapOf("1" to 1000, "2" to 1040, "3" to 2000, "4" to 1000, "6" to 1000)
        assertEquals("the same name and nearly as many", listOf("1", "3"), left(n, "1" to "US| ACTION", "2" to "US|  Action ", "3" to "US| ACTION"))
        assertEquals("one provider's two groups of a name both stay", listOf("1", "4"), left(n, "1" to "US| ACTION", "4" to "US| ACTION"))
        assertEquals("an unnamed provider's stay", listOf("1", "6"), left(n, "1" to "US| ACTION", "6" to "US| ACTION"))
        assertEquals("unknown counts stay", listOf("1", "5"), left(n, "1" to "US| ACTION", "5" to "US| ACTION"))
    }

    @Test fun aGroupIsLoadedOnceADayUnlessAsked() = runBlocking {
        beside()
        assertEquals(3, repository.loadRoostLibrary(englishOnly = true)!!.loaded)
        assertEquals(0, repository.loadRoostLibrary(englishOnly = true)!!.loaded)
        assertEquals("every language: only what is missing", 1, repository.loadRoostLibrary(englishOnly = false)!!.loaded)
        assertEquals(listOf("10", "12", "20", "11"), groupsAsked())
        db.mergedVodDao().clearAll()
        assertEquals("emptied since", 2, repository.loadRoostLibrary(englishOnly = true)!!.loaded)
    }

    @Test fun whileRoostIsOffTheMainProviderPlays() = runBlocking {
        beside()
        home.fail = true
        val r = repository.loadRoostLibrary(englishOnly = true)!!
        assertEquals(0, r.loaded); assertFalse(r.finished)
        mc.refreshExtrasIfNeeded()
        withTimeout(20_000) { while (groupsAsked().size < 6 || mc.roostProgress.value != null) delay(20) }
        assertEquals(listOf("g:comedy", "v:10"), mc.channels(july).map { it.key })
        home.fail = false
        loadAll()
        assertTrue(mc.channels(july).all { it.serverIndex == 0 })
    }

    @Test fun roostAsTheMainProviderFillsItsChannels() = runBlocking {
        ServerRoutes.save(context, home.address, null, true)
        prefs.saveCredentials(home.address, "u", "p"); prefs.saveExtraServersWithNick(emptyList())
        repository.fetchVodCategories(); repository.fetchSeriesCategories()
        assertTrue(mc.channels(july).isEmpty())
        loadAll()
        val channels = mc.channels(july)
        assertEquals(listOf("g:action", "v:12", "v:10", "s:20").sorted(), channels.map { it.key }.sorted())
        assertTrue(channels.all { it.serverIndex == -1 })
        assertEquals(setOf("v1", "v2"), mc.lineup(channels.first { it.key == "g:action" }, july).map { it.item.id }.toSet())
    }

    @Test fun anotherProviderIsNeverLoadedThisWay() = runBlocking {
        prefs.saveCredentials("http://127.0.0.1:1", "u", "p"); prefs.saveExtraServersWithNick(emptyList())
        assertNull(repository.movieChannelRoost())
        assertNull(repository.loadRoostLibrary(englishOnly = true))
    }
}
